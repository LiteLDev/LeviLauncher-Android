package org.levimc.launcher.core.packages;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import org.levimc.launcher.core.mods.FileHandler;
import org.levimc.launcher.core.packages.engine.Bedrock;
import org.levimc.launcher.core.packages.engine.PackageEngine;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

/**
 * Content packages (lip-package(7), "Internal packages"): a mod, pack, addon or world that is no LeviMC package becomes
 * the package {@code levimc.internal/<type>/<key>} the launcher defines itself, a {@code lip.toml} with one embedded
 * asset of that type, so that it is installed, listed, exported and uninstalled like any package. The classifier reads
 * the listing of a ZIP archive or folder once, in the order LeviMC package, mod, world, addon or pack.
 */
public final class ContentPackages {
    /** The domain of the packages the launcher defines itself; it is never shown ({@link LegacyVariants#displayIdentity}). */
    public static final String INTERNAL = "levimc.internal/";
    /** The file of a content package that is its asset. */
    static final String ASSET = "content";
    private static final Pattern MOD_NAME = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]*");
    private static final String LIP_TOML = "lip.toml", TOOTH_JSON = "tooth.json";

    private ContentPackages() {
    }

    /** What a ZIP archive or folder is. */
    public enum Type {
        /** A LeviMC package: lip.toml or tooth.json at its root; installed as it is. */
        PACKAGE(null),
        MOD("mcmod"),
        WORLD("mcworld"),
        ADDON("mcaddon"),
        PACK("mcpack");

        /** The asset type, which is also the second segment of the id and the file extension; null for a package. */
        public final String asset;

        Type(String asset) {
            this.asset = asset;
        }
    }

    /** The files of a ZIP archive or folder ('/'-separated, without directories) and their bytes. */
    public interface Listing {
        List<String> files();

        /** The bytes of a file of the listing, or null when it has none. */
        byte[] read(String path) throws IOException;
    }

    /** What the classifier found: the type and, for content, the id, version and name of its content package. */
    public static final class Content {
        public final Type type;
        /** {@code levimc.internal/<type>/<key>}; null for a LeviMC package. */
        public final String id;
        /** a.b.c from the manifest, else 0.0.0; null for a LeviMC package. */
        public final String version;
        /** What to call it: the mod name, the pack's header.name, the level name, else the file name. */
        public final String name;

        Content(Type type, String key, String version, String name) {
            this.type = type;
            this.id = type == Type.PACKAGE ? null : INTERNAL + type.asset + "/" + key;
            this.version = version;
            this.name = name;
        }
    }

    // #region Classifying

    /** The type a file extension names, whatever its listing holds; null for any other (".zip", a folder). */
    public static Type typeOf(String fileName) {
        String n = fileName == null ? "" : fileName.trim().toLowerCase(Locale.ROOT);
        if (n.endsWith(".mcpack")) return Type.PACK;
        if (n.endsWith(".mcaddon")) return Type.ADDON;
        if (n.endsWith(".mcworld") || n.endsWith(".mctemplate")) return Type.WORLD;
        return null;
    }

    /** Whether a file name has an extension of Bedrock content (.mcpack, .mcaddon, .mcworld, .mctemplate). */
    public static boolean isBedrockFile(String fileName) {
        return typeOf(fileName) != null;
    }

    /**
     * Classifies a ZIP archive or folder named {@code fileName}: a LeviMC package (lip.toml or tooth.json at its root),
     * then a mod (the root manifest.json of a mod, as a .mcmod has it), a world (a level.dat), an addon (several packs,
     * or a .mcpack inside) or a pack (one pack). A .mcpack, .mcaddon, .mcworld or .mctemplate is only its own type, a
     * .mcmod a package or a mod. Null when it is none of them.
     */
    public static Content classify(Listing listing, String fileName) throws IOException {
        List<String> files = new ArrayList<>();
        for (String f : listing.files()) if (!f.equals("__MACOSX") && !f.startsWith("__MACOSX/")) files.add(f);
        String lower = fileName == null ? "" : fileName.trim().toLowerCase(Locale.ROOT);
        Type only = typeOf(fileName);
        boolean mcmod = lower.endsWith(".mcmod");
        if (only == null && (files.contains(LIP_TOML) || files.contains(TOOTH_JSON))) {
            return new Content(Type.PACKAGE, null, null, stem(fileName));
        }
        if (only == null) {
            FileHandler.McmodCheck check = FileHandler.checkMcmod(files, listing.read(Bedrock.MANIFEST));
            if (check.problem == null) {
                return new Content(Type.MOD, check.modName, version(check.manifest.get("version")), check.modName);
            }
            if (mcmod) return null;
        }
        if (only == null || only == Type.WORLD) {
            Content world = world(listing, files, fileName);
            if (world != null || only == Type.WORLD) return world;
        }
        List<Bedrock.Pack> packs = new ArrayList<>();
        int nested = 0;
        for (String f : files) if (f.toLowerCase(Locale.ROOT).endsWith(".mcpack")) nested++;
        List<String> dirs = Bedrock.dirsOf(files, Bedrock.MANIFEST);
        dirs.sort((x, y) -> Bedrock.depth(x) != Bedrock.depth(y) ? Bedrock.depth(x) - Bedrock.depth(y) : x.compareTo(y));
        List<String> packDirs = new ArrayList<>();
        for (String dir : dirs) {
            boolean below = false;
            for (String pd : packDirs) below |= pd.isEmpty() || dir.startsWith(pd + "/");
            if (below) continue;
            Bedrock.Pack pack = Bedrock.pack(listing.read(dir.isEmpty() ? Bedrock.MANIFEST : dir + "/" + Bedrock.MANIFEST), dir);
            if (pack == null) continue;
            packDirs.add(dir);
            packs.add(pack);
        }
        if (packs.isEmpty() && nested == 0) return null;
        if (only == Type.PACK && packs.isEmpty()) return null;
        if (only == Type.PACK || only == null && nested == 0 && packs.size() == 1) {
            Bedrock.Pack pack = packs.get(0);
            String name = pack.name != null && !pack.name.trim().isEmpty() && !pack.name.trim().startsWith("pack.") ? pack.name.trim() : stem(fileName);
            return new Content(Type.PACK, pack.id, version(pack.version), name);
        }
        return new Content(Type.ADDON, slug(stem(fileName)), "0.0.0", stem(fileName));
    }

    private static Content world(Listing listing, List<String> files, String fileName) throws IOException {
        String dir = Bedrock.shallowest(Bedrock.dirsOf(files, Bedrock.LEVEL_DAT));
        if (dir == null) return null;
        byte[] levelName = listing.read(dir.isEmpty() ? Bedrock.LEVEL_NAME : dir + "/" + Bedrock.LEVEL_NAME);
        String name = levelName == null ? "" : Bedrock.firstLine(new ByteArrayInputStream(levelName)).trim();
        if (name.isEmpty()) name = stem(fileName);
        return new Content(Type.WORLD, slug(name), "0.0.0", name);
    }

    /**
     * A version a.b.c of a manifest: an array of three numbers, or a string "a.b.c" of them (leading zeros dropped);
     * else 0.0.0.
     */
    static String version(JsonElement v) {
        List<String> parts = new ArrayList<>();
        if (v != null && v.isJsonArray()) {
            for (JsonElement e : v.getAsJsonArray()) parts.add(e.isJsonPrimitive() ? e.getAsString() : "x");
        } else if (v != null && v.isJsonPrimitive() && v.getAsJsonPrimitive().isString()) {
            String s = v.getAsString().trim();
            if (s.startsWith("v") || s.startsWith("V")) s = s.substring(1);
            Collections.addAll(parts, s.split("\\.", -1));
        }
        if (parts.size() != 3) return "0.0.0";
        StringBuilder b = new StringBuilder();
        for (String p : parts) {
            if (!p.matches("[0-9]{1,18}")) return "0.0.0";
            b.append(b.length() == 0 ? "" : ".").append(new BigInteger(p));
        }
        return b.toString();
    }

    /**
     * The key of an addon or world: lowercase ASCII letters, digits and '-' ("content" when that leaves nothing; one
     * that looks like a major version, "v2", gets "content-" before it).
     */
    public static String slug(String name) {
        String s = (name == null ? "" : name).toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "-").replaceAll("^-+|-+$", "");
        if (s.isEmpty()) return "content";
        return s.matches("v[0-9]+") ? "content-" + s : s;
    }

    /** A file name without its directory and last extension. */
    static String stem(String fileName) {
        String n = fileName == null ? "" : fileName.trim();
        n = n.substring(Math.max(n.lastIndexOf('/'), n.lastIndexOf('\\')) + 1);
        int dot = n.lastIndexOf('.');
        return dot > 0 ? n.substring(0, dot) : n;
    }

    // #endregion

    // #region Listings

    /** The listing of a ZIP archive. */
    public static Listing zip(ZipFile zip) {
        List<String> files = new ArrayList<>();
        Map<String, ZipEntry> entries = new LinkedHashMap<>();
        for (Enumeration<? extends ZipEntry> e = zip.entries(); e.hasMoreElements(); ) {
            ZipEntry z = e.nextElement();
            if (z.isDirectory()) continue;
            String name = z.getName().replace('\\', '/');
            while (name.startsWith("./")) name = name.substring(2);
            if (name.isEmpty() || entries.containsKey(name)) continue;
            entries.put(name, z);
            files.add(name);
        }
        return new Listing() {
            @Override
            public List<String> files() {
                return files;
            }

            @Override
            public byte[] read(String path) throws IOException {
                ZipEntry z = entries.get(path);
                if (z == null) return null;
                try (InputStream in = zip.getInputStream(z)) {
                    return readAll(in);
                }
            }
        };
    }

    /** The listing of a folder (links are skipped). */
    public static Listing folder(File dir) {
        List<String> files = ModpackExport.walk(dir);
        return new Listing() {
            @Override
            public List<String> files() {
                return files;
            }

            @Override
            public byte[] read(String path) throws IOException {
                File f = new File(dir, path);
                return files.contains(path) && f.isFile() ? Files.readAllBytes(f.toPath()) : null;
            }
        };
    }

    /**
     * The listing of a ZIP archive read once as a stream: its file names, and the bytes of the files the classifier
     * reads (manifest.json, levelname.txt, lip.toml and tooth.json).
     */
    public static Listing zip(InputStream archive) throws IOException {
        List<String> files = new ArrayList<>();
        Map<String, byte[]> small = new LinkedHashMap<>();
        try (java.util.zip.ZipInputStream zip = new java.util.zip.ZipInputStream(archive)) {
            for (ZipEntry z; (z = zip.getNextEntry()) != null; ) {
                if (z.isDirectory()) continue;
                String name = z.getName().replace('\\', '/');
                while (name.startsWith("./")) name = name.substring(2);
                if (name.isEmpty() || small.containsKey(name) || files.contains(name)) continue;
                files.add(name);
                String base = name.substring(name.lastIndexOf('/') + 1);
                if (base.equals(Bedrock.MANIFEST) || base.equals(Bedrock.LEVEL_NAME) || name.equals(LIP_TOML) || name.equals(TOOTH_JSON)) {
                    small.put(name, readAll(zip));
                }
            }
        } catch (IllegalArgumentException e) {
            throw new IOException("not a valid ZIP archive", e);
        }
        return new Listing() {
            @Override
            public List<String> files() {
                return files;
            }

            @Override
            public byte[] read(String path) {
                return small.get(path);
            }
        };
    }

    /** Classifies a local ZIP archive or folder ({@link #classify}). */
    public static Content classify(File archiveOrFolder, String fileName) throws IOException {
        if (archiveOrFolder.isDirectory()) return classify(folder(archiveOrFolder), fileName);
        try (ZipFile zip = new ZipFile(archiveOrFolder)) {
            return classify(zip(zip), fileName);
        } catch (java.util.zip.ZipException e) {
            return null;
        }
    }

    // #endregion

    // #region Landing

    /** What landing gave: the local source to install, and what it is. */
    public static final class Landed {
        /** The absolute path of the package to install. */
        public final String source;
        public final Content content;

        Landed(String source, Content content) {
            this.source = source;
            this.content = content;
        }
    }

    /**
     * Makes {@code archiveOrFolder} (a local copy, named {@code fileName} by the user) installable: a LeviMC package as it
     * is; content as its content package, a folder with {@code lip.toml} and the content as its one embedded asset,
     * landed in the local store of {@code dataDir} ({@code local/<hash>}, the same content always the same path) for the
     * entry of {@code platform}. IOException when it is none of them.
     */
    public static Landed land(File dataDir, File archiveOrFolder, String fileName, String platform) throws IOException {
        Content c = classify(archiveOrFolder, fileName);
        if (c == null) throw new IOException(stem(fileName) + " is not a package, mod, world, addon or pack");
        if (c.type == Type.PACKAGE) return new Landed(archiveOrFolder.getAbsolutePath(), c);
        return new Landed(land(dataDir, c, platform, out -> {
            if (archiveOrFolder.isDirectory()) zipFolder(archiveOrFolder, out, null);
            else try (InputStream in = new FileInputStream(archiveOrFolder)) {
                copy(in, out);
            }
        }), c);
    }

    /**
     * The content package of a mod folder {@code modDir} (a mod the launcher prepared: its manifest.json is at its
     * root), named {@code modName} (its manifest's "name" becomes that when it differs); landed as {@link #land}.
     */
    public static Landed landMod(File dataDir, File modDir, String modName, String platform) throws IOException {
        String name = modName(modName);
        File manifest = new File(modDir, Bedrock.MANIFEST);
        JsonObject m = manifest.isFile() ? Bedrock.lenientObject(Files.readAllBytes(manifest.toPath())) : null;
        if (m == null) m = new JsonObject();
        m.addProperty("name", name);
        byte[] rewritten = new com.google.gson.GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create().toJson(m)
                .getBytes(StandardCharsets.UTF_8);
        Content c = new Content(Type.MOD, name, version(m.get("version")), name);
        return new Landed(land(dataDir, c, platform, out -> zipFolder(modDir, out, rewritten)), c);
    }

    /** A valid mod name for {@code name}: characters a mod name cannot have become '_' ("mod" when none is left). */
    public static String modName(String name) {
        String n = (name == null ? "" : name.trim()).replaceAll("[^A-Za-z0-9._-]", "_").replaceAll("^[._-]+", "");
        return MOD_NAME.matcher(n).matches() ? n : "mod";
    }

    private interface Writer {
        void write(OutputStream out) throws IOException;
    }

    /** Writes the content package of {@code c} into the local store; returns the path of its folder. */
    private static String land(File dataDir, Content c, String platform, Writer asset) throws IOException {
        File base = LocalSources.localDir(dataDir);
        File tmp = new File(base, ".tmp-" + UUID.randomUUID());
        File pkg = new File(tmp, LocalSources.folderName(c.type.asset + "-" + c.id.substring(c.id.lastIndexOf('/') + 1)));
        if (!pkg.mkdirs()) throw new IOException("cannot create " + pkg);
        try {
            try (OutputStream out = new FileOutputStream(new File(pkg, assetFile(c.type)))) {
                asset.write(out);
            }
            Files.write(new File(pkg, LIP_TOML).toPath(), manifest(c, platform));
            return LocalSources.importDirectory(dataDir, LocalSources.fileNode(pkg)).getAbsolutePath();
        } finally {
            org.levimc.launcher.core.packages.engine.Config.delete(tmp);
        }
    }

    /** The file of the content package that holds its asset: "content.mcpack" and so on. */
    static String assetFile(Type type) {
        return ASSET + "." + type.asset;
    }

    /** The lip.toml of a content package: its id and version, its name, and one entry with the embedded asset. */
    static byte[] manifest(Content c, String platform) {
        StringBuilder b = new StringBuilder();
        b.append("format = 4\n");
        b.append("id = ").append(ModpackExport.str(c.id)).append('\n');
        b.append("version = ").append(ModpackExport.str(c.version)).append('\n');
        if (c.name != null && !c.name.trim().isEmpty()) b.append("\n[info]\nname = ").append(ModpackExport.str(c.name.trim())).append('\n');
        b.append("\n[[variants.\"\"]]\nside = \"client\"\nplatform = ").append(ModpackExport.str(platform)).append('\n');
        b.append("assets = [{ type = ").append(ModpackExport.str(c.type.asset)).append(", src = ")
                .append(ModpackExport.str(assetFile(c.type))).append(" }]\n");
        byte[] data = b.toString().getBytes(StandardCharsets.UTF_8);
        String problem = PackageEngine.checkPackageFile(data);
        if (problem != null) throw new IllegalArgumentException(problem);
        return data;
    }

    /** Writes the files of {@code dir} as a ZIP archive; {@code manifest} (or null) replaces its root manifest.json. */
    static void zipFolder(File dir, OutputStream out, byte[] manifest) throws IOException {
        ZipOutputStream zip = new ZipOutputStream(out);
        boolean wrote = false;
        for (String f : ModpackExport.walk(dir)) {
            zip.putNextEntry(new ZipEntry(f));
            if (manifest != null && f.equals(Bedrock.MANIFEST)) {
                zip.write(manifest);
                wrote = true;
            } else {
                try (InputStream in = new FileInputStream(new File(dir, f))) {
                    copy(in, zip);
                }
            }
            zip.closeEntry();
        }
        if (manifest != null && !wrote) {
            zip.putNextEntry(new ZipEntry(Bedrock.MANIFEST));
            zip.write(manifest);
            zip.closeEntry();
        }
        zip.finish();
    }

    private static void copy(InputStream in, OutputStream out) throws IOException {
        byte[] buf = new byte[64 * 1024];
        for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
    }

    private static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        copy(in, out);
        return out.toByteArray();
    }

    // #endregion

    /** Whether an id is of a content package ({@code levimc.internal/...}). */
    public static boolean isContent(String id) {
        return id != null && id.trim().toLowerCase(Locale.ROOT).startsWith(INTERNAL);
    }

    /** The type of a content package id ("levimc.internal/mcpack/..." is PACK); null for any other id. */
    public static Type typeOfId(String id) {
        if (!isContent(id)) return null;
        String rest = id.trim().substring(INTERNAL.length());
        int slash = rest.indexOf('/');
        String asset = slash < 0 ? rest : rest.substring(0, slash);
        for (Type t : Type.values()) if (t.asset != null && t.asset.equalsIgnoreCase(asset)) return t;
        return null;
    }
}
