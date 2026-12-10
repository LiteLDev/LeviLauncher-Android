package org.levimc.launcher.core.packages;

import org.levimc.launcher.core.packages.engine.Bedrock;
import org.levimc.launcher.core.packages.engine.ClientGame;
import org.levimc.launcher.core.packages.engine.PackageEngine;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Exports an instance as a modpack (LiteLDev/LeviLauncher#311, LiteLDev/lip#513): a ZIP archive with {@code lip.toml}
 * at its root, shared as a {@code .mcmodpack} file. Every export is a modpack: its client entry depends on "@modpack",
 * on the game version of the instance (the game dependency, the client game {@link ClientGame}, as a.b.c, always the
 * full name) and on LeviLamina when the instance has it. Every package installed from a remote repository (a GitHub
 * id, curseforge.com/*, LeviLamina) is not bundled but becomes an exact-version dependency; only local content is
 * embedded. Content packages ({@code levimc.internal/...}) and content no package installed become embedded assets,
 * never dependencies or files: mod folders as {@code mcmod}, packs as {@code mcpack}, addons as {@code mcaddon} and
 * worlds as {@code mcworld} (each with {@code src}). The files of other packages installed from a file or URL go under
 * {@code files/}, and the configuration of every mod under {@code config/mcmod/} (also listed in {@code preserve}), in
 * lip's layout ({@code content/mcmod|mcpack|mcaddon|mcworld/}).
 * Game files and {@code .lip/} are never bundled.
 */
public final class ModpackExport {
    public static final String LEVILAMINA_ID = PackageService.LEVILAMINA_PACKAGE_ID;
    /** The file extension of a modpack, shared by lip and the launchers. */
    public static final String EXTENSION = ".mcmodpack";
    /** lip's layout (lip-pkg(1), "Exporting a modpack"), which LeviLauncher writes too. */
    static final String PACKS = "content/mcpack/", WORLDS = "content/mcworld/", FILES = "files/", CONFIG = "config/mcmod/";
    static final String MOD_ASSETS = "content/mcmod/", ADDONS = "content/mcaddon/";
    private static final String MODS = "mods", META_DIR = ".lip";

    private ModpackExport() {
    }

    public enum Kind { DEPENDENCY, CONFIG, WORLD, PACK, ADDON, MOD, LOCAL_PACKAGE }

    /** An installed package as an export sees it. */
    public static final class Pkg {
        final String identity, id, version;
        final boolean explicit, remote;
        final List<String> files;
        final Collection<String> deps;
        /** Where its mcworld assets come from (the src or first url), which names the worlds it wrote. */
        final List<String> worlds;

        public Pkg(String identity, String version, boolean explicit, boolean remote, List<String> files, Collection<String> deps) {
            this(identity, version, explicit, remote, files, deps, Collections.<String>emptyList());
        }

        public Pkg(String identity, String version, boolean explicit, boolean remote, List<String> files, Collection<String> deps,
                   List<String> worlds) {
            this.identity = identity;
            int hash = identity.indexOf('#');
            this.id = hash < 0 ? identity : identity.substring(0, hash);
            this.version = version;
            this.explicit = explicit;
            this.remote = remote;
            this.files = files;
            this.deps = deps;
            this.worlds = worlds;
        }

        public static List<Pkg> of(List<PackageEngine.Installed> installed) {
            List<Pkg> out = new ArrayList<>();
            for (PackageEngine.Installed p : installed) {
                out.add(new Pkg(p.identity, p.version, p.explicit, p.remote, p.files, p.deps().keySet(), worldSources(p.manifest, p.variant)));
            }
            return out;
        }

        /** The src or first url of each mcworld asset of the variant's entries in a package file. */
        static List<String> worldSources(com.google.gson.JsonObject manifest, String variant) {
            List<String> out = new ArrayList<>();
            try {
                com.google.gson.JsonArray entries = manifest.getAsJsonObject("variants").getAsJsonArray(variant == null ? "" : variant);
                for (com.google.gson.JsonElement e : entries) {
                    com.google.gson.JsonArray assets = e.getAsJsonObject().getAsJsonArray("assets");
                    for (int i = 0; assets != null && i < assets.size(); i++) {
                        com.google.gson.JsonObject a = assets.get(i).getAsJsonObject();
                        if (!"mcworld".equals(a.get("type").getAsString())) continue;
                        if (a.has("src")) out.add(a.get("src").getAsString());
                        else out.add(a.getAsJsonArray("urls").get(0).getAsString());
                    }
                }
            } catch (RuntimeException e) {
                // not a package file the engine reads: no worlds known
            }
            return out;
        }
    }

    /** One thing an export can share. */
    public static final class Item {
        /** Identifies it in a selection, e.g. "world:abc=". */
        public final String id;
        public final Kind kind;
        /** What to show: the package identity, the world or pack name, the mod folder. */
        public final String name;
        /** The version of a dependency, pack or mod; the folder of a world. */
        public final String detail;
        /** The bytes it puts into the archive; 0 for a dependency. */
        public long size;
        /** Cannot be left out: LeviLamina. */
        public final boolean required;
        /** For configuration, the item whose leaving out leaves it out too; else null. */
        public final String owner;
        /** Workspace-relative files it puts under files/ or config/mcmod/. */
        final List<String> files = new ArrayList<>();
        /** The folder of a world, pack or mod. */
        final File dir;
        /** The folders of the packs of an addon. */
        final List<File> dirs = new ArrayList<>();
        /** The .mcworld, .mcpack, .mcaddon or .mcmod path in the archive. */
        String archivePath;

        Item(String id, Kind kind, String name, String detail, long size, boolean required, String owner, File dir) {
            this.id = id;
            this.kind = kind;
            this.name = name;
            this.detail = detail == null ? "" : detail;
            this.size = size;
            this.required = required;
            this.owner = owner;
            this.dir = dir;
        }
    }

    /** What exporting an instance shares. */
    public static final class Plan {
        public final List<Item> items = new ArrayList<>();
        /**
         * The game version of the instance as a.b.c, the exact range of the game dependency; null when it is unknown
         * or no version a.b.c, and the instance cannot be exported ({@link #manifest} refuses it).
         */
        public final String game;
        /** The exact range of LeviLamina when the instance has it, else null (a modpack without a loader). */
        public String leviLamina;
        final File root;
        final String platform;

        Plan(File root, String platform, String game) {
            this.root = root;
            this.platform = platform;
            this.game = game;
        }

        /** The items an export with {@code excluded} left out writes: required ones always, configuration with its owner. */
        public List<Item> chosen(Set<String> excluded) {
            List<Item> out = new ArrayList<>();
            for (Item it : items) {
                if (it.required || !excluded.contains(it.id) && (it.owner == null || !excluded.contains(it.owner))) out.add(it);
            }
            return out;
        }

        /** The bytes the chosen items put into the archive. */
        public long size(Set<String> excluded) {
            long n = 0;
            for (Item it : chosen(excluded)) n += it.size;
            return n;
        }
    }

    /** What the package file says about the pack. */
    public static final class Meta {
        public final String id, version, name;

        public Meta(String id, String version, String name) {
            this.id = id == null ? "" : id.trim();
            this.version = version == null ? "" : version.trim();
            this.name = name == null ? "" : name.trim();
        }

        /** The defaults for an instance named {@code name}: id modpack.local/&lt;slug&gt;, version 1.0.0. */
        public static Meta defaults(String name) {
            return new Meta("modpack.local/" + slug(name), "1.0.0", name);
        }
    }

    /** Whether a file name has the modpack extension ({@link #EXTENSION}), in any case. */
    public static boolean isModpackFile(String fileName) {
        return fileName != null && fileName.toLowerCase(Locale.ROOT).endsWith(EXTENSION);
    }

    /** The file name of an export: "&lt;name&gt;-&lt;version&gt;.mcmodpack", the name being the slug of the id when empty. */
    public static String fileName(Meta meta) {
        String name = meta.name.isEmpty() ? slug(meta.id) : meta.name;
        return name.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_") + "-" + meta.version + EXTENSION;
    }

    /** A path segment of a module path for a name: lowercase ASCII letters, digits and '-', or "modpack". */
    public static String slug(String name) {
        String s = (name == null ? "" : name).toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "-").replaceAll("^-+|-+$", "");
        return s.isEmpty() ? "modpack" : s;
    }

    /**
     * Reads what exporting the instance at {@code root} shares: its packages (in installation order), the platform of
     * the exported entry, {@code gameData} (its {@code games/com.mojang}, or null when its game data is not its
     * own: no worlds and packs are then shared), and its game version (null when unknown; see {@link Plan#game}).
     */
    public static Plan plan(File root, List<Pkg> packages, String platform, File gameData, String gameVersion) {
        List<String> game = ClientGame.versions(gameVersion);
        Plan plan = new Plan(root, platform, game.isEmpty() ? null : game.get(0));
        Set<String> remoteDirs = new HashSet<>(), localFiles = new HashSet<>();
        Map<String, Pkg> remotes = new LinkedHashMap<>();
        Map<String, String> dirOwner = new HashMap<>(); // folded top-two-segment directory -> remote identity
        List<Pkg> locals = new ArrayList<>(), contents = new ArrayList<>();
        for (Pkg p : packages) {
            if (ContentPackages.isContent(p.id)) {
                // A content package is embedded as the content it installed, found below like content of no package.
                contents.add(p);
                continue;
            }
            if (!p.remote) {
                locals.add(p);
                for (String f : p.files) localFiles.add(fold(f));
                continue;
            }
            remotes.put(fold(p.id), p);
            for (String f : p.files) {
                for (String d : parents(f)) {
                    remoteDirs.add(fold(d));
                    if (!dirOwner.containsKey(fold(d))) dirOwner.put(fold(d), p.identity);
                }
            }
        }

        // Dependencies: every explicit remote package, those a bundled package needs, and LeviLamina.
        Set<String> pinned = new HashSet<>();
        List<Item> deps = new ArrayList<>();
        for (Pkg p : packages) if (p.explicit && p.remote && !ContentPackages.isContent(p.id)) pin(plan, deps, pinned, p);
        for (Pkg p : locals) {
            for (String d : p.deps) {
                int hash = d.indexOf('#');
                Pkg r = remotes.get(fold(hash < 0 ? d : d.substring(0, hash)));
                if (r != null) pin(plan, deps, pinned, r);
            }
        }
        Pkg loader = remotes.get(fold(LEVILAMINA_ID));
        if (loader != null) pin(plan, deps, pinned, loader);
        deps.sort((a, b) -> Boolean.compare(!isLoader(a.name), !isLoader(b.name)));
        plan.items.addAll(deps);

        // Mods: a folder no remote or other local package installed is embedded as an mcmod (but its configuration);
        // every mod's configuration.
        List<Item> configs = new ArrayList<>();
        File mods = new File(root, MODS);
        Set<String> archived = new HashSet<>();
        for (String folder : subdirs(mods)) {
            File dir = new File(mods, folder);
            String rel = MODS + "/" + folder;
            List<String> modConfigs = modConfigFiles(dir);
            boolean remote = remoteDirs.contains(fold(rel)), local = !remote && ownsBelow(localFiles, rel);
            String owner = null;
            if (remote) {
                String o = dirOwner.get(fold(rel));
                if (o != null && pinned.contains(fold(o))) owner = "dependency:" + o;
            } else if (!local) {
                Item mod = new Item("mod:" + folder, Kind.MOD, folder, modVersion(dir), 0, false, null, dir);
                Set<String> skip = new HashSet<>(modConfigs);
                for (String f : walk(dir)) {
                    if (skip.contains(f)) continue;
                    mod.files.add(rel + "/" + f);
                    mod.size += new File(dir, f).length();
                }
                mod.archivePath = unique(archived, MOD_ASSETS, ContentPackages.modName(folder), ".mcmod");
                plan.items.add(mod);
                owner = mod.id;
            } else {
                for (Pkg p : locals) if (ownsBelow(lower(p.files), rel)) owner = "localPackage:" + p.identity;
            }
            if (modConfigs.isEmpty()) continue;
            Item config = new Item("config:" + folder, Kind.CONFIG, folder, null, 0, false, owner, null);
            for (String c : modConfigs) {
                config.files.add(rel + "/" + c);
                config.size += new File(dir, c).length();
            }
            configs.add(config);
        }

        // Local packages: their files, but neither configuration nor .lip/.
        for (Pkg p : locals) {
            Item it = new Item("localPackage:" + p.identity, Kind.LOCAL_PACKAGE, p.identity, p.version, 0, false, null, null);
            for (String f : p.files) {
                File file = new File(root, f);
                if (isConfigPath(f) || f.equals(META_DIR) || f.startsWith(META_DIR + "/") || !file.isFile()) continue;
                it.files.add(f);
                it.size += file.length();
            }
            if (!it.files.isEmpty()) plan.items.add(it);
        }
        plan.items.addAll(configs);

        // Addons: the packs a content package of an addon installed, embedded together as an mcaddon.
        Set<String> addonDirs = new HashSet<>();
        List<Item> addons = new ArrayList<>();
        for (Pkg p : contents) {
            if (ContentPackages.typeOfId(p.id) != ContentPackages.Type.ADDON) continue;
            String key = p.id.substring(p.id.lastIndexOf('/') + 1);
            Item it = new Item("addon:" + p.identity, Kind.ADDON, LegacyVariants.displayIdentity(p.identity), p.version, 0, false, null, null);
            Set<String> ids = new HashSet<>();
            for (String d : packDirs(p.files)) {
                addonDirs.add(fold(d));
                File dir = new File(root, d);
                Bedrock.Pack pack = readPack(dir);
                if (pack == null || !ids.add(pack.id)) continue;
                it.dirs.add(dir);
                it.size += dirSize(dir);
            }
            if (it.dirs.isEmpty()) continue;
            it.archivePath = unique(archived, ADDONS, key, ".mcaddon");
            addons.add(it);
        }

        // Packs and worlds no remote package installed (a content package's too).
        Set<String> contentWorlds = new HashSet<>();
        for (Pkg p : contents) {
            if (ContentPackages.typeOfId(p.id) == ContentPackages.Type.WORLD) contentWorlds.add(fold(p.id.substring(p.id.lastIndexOf('/') + 1)));
        }
        if (gameData != null) {
            Set<String> packIds = new HashSet<>();
            for (String kind : new String[] {"behavior_packs", "resource_packs", "skin_packs"}) {
                File packs = new File(gameData, kind);
                for (String folder : subdirs(packs)) {
                    File dir = new File(packs, folder);
                    String rel = InstanceContent.relativePath(root, dir);
                    if (rel == null || remoteDirs.contains(fold(rel)) || ownsBelow(localFiles, rel) || addonDirs.contains(fold(rel))) continue;
                    Bedrock.Pack pack = readPack(dir);
                    if (pack == null || !packIds.add(pack.id)) continue;
                    Item it = new Item("pack:" + pack.id, Kind.PACK, pack.name != null && !pack.name.trim().isEmpty() ? pack.name.trim()
                            : folder, pack.versionText(), dirSize(dir), false, null, dir);
                    it.archivePath = PACKS + pack.id + ".mcpack";
                    plan.items.add(it);
                }
            }
            plan.items.addAll(addons);
            File worlds = new File(gameData, "minecraftWorlds");
            Set<String> used = new HashSet<>();
            for (String folder : subdirs(worlds)) {
                File dir = new File(worlds, folder);
                if (!new File(dir, "level.dat").isFile()) continue;
                String name = levelName(dir);
                boolean content = contentWorlds.contains(ContentPackages.slug(name.isEmpty() ? folder : name));
                if (!content && ownedWorld(remotes.values(), folder, name)) continue; // its package installs it: a dependency
                Item it = new Item("world:" + folder, Kind.WORLD, name.isEmpty() ? folder : name, folder, dirSize(dir), false, null, dir);
                String base = folder.replaceAll("[*?\\[\\\\]", "_"), candidate = base;
                for (int n = 2; !used.add(fold(candidate)); n++) candidate = base + " (" + n + ")";
                it.archivePath = WORLDS + candidate + ".mcworld";
                plan.items.add(it);
            }
        } else {
            plan.items.addAll(addons);
        }
        return plan;
    }

    /** An archive path below {@code dir} for {@code name}, not yet used (folded): "name", "name (2)", ... */
    private static String unique(Set<String> used, String dir, String name, String ext) {
        String candidate = name;
        for (int n = 2; !used.add(fold(dir + candidate + ext)); n++) candidate = name + " (" + n + ")";
        return dir + candidate + ext;
    }

    /** The pack folders of installed files: the directories of their manifest.json files, none below another. */
    static List<String> packDirs(List<String> files) {
        List<String> dirs = Bedrock.dirsOf(files, Bedrock.MANIFEST);
        dirs.sort((x, y) -> Bedrock.depth(x) != Bedrock.depth(y) ? Bedrock.depth(x) - Bedrock.depth(y) : x.compareTo(y));
        List<String> out = new ArrayList<>();
        for (String d : dirs) {
            boolean below = d.isEmpty();
            for (String o : out) below |= d.startsWith(o + "/");
            if (!below) out.add(d);
        }
        return out;
    }

    /**
     * Whether a package other than content wrote the world in {@code folder} (level name {@code levelName}): one of its
     * mcworld assets names that folder (lip-workspace(7), "Bedrock content": the level name, else the asset's file
     * name). The game names the folders of the worlds it makes by itself otherwise.
     */
    static boolean ownedWorld(Collection<Pkg> packages, String folder, String levelName) {
        for (Pkg p : packages) {
            if (ContentPackages.isContent(p.id)) continue;
            for (String src : p.worlds) if (Bedrock.worldName(levelName, src).equalsIgnoreCase(folder)) return true;
        }
        return false;
    }

    private static void pin(Plan plan, List<Item> deps, Set<String> pinned, Pkg p) {
        if (!pinned.add(fold(p.identity))) return;
        boolean loader = fold(p.id).equals(fold(LEVILAMINA_ID));
        deps.add(new Item("dependency:" + p.identity, Kind.DEPENDENCY, p.identity, exactRange(p.version), 0, loader, null, null));
        if (loader) {
            plan.leviLamina = exactRange(p.version);
        }
    }

    private static boolean isLoader(String identity) {
        int hash = identity.indexOf('#');
        return fold(hash < 0 ? identity : identity.substring(0, hash)).equals(fold(LEVILAMINA_ID));
    }

    /** The range that is exactly a version: the version without build metadata. */
    static String exactRange(String version) {
        int plus = version.indexOf('+');
        return plus < 0 ? version : version.substring(0, plus);
    }

    // #region Package file

    /**
     * The {@code lip.toml} of the export: format 4, the meta, and one entry of the default variant for (client, the
     * plan's platform). Throws IllegalArgumentException with lip's words when the meta makes no valid package file,
     * and IllegalStateException when the plan has no game version ({@link Plan#game}).
     */
    public static byte[] manifest(Plan plan, Set<String> excluded, Meta meta) {
        if (plan.game == null) throw new IllegalStateException("the game version of the instance is unknown or no version a.b.c");
        List<Item> chosen = plan.chosen(excluded);
        StringBuilder b = new StringBuilder();
        b.append("format = 4\n");
        b.append("id = ").append(str(meta.id)).append('\n');
        b.append("version = ").append(str(meta.version)).append('\n');
        if (!meta.name.isEmpty()) b.append("\n[info]\nname = ").append(str(meta.name)).append('\n');
        b.append("\n[[variants.\"\"]]\nside = \"client\"\nplatform = ").append(str(plan.platform)).append('\n');
        List<String> configs = new ArrayList<>();
        boolean files = false;
        for (Item it : chosen) {
            if (it.kind == Kind.CONFIG) configs.addAll(it.files);
            if (it.kind == Kind.LOCAL_PACKAGE) files |= !it.files.isEmpty();
        }
        Collections.sort(configs);
        if (!configs.isEmpty()) {
            b.append("preserve = [\n");
            for (String c : configs) b.append("    ").append(str(literalGlob(c))).append(",\n");
            b.append("]\n");
        }
        b.append("\n[variants.\"\".deps]\n");
        b.append(str(CatalogModels.MODPACK_KEY)).append(" = ").append(str(CatalogModels.MODPACK_RANGE)).append('\n');
        b.append(str(ClientGame.ID)).append(" = ").append(str(plan.game)).append('\n');
        for (Item it : chosen) if (it.kind == Kind.DEPENDENCY) b.append(str(it.name)).append(" = ").append(str(it.detail)).append('\n');
        for (Kind kind : new Kind[] {Kind.MOD, Kind.PACK, Kind.ADDON, Kind.WORLD}) {
            String type = kind == Kind.MOD ? "mcmod" : kind == Kind.PACK ? "mcpack" : kind == Kind.ADDON ? "mcaddon" : "mcworld";
            for (Item it : chosen) {
                if (it.kind != kind) continue;
                b.append("\n[[variants.\"\".assets]]\ntype = \"").append(type).append("\"\nsrc = ").append(str(it.archivePath)).append('\n');
            }
        }
        if (files || !configs.isEmpty()) {
            List<String> place = new ArrayList<>();
            if (files) place.add("{ src = \"" + FILES + "\", dest = \"\" }");
            if (!configs.isEmpty()) place.add("{ src = \"" + CONFIG + "\", dest = \"" + MODS + "/\" }");
            b.append("\n[[variants.\"\".assets]]\ntype = \"self\"\nplace = [").append(String.join(", ", place)).append("]\n");
        }
        byte[] data = b.toString().getBytes(StandardCharsets.UTF_8);
        String problem = PackageEngine.checkPackageFile(data);
        if (problem != null) throw new IllegalArgumentException(problem);
        return data;
    }

    /** A TOML basic string of a template that renders to {@code s} ("{{" opens code in a package file). */
    static String str(String s) {
        String t = s.replace("{{", "{{\"{{\"}}");
        StringBuilder b = new StringBuilder("\"");
        for (int i = 0; i < t.length(); i++) {
            char c = t.charAt(i);
            if (c == '"' || c == '\\') b.append('\\').append(c);
            else if (c < 0x20 || c == 0x7f) b.append(String.format(Locale.ROOT, "\\u%04X", (int) c));
            else b.append(c);
        }
        return b.append('"').toString();
    }

    /** A glob that matches only the path: '*', '?' and '[' each in brackets. */
    static String literalGlob(String path) {
        return path.replaceAll("([*?\\[])", "[$1]");
    }

    // #endregion

    // #region Writing

    /** Told the bytes read of the total. */
    public interface Progress {
        void onProgress(long done, long total);
    }

    /**
     * Writes the export as a ZIP archive to {@code out}. {@code tmpDir} holds the packs and worlds while they are
     * compressed; {@code cancel} is polled and makes it throw InterruptedIOException.
     */
    public static void write(Plan plan, Set<String> excluded, Meta meta, OutputStream out, File tmpDir, Progress progress,
                             BooleanSupplier cancel) throws IOException {
        List<Item> chosen = plan.chosen(excluded);
        byte[] manifest = manifest(plan, excluded, meta);
        long[] done = {0};
        long total = 0;
        for (Item it : chosen) total += it.size;
        Counter counter = new Counter(done, total, progress, cancel);
        ZipOutputStream zip = new ZipOutputStream(out);
        zip.putNextEntry(new ZipEntry("lip.toml"));
        zip.write(manifest);
        zip.closeEntry();
        Set<String> written = new HashSet<>();
        for (Item it : chosen) {
            switch (it.kind) {
                case PACK:
                case WORLD: {
                    Map<String, Object> entries = new LinkedHashMap<>();
                    for (String f : walk(it.dir)) entries.put(f, new File(it.dir, f));
                    store(zip, it.archivePath, entries, tmpDir, counter);
                    break;
                }
                case ADDON: {
                    Map<String, Object> entries = new LinkedHashMap<>();
                    for (File dir : it.dirs) for (String f : walk(dir)) entries.put(dir.getName() + "/" + f, new File(dir, f));
                    store(zip, it.archivePath, entries, tmpDir, counter);
                    break;
                }
                case MOD:
                    store(zip, it.archivePath, modEntries(plan.root, it), tmpDir, counter);
                    break;
                case LOCAL_PACKAGE:
                    for (String f : it.files) addFile(zip, FILES + f, new File(plan.root, f), written, counter);
                    break;
                case CONFIG:
                    for (String f : it.files) addFile(zip, CONFIG + f.substring(MODS.length() + 1), new File(plan.root, f), written, counter);
                    break;
                default:
                    break;
            }
        }
        zip.finish();
    }

    private static final class Counter {
        final long[] done;
        final long total;
        final Progress progress;
        final BooleanSupplier cancel;

        Counter(long[] done, long total, Progress progress, BooleanSupplier cancel) {
            this.done = done;
            this.total = total;
            this.progress = progress;
            this.cancel = cancel;
        }

        void copy(InputStream in, OutputStream out) throws IOException {
            byte[] buf = new byte[64 * 1024];
            for (int n; (n = in.read(buf)) > 0; ) {
                if (cancel != null && cancel.getAsBoolean()) throw new InterruptedIOException("cancelled");
                out.write(buf, 0, n);
                done[0] += n;
                if (progress != null) progress.onProgress(done[0], total);
            }
        }
    }

    private static void addFile(ZipOutputStream zip, String name, File file, Set<String> written, Counter counter) throws IOException {
        if (!written.add(fold(name))) return;
        zip.putNextEntry(new ZipEntry(name));
        try (InputStream in = new FileInputStream(file)) {
            counter.copy(in, zip);
        }
        zip.closeEntry();
    }

    /**
     * The files of the mcmod of a mod item: its files without configuration, at the root of the archive, with a
     * manifest.json whose "name" is the mod name its archive path gives (as the engine writes it to mods/&lt;name&gt;/).
     */
    private static Map<String, Object> modEntries(File root, Item it) throws IOException {
        String prefix = MODS + "/" + it.dir.getName() + "/";
        String name = it.archivePath.substring(MOD_ASSETS.length(), it.archivePath.length() - ".mcmod".length());
        Map<String, Object> entries = new LinkedHashMap<>();
        File manifest = new File(it.dir, Bedrock.MANIFEST);
        com.google.gson.JsonObject m = manifest.isFile() ? Bedrock.lenientObject(Files.readAllBytes(manifest.toPath())) : null;
        boolean keep = m != null && m.has("name") && m.get("name").isJsonPrimitive() && name.equals(m.get("name").getAsString());
        for (String f : it.files) {
            String rel = f.substring(prefix.length());
            if (!keep && rel.equals(Bedrock.MANIFEST)) continue;
            entries.put(rel, new File(root, f));
        }
        if (!keep) {
            if (m == null) m = new com.google.gson.JsonObject();
            m.addProperty("name", name);
            entries.put(Bedrock.MANIFEST, new com.google.gson.GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create()
                    .toJson(m).getBytes(StandardCharsets.UTF_8));
        }
        return entries;
    }

    /**
     * Writes entries (archive path to a File or the bytes) as a ZIP archive, stored (it is compressed already) as the
     * entry name.
     */
    private static void store(ZipOutputStream zip, String name, Map<String, Object> entries, File tmpDir, Counter counter) throws IOException {
        File tmp = File.createTempFile("modpack-", ".zip", tmpDir);
        try {
            try (ZipOutputStream inner = new ZipOutputStream(new FileOutputStream(tmp))) {
                for (Map.Entry<String, Object> e : entries.entrySet()) {
                    inner.putNextEntry(new ZipEntry(e.getKey()));
                    try (InputStream in = e.getValue() instanceof File ? new FileInputStream((File) e.getValue())
                            : new java.io.ByteArrayInputStream((byte[]) e.getValue())) {
                        counter.copy(in, inner);
                    }
                    inner.closeEntry();
                }
            }
            CRC32 crc = new CRC32();
            byte[] buf = new byte[64 * 1024];
            try (InputStream in = new FileInputStream(tmp)) {
                for (int n; (n = in.read(buf)) > 0; ) crc.update(buf, 0, n);
            }
            ZipEntry e = new ZipEntry(name);
            e.setMethod(ZipEntry.STORED);
            e.setSize(tmp.length());
            e.setCompressedSize(tmp.length());
            e.setCrc(crc.getValue());
            zip.putNextEntry(e);
            try (InputStream in = new FileInputStream(tmp)) {
                for (int n; (n = in.read(buf)) > 0; ) zip.write(buf, 0, n);
            }
            zip.closeEntry();
        } finally {
            tmp.delete();
        }
    }

    // #endregion

    // #region Mod configuration (LiteLDev/lip#511)

    /**
     * The configuration files of a mod directory, relative to it: the JSON and TOML files below {@code config/}, then
     * {@code config.json} and {@code config.toml}. Other files, e.g. {@code data/config.json}, are not configuration.
     */
    public static List<String> modConfigFiles(File modDir) {
        List<String> out = new ArrayList<>();
        File config = new File(modDir, "config");
        if (config.isDirectory() && !Files.isSymbolicLink(config.toPath())) {
            for (String f : walk(config)) if (isConfigName(f)) out.add("config/" + f);
        }
        for (String name : new String[] {"config.json", "config.toml"}) {
            File f = new File(modDir, name);
            if (f.isFile() && !Files.isSymbolicLink(f.toPath())) out.add(name);
        }
        return out;
    }

    /** Whether a workspace-relative path is mod configuration: mods/&lt;m&gt;/config/**&#47;*.{json,toml} or mods/&lt;m&gt;/config.{json,toml}. */
    public static boolean isConfigPath(String rel) {
        String[] s = rel.split("/");
        if (s.length < 3 || !s[0].equals(MODS)) return false;
        if (s.length == 3) return s[2].equals("config.json") || s[2].equals("config.toml");
        return s[2].equals("config") && isConfigName(s[s.length - 1]);
    }

    private static boolean isConfigName(String name) {
        String n = name.toLowerCase(Locale.ROOT);
        return n.endsWith(".json") || n.endsWith(".toml");
    }

    // #endregion

    // #region Files

    static String fold(String s) {
        return s.toLowerCase(Locale.ROOT);
    }

    /** The directories above a path ("a", "a/b" for "a/b/c"). */
    private static List<String> parents(String path) {
        List<String> out = new ArrayList<>();
        for (int i = path.indexOf('/'); i >= 0; i = path.indexOf('/', i + 1)) out.add(path.substring(0, i));
        return out;
    }

    private static Set<String> lower(List<String> files) {
        Set<String> out = new HashSet<>();
        for (String f : files) out.add(fold(f));
        return out;
    }

    private static boolean ownsBelow(Set<String> folded, String dir) {
        String prefix = fold(dir) + "/";
        for (String f : folded) if (f.startsWith(prefix)) return true;
        return false;
    }

    static String relative(File root, File f) {
        String r = root.getAbsolutePath(), p = f.getAbsolutePath();
        if (!p.startsWith(r + File.separator)) return null;
        return p.substring(r.length() + 1).replace(File.separatorChar, '/');
    }

    private static List<String> subdirs(File dir) {
        String[] names = dir.list();
        if (names == null) return Collections.emptyList();
        List<String> out = new ArrayList<>();
        for (String n : names) {
            File f = new File(dir, n);
            if (f.isDirectory() && !Files.isSymbolicLink(f.toPath())) out.add(n);
        }
        Collections.sort(out);
        return out;
    }

    /** The regular files below dir, relative to it, '/'-separated, sorted; links are skipped. */
    static List<String> walk(File dir) {
        List<String> out = new ArrayList<>();
        walk(dir, "", out);
        return out;
    }

    private static void walk(File dir, String prefix, List<String> out) {
        String[] names = dir.list();
        if (names == null) return;
        Arrays.sort(names);
        for (String n : names) {
            File f = new File(dir, n);
            if (Files.isSymbolicLink(f.toPath())) continue;
            if (f.isDirectory()) walk(f, prefix + n + "/", out);
            else if (f.isFile()) out.add(prefix + n);
        }
    }

    private static long dirSize(File dir) {
        long n = 0;
        for (String f : walk(dir)) n += new File(dir, f).length();
        return n;
    }

    private static Bedrock.Pack readPack(File dir) {
        File m = new File(dir, "manifest.json");
        if (!m.isFile()) return null;
        try {
            return Bedrock.pack(Files.readAllBytes(m.toPath()), "");
        } catch (IOException e) {
            return null;
        }
    }

    private static String modVersion(File dir) {
        try {
            com.google.gson.JsonObject o = Bedrock.lenientObject(Files.readAllBytes(new File(dir, "manifest.json").toPath()));
            return o != null && o.has("version") && o.get("version").isJsonPrimitive() ? o.get("version").getAsString() : "";
        } catch (IOException e) {
            return "";
        }
    }

    private static String levelName(File dir) {
        File f = new File(dir, "levelname.txt");
        if (!f.isFile()) return "";
        try (BufferedReader r = new BufferedReader(new InputStreamReader(new FileInputStream(f), StandardCharsets.UTF_8))) {
            String line = r.readLine();
            if (line == null) return "";
            return (line.startsWith("﻿") ? line.substring(1) : line).trim();
        } catch (IOException e) {
            return "";
        }
    }

    // #endregion
}
