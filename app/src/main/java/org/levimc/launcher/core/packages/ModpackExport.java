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
 * on the game version of the instance (the game dependency, the client game {@link ClientGame}, as a.b.c) and on
 * LeviLamina when the instance has it. Every package installed from a remote repository (a GitHub id,
 * curseforge.com/*, LeviLamina) is not bundled but becomes an exact-version dependency; only local content is embedded: worlds and packs no remote
 * package installed (as {@code mcworld} and {@code mcpack} assets with {@code src}), mod folders added by hand and the
 * files of packages installed from a file or URL (under {@code files/}), and the configuration of every mod (under
 * {@code config/mods/}, also listed in {@code preserve}). Game files and {@code .lip/} are never bundled.
 */
public final class ModpackExport {
    public static final String LEVILAMINA_ID = PackageService.LEVILAMINA_PACKAGE_ID;
    /** The file extension of a modpack, shared by lip and the launchers. */
    public static final String EXTENSION = ".mcmodpack";
    static final String PACKS = "content/packs/", WORLDS = "content/worlds/", FILES = "files/", CONFIG = "config/mods/";
    private static final String MODS = "mods", META_DIR = ".lip";

    private ModpackExport() {
    }

    public enum Kind { DEPENDENCY, CONFIG, WORLD, PACK, MOD, LOCAL_PACKAGE }

    /** An installed package as an export sees it. */
    public static final class Pkg {
        final String identity, id, version;
        final boolean explicit, remote;
        final List<String> files;
        final Collection<String> deps;

        public Pkg(String identity, String version, boolean explicit, boolean remote, List<String> files, Collection<String> deps) {
            this.identity = identity;
            int hash = identity.indexOf('#');
            this.id = hash < 0 ? identity : identity.substring(0, hash);
            this.version = version;
            this.explicit = explicit;
            this.remote = remote;
            this.files = files;
            this.deps = deps;
        }

        public static List<Pkg> of(List<PackageEngine.Installed> installed) {
            List<Pkg> out = new ArrayList<>();
            for (PackageEngine.Installed p : installed) {
                out.add(new Pkg(p.identity, p.version, p.explicit, p.remote, p.files, p.deps().keySet()));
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
        /** Workspace-relative files it puts under files/ or config/mods/. */
        final List<String> files = new ArrayList<>();
        /** The folder of a world or pack. */
        final File dir;
        /** The .mcworld or .mcpack path in the archive. */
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
        List<Pkg> locals = new ArrayList<>();
        for (Pkg p : packages) {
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
        for (Pkg p : packages) if (p.explicit && p.remote) pin(plan, deps, pinned, p);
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

        // Mods: a folder no remote package installed is shared (but its configuration); every mod's configuration.
        List<Item> configs = new ArrayList<>();
        File mods = new File(root, MODS);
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

        // Packs and worlds no package installed.
        if (gameData != null) {
            Set<String> packIds = new HashSet<>();
            for (String kind : new String[] {"behavior_packs", "resource_packs", "skin_packs"}) {
                File packs = new File(gameData, kind);
                for (String folder : subdirs(packs)) {
                    File dir = new File(packs, folder);
                    String rel = relative(root, dir);
                    if (rel == null || remoteDirs.contains(fold(rel)) || ownsBelow(localFiles, rel)) continue;
                    Bedrock.Pack pack = readPack(dir);
                    if (pack == null || !packIds.add(pack.id)) continue;
                    Item it = new Item("pack:" + pack.id, Kind.PACK, pack.name != null && !pack.name.trim().isEmpty() ? pack.name.trim()
                            : folder, pack.versionText(), dirSize(dir), false, null, dir);
                    it.archivePath = PACKS + pack.id + ".mcpack";
                    plan.items.add(it);
                }
            }
            File worlds = new File(gameData, "minecraftWorlds");
            Set<String> used = new HashSet<>();
            for (String folder : subdirs(worlds)) {
                File dir = new File(worlds, folder);
                if (!new File(dir, "level.dat").isFile()) continue;
                String name = levelName(dir);
                Item it = new Item("world:" + folder, Kind.WORLD, name.isEmpty() ? folder : name, folder, dirSize(dir), false, null, dir);
                String base = folder.replaceAll("[*?\\[\\\\]", "_"), candidate = base;
                for (int n = 2; !used.add(fold(candidate)); n++) candidate = base + " (" + n + ")";
                it.archivePath = WORLDS + candidate + ".mcworld";
                plan.items.add(it);
            }
        }
        return plan;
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
            if (it.kind == Kind.MOD || it.kind == Kind.LOCAL_PACKAGE) files |= !it.files.isEmpty();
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
        for (Item it : chosen) {
            if (it.kind != Kind.PACK) continue;
            b.append("\n[[variants.\"\".assets]]\ntype = \"mcpack\"\nsrc = ").append(str(it.archivePath)).append('\n');
        }
        for (Item it : chosen) {
            if (it.kind != Kind.WORLD) continue;
            b.append("\n[[variants.\"\".assets]]\ntype = \"mcworld\"\nsrc = ").append(str(it.archivePath)).append('\n');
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
                case WORLD:
                    storeDirectory(zip, it.archivePath, it.dir, tmpDir, counter);
                    break;
                case MOD:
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

    /** Writes the files of dir as a ZIP archive, stored (it is compressed already) as the entry name. */
    private static void storeDirectory(ZipOutputStream zip, String name, File dir, File tmpDir, Counter counter) throws IOException {
        File tmp = File.createTempFile("modpack-", ".zip", tmpDir);
        try {
            try (ZipOutputStream inner = new ZipOutputStream(new FileOutputStream(tmp))) {
                for (String f : walk(dir)) {
                    inner.putNextEntry(new ZipEntry(f));
                    try (InputStream in = new FileInputStream(new File(dir, f))) {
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
