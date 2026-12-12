package org.levimc.launcher.core.packages.engine;

import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * The steps of installing and uninstalling packages (workspace 2, 4). It runs twice per operation: first
 * as a plan on a simulated workspace (no journal, no hooks), which makes every early failure (workspace 6
 * rule 1) happen before any change, each step checked against the workspace as the steps before it leave
 * it; then on disk, each change through the {@link Journal}. Ownership is tracked across the steps.
 */
final class Workspace {
    static final String MODS = "mods";
    private static final int NONE = 0, FILE = 1, DIR = 2;

    private final File root;
    /** Null while planning. */
    private final Journal journal;
    private final boolean runHooks;
    /** Package keys whose install or uninstall hooks do not run (the user did not confirm them). */
    private final Set<String> skipInstallHooks = new HashSet<>(), skipUninstallHooks = new HashSet<>();
    private final Cancel cancel;
    private final Listener listener;
    /** Owned path to the lowercase identity of its package. */
    private final Map<String, String> owners = new HashMap<>();
    /** Planning: what the earlier steps made of a path (it overrides the disk). */
    private final Map<String, Integer> simulated = new HashMap<>();
    private final BedrockLayout layout;
    /** The directories of the layout beside the workspace ("../..."): changes outside it stay strictly below them. */
    private final List<String> outside;
    /** The packs of each package the operation installs, in installation order: lowercase identity to packs. */
    private final Map<String, List<Bedrock.Pack>> installedPacks = new LinkedHashMap<>();
    /** The packs of each package the operation uninstalls: lowercase identity to {pack id, "b" or "r"}. */
    private final Map<String, List<String[]>> removedPacks = new LinkedHashMap<>();
    /** The world directories of the "mcworld" assets of the operation. */
    private final Set<String> assetWorlds = new LinkedHashSet<>();

    Workspace(File root, List<StateFile.Pkg> installed, Journal journal, boolean runHooks, Cancel cancel, Listener listener) {
        this(root, installed, journal, runHooks, cancel, listener, BedrockLayout.unavailable(PackageEngine.NO_LAYOUT));
    }

    Workspace(File root, List<StateFile.Pkg> installed, Journal journal, boolean runHooks, Cancel cancel, Listener listener,
              BedrockLayout layout) {
        this.layout = layout;
        this.outside = Journal.outsideRoots(layout);
        this.root = root;
        this.journal = journal;
        this.runHooks = runHooks && journal != null;
        this.cancel = cancel;
        this.listener = listener;
        for (StateFile.Pkg p : installed) for (String f : p.files) owners.put(f, Resolver.key(p.identity()));
    }

    /** Runs no install hooks of the packages {@code install}, and no uninstall hooks of {@code uninstall} (keys). */
    void skipHooks(Set<String> install, Set<String> uninstall) {
        skipInstallHooks.addAll(install);
        skipUninstallHooks.addAll(uninstall);
    }

    /** Creates {@code mods} when missing; a link there is a failure (workspace 2). */
    void prepareMods() throws PackageException {
        if (Files.isSymbolicLink(new File(root, MODS).toPath())) {
            throw new PackageException(PackageException.Kind.INVALID_WORKSPACE, null, "'mods' in the workspace is a link");
        }
        int k = kind(MODS);
        if (k == FILE) throw conflict("'mods' in the workspace is not a directory");
        if (k == NONE) mkdir(MODS);
    }

    /** Uninstalls an installed package (workspace 4). */
    void uninstall(StateFile.Pkg p, Manifest.Entry e) throws PackageException {
        String me = Resolver.key(p.identity());
        if (e.hasPacks() && layout.unavailable == null) {
            List<String[]> packs = new ArrayList<>();
            for (String f : p.files) {
                String[] parts = f.split("/");
                if (parts.length < 2 || !parts[parts.length - 1].equalsIgnoreCase(Bedrock.MANIFEST)) continue;
                String dir = Bedrock.parent(f), parent = Bedrock.parent(dir), id = dir.substring(dir.lastIndexOf('/') + 1);
                if (parent.equalsIgnoreCase(layout.behaviorPacks)) packs.add(new String[] {id, "b"});
                if (parent.equalsIgnoreCase(layout.resourcePacks)) packs.add(new String[] {id, "r"});
            }
            removedPacks.put(me, packs);
        }
        boolean uninstallHooks = !skipUninstallHooks.contains(me);
        if (uninstallHooks) hooks(e.preUninstall, p.identity(), "pre_uninstall");
        for (String f : p.files) if (me.equals(owners.get(f))) owners.remove(f);
        int done = 0;
        for (String f : p.files) {
            cancel.check();
            listener.progress("remove:" + p.identity(), Listener.Stage.REMOVE, p.identity(), done++, p.files.size(), false);
            if (!matchesAny(e.preserve, f) && kind(f) == FILE) delete(f);
        }
        for (String glob : e.purge) {
            String[] segs = (glob.endsWith("/") ? glob.substring(0, glob.length() - 1) : glob).split("/");
            int literal = 0;
            while (literal < segs.length - 1 && !Glob.hasMeta(segs[literal])) literal++;
            String base = String.join("/", Arrays.asList(segs).subList(0, literal));
            int depth = glob.contains("**") ? Integer.MAX_VALUE : segs.length - literal;
            if (base.isEmpty() || kind(base) == DIR) purge(glob, base, depth);
        }
        listener.progress("remove:" + p.identity(), Listener.Stage.REMOVE, p.identity(), p.files.size(), p.files.size(), false);
        if (uninstallHooks) hooks(e.postUninstall, p.identity(), "post_uninstall");
    }

    void removeDisabledManifests(StateFile.Pkg removed, Manifest.Entry entry) throws PackageException {
        for (String f : removed.files) {
            String[] parts = f.split("/", -1);
            if (parts.length != 3 || !parts[0].equalsIgnoreCase(MODS) || !parts[2].equals("manifest.json")) continue;
            if (matchesAny(entry.preserve, f) || kind(f) != NONE) continue;
            String disabled = f + ".close";
            boolean owned = false;
            for (String path : owners.keySet()) {
                if (path.equalsIgnoreCase(f) || path.equalsIgnoreCase(disabled)) {
                    owned = true;
                    break;
                }
            }
            if (!owned && !matchesAny(entry.preserve, disabled) && kind(disabled) == FILE) delete(disabled);
        }
    }

    /** Deletes the paths below {@code dir} that match {@code glob} exactly, {@code depth} levels down. */
    private void purge(String glob, String dir, int depth) throws PackageException {
        for (String name : list(dir)) {
            String path = dir.isEmpty() ? name : dir + "/" + name;
            boolean isDir = kind(path) == DIR;
            if (path.equals(Journal.DIR)) continue;
            boolean match = !path.equals(MODS) && (glob.endsWith("/")
                    ? isDir && Glob.matches(glob.substring(0, glob.length() - 1), path) : !isDir && Glob.matches(glob, path));
            if (match) deleteAll(path, isDir);
            else if (isDir && depth > 1) purge(glob, path, depth - 1);
        }
    }

    /** Deletes a file, or a directory with everything below it, sparing files that packages own. */
    private void deleteAll(String path, boolean isDir) throws PackageException {
        cancel.check();
        if (!isDir) {
            if (!owners.containsKey(path)) delete(path);
            return;
        }
        for (String name : list(path)) deleteAll(path + "/" + name, kind(path + "/" + name) == DIR);
        deleteOnCommit(path);
    }

    void importLocalMod(String folder, Archive archive, java.util.function.Predicate<String> replace)
            throws PackageException {
        prepareMods();
        String prefix = MODS + "/" + folder + "/";
        String manifest = prefix + Bedrock.MANIFEST;
        String disabled = manifest + ".close";
        boolean wasDisabled = kind(disabled) == FILE;
        for (String path : archive.files()) {
            cancel.check();
            String dest = prefix + path;
            boolean disabledManifest = wasDisabled && dest.equals(manifest);
            if (disabledManifest) dest = disabled;
            checkWrite(dest, null);
            if (!disabledManifest && kind(dest) == FILE && !replace.test(path)) continue;
            createParents(dest);
            write(dest, archive, path);
        }
        if (wasDisabled && kind(manifest) == FILE) delete(manifest);
    }

    private void createParents(String path) throws PackageException {
        for (int i = firstParentEnd(path); i >= 0; i = path.indexOf('/', i + 1)) {
            String parent = path.substring(0, i);
            if (kind(parent) == NONE) mkdir(parent);
        }
    }

    /** Installs a package (workspace 4); returns the files it owns, in the order written. */
    List<String> install(Resolver r, Resolver.Candidate c, boolean restoreMissing) throws PackageException {
        String me = Resolver.key(c.identity);
        Manifest.Entry e = c.entry;
        Map<String, Object[]> writes = new LinkedHashMap<>(); // destination -> {archive, path in it, owned}
        List<Bedrock.Pack> packs = new ArrayList<>();
        for (int ai = 0; ai < e.assets.size(); ai++) {
            Manifest.Asset a = e.assets.get(ai);
            if (a.bedrock() && layout.unavailable != null) {
                throw new PackageException(PackageException.Kind.INVALID_WORKSPACE, c.source.toString(), "Cannot install "
                        + c.identity + ": its asset " + ai + " (" + a.describe() + ") is Bedrock content, which " + layout.unavailable + ".");
            }
            Archive archive = r.asset(c, a);
            if (a.bedrock()) {
                bedrock(r, c, ai, a, archive, writes, packs);
                continue;
            }
            if (a.type.equals("mcmod")) {
                for (String f : archive.files()) put(writes, MODS + "/" + c.modName(a) + "/" + f, archive, f);
                continue;
            }
            List<String> files = new ArrayList<>(archive.files());
            if (a.type.equals("self")) files.remove(c.manifest.packageFile);
            for (Manifest.Place pl : a.place) {
                String prefix = pl.src;
                if (pl.form == Manifest.Place.Form.GLOB) {
                    String[] segs = pl.src.split("/");
                    StringBuilder b = new StringBuilder();
                    for (int i = 0; i < segs.length - 1 && !Glob.hasMeta(segs[i]); i++) b.append(segs[i]).append('/');
                    prefix = b.toString();
                }
                int n = 0;
                for (String f : files) {
                    boolean hit = pl.form == Manifest.Place.Form.FILE ? f.equals(pl.src)
                            : pl.form == Manifest.Place.Form.DIRECTORY ? f.startsWith(pl.src) : Glob.matches(pl.src, f);
                    if (!hit) continue;
                    n++;
                    put(writes, pl.form == Manifest.Place.Form.FILE ? pl.dest : pl.dest + f.substring(prefix.length()), archive, f);
                }
                if (n == 0 && pl.form != Manifest.Place.Form.GLOB) {
                    throw new PackageException(PackageException.Kind.INVALID_PACKAGE, c.source.toString(),
                            "The " + a.type + " asset of " + c.identity + " has no file " + (pl.form == Manifest.Place.Form.FILE
                                    ? "'" + pl.src + "'" : "below '" + pl.src + "'"));
                }
            }
        }
        boolean installHooks = !skipInstallHooks.contains(me);
        if (installHooks) hooks(e.preInstall, c.identity, "pre_install");
        List<String> owned = new ArrayList<>();
        boolean wroteFiles = false;
        for (Map.Entry<String, Object[]> w : writes.entrySet()) {
            cancel.check();
            listener.progress("place:" + c.identity, Listener.Stage.PLACE, c.identity, owned.size(), writes.size(), false);
            String dest = w.getKey();
            boolean own = (Boolean) w.getValue()[2];
            checkWrite(dest, own ? me : null);
            boolean exists = kind(dest) == FILE;
            if (exists && matchesAny(e.preserve, dest)) continue;
            if (!restoreMissing || !exists) {
                createParents(dest);
                write(dest, (Archive) w.getValue()[0], (String) w.getValue()[1]);
                wroteFiles = true;
            }
            if (!own) continue;
            owners.put(dest, me);
            owned.add(dest);
        }
        if (e.hasPacks() && (!restoreMissing || wroteFiles)) {
            packs.sort((x, y) -> x.id.compareTo(y.id));
            installedPacks.put(me, packs);
        }
        listener.progress("place:" + c.identity, Listener.Stage.PLACE, c.identity, writes.size(), writes.size(), false);
        if (installHooks) hooks(e.postInstall, c.identity, "post_install");
        return owned;
    }

    /** Adds a write, the later one winning; '.'-segments and empty segments of archive paths are dropped. */
    private static void put(Map<String, Object[]> writes, String dest, Archive a, String src) {
        put(writes, dest, a, src, true);
    }

    private static void put(Map<String, Object[]> writes, String dest, Archive a, String src, boolean owned) {
        StringBuilder b = new StringBuilder();
        for (String s : dest.split("/")) if (!s.isEmpty() && !s.equals(".")) b.append(b.length() == 0 ? "" : "/").append(s);
        if (b.length() == 0) return;
        writes.remove(b.toString());
        writes.put(b.toString(), new Object[] {a, src, owned});
    }

    /** Plans the writes of the Bedrock content asset i (lip-workspace(7), "Bedrock content"). */
    private void bedrock(Resolver r, Resolver.Candidate c, int i, Manifest.Asset a, Archive archive,
                         Map<String, Object[]> writes, List<Bedrock.Pack> packs) throws PackageException {
        List<String> files = archive.files();
        switch (a.type) {
            case "mcpack": {
                String dir = Bedrock.shallowest(Bedrock.dirsOf(files, Bedrock.MANIFEST));
                Bedrock.Pack pack = dir == null ? null : readPack(archive, dir);
                if (pack == null) throw notBedrock(c, i, a, "has no manifest.json of a pack (a JSON object with header.uuid, a UUID, and header.version)");
                addPack(archive, pack, writes, packs);
                break;
            }
            case "mcaddon": {
                int found = 0;
                List<String> nested = new ArrayList<>();
                for (String f : files) if (f.toLowerCase(Locale.ROOT).endsWith(".mcpack")) nested.add(f);
                Collections.sort(nested);
                for (String name : nested) {
                    Archive n;
                    try {
                        n = Archive.nested(archive, name, "The file '" + name + "' of asset " + i + " (" + a.describe() + ") of " + c.identity);
                    } catch (PackageException e) {
                        throw new PackageException(e.kind, c.source.toString(), "Cannot install " + c.identity + ": " + e.getMessage()
                                + ". Report this to the author of the package.", e);
                    }
                    r.hold(n);
                    String dir = Bedrock.shallowest(Bedrock.dirsOf(n.files(), Bedrock.MANIFEST));
                    Bedrock.Pack pack = dir == null ? null : readPack(n, dir);
                    if (pack == null) throw notBedrock(c, i, a, "holds '" + name + "', which has no manifest.json of a pack");
                    addPack(n, pack, writes, packs);
                    found++;
                }
                List<String> dirs = Bedrock.dirsOf(files, Bedrock.MANIFEST);
                dirs.sort((x, y) -> Bedrock.depth(x) != Bedrock.depth(y) ? Bedrock.depth(x) - Bedrock.depth(y) : x.compareTo(y));
                List<String> packDirs = new ArrayList<>();
                for (String dir : dirs) {
                    if (dir.isEmpty()) continue;
                    boolean below = false;
                    for (String pd : packDirs) below |= dir.startsWith(pd + "/");
                    if (below) continue;
                    Bedrock.Pack pack = readPack(archive, dir);
                    if (pack == null) continue;
                    packDirs.add(dir);
                    addPack(archive, pack, writes, packs);
                    found++;
                }
                if (found == 0) throw notBedrock(c, i, a, "holds no pack (a .mcpack file, or a directory with the manifest.json of a pack)");
                break;
            }
            default: { // mcworld
                String world = Bedrock.shallowest(Bedrock.dirsOf(files, Bedrock.LEVEL_DAT));
                if (world == null) throw notBedrock(c, i, a, "has no level.dat of a world");
                String prefix = world.isEmpty() ? "" : world + "/";
                String levelName = "";
                if (archive.isFile(prefix + Bedrock.LEVEL_NAME)) {
                    try {
                        levelName = Bedrock.firstLine(archive.open(prefix + Bedrock.LEVEL_NAME));
                    } catch (IOException e) {
                        throw Journal.io("Cannot read " + prefix + Bedrock.LEVEL_NAME + " of an archive", e);
                    }
                }
                String directory = layout.worlds + "/" + Bedrock.worldName(levelName, a.embedded() ? a.src : a.urls.get(0));
                assetWorlds.add(directory);
                if (kind(directory) != NONE) return;
                for (String f : files) {
                    if (f.startsWith(prefix)) put(writes, directory + "/" + f.substring(prefix.length()), archive, f, false);
                }
            }
        }
    }

    private static Bedrock.Pack readPack(Archive archive, String dir) throws PackageException {
        try {
            byte[] m = archive.read(dir.isEmpty() ? Bedrock.MANIFEST : dir + "/" + Bedrock.MANIFEST);
            return m == null ? null : Bedrock.pack(m, dir);
        } catch (IOException e) {
            throw Journal.io("Cannot read the manifest.json of a pack", e);
        }
    }

    /** Writes a pack into each of its pack directories; behavior and resource packs become packs of the package. */
    private void addPack(Archive archive, Bedrock.Pack pack, Map<String, Object[]> writes, List<Bedrock.Pack> packs) {
        String prefix = pack.dir.isEmpty() ? "" : pack.dir + "/";
        List<String> targets = new ArrayList<>();
        if (pack.behavior) targets.add(layout.behaviorPacks + "/" + pack.id + "/");
        if (pack.resource) targets.add(layout.resourcePacks + "/" + pack.id + "/");
        if (pack.skin && layout.skinPacks != null) targets.add(layout.skinPacks + "/" + pack.id + "/");
        for (String t : targets) {
            for (String f : archive.files()) if (f.startsWith(prefix)) put(writes, t + f.substring(prefix.length()), archive, f);
        }
        if (pack.behavior || pack.resource) {
            packs.removeIf(q -> q.id.equals(pack.id));
            packs.add(pack);
        }
    }

    private static PackageException notBedrock(Resolver.Candidate c, int i, Manifest.Asset a, String reason) {
        return new PackageException(PackageException.Kind.INVALID_PACKAGE, c.source.toString(), "Cannot install " + c.identity
                + ": asset " + i + " (" + a.describe() + ") " + reason + ", so nothing was changed. Report this to the"
                + " author of the package.");
    }

    /**
     * Activating packs (lip-workspace(7), "Bedrock content"), once per operation after its uninstalls and installs:
     * the pack lists of every world of the layout and of each world of an "mcworld" asset drop the packs of
     * packages uninstalled and not installed again, and list the packs of the packages installed.
     */
    void activatePacks() throws PackageException {
        if (layout.unavailable != null || installedPacks.isEmpty() && removedPacks.isEmpty()) return;
        Set<String> targets = new LinkedHashSet<>();
        if (kind(layout.worlds) == DIR) for (String name : list(layout.worlds)) if (kind(layout.worlds + "/" + name) == DIR) targets.add(layout.worlds + "/" + name);
        targets.addAll(assetWorlds);
        Set<String> gone = new HashSet<>();
        for (Map.Entry<String, List<String[]>> p : removedPacks.entrySet()) {
            if (installedPacks.containsKey(p.getKey())) continue;
            for (String[] pack : p.getValue()) gone.add(pack[1] + Resolver.key(pack[0]));
        }
        for (String world : targets) {
            for (boolean behavior : new boolean[] {true, false}) {
                cancel.check();
                String file = world + "/" + (behavior ? Bedrock.WORLD_BEHAVIOR_PACKS : Bedrock.WORLD_RESOURCE_PACKS);
                int k = kind(file);
                if (k == DIR) throw conflict(file + " is a directory in the workspace");
                if (k == FILE && journal == null && simulated.containsKey(file)) continue; // written by this operation
                JsonArray list = new JsonArray();
                if (k == FILE) {
                    try {
                        list = Bedrock.lenientArray(Files.readAllBytes(Journal.resolve(root, file).toPath()));
                    } catch (IOException e) {
                        throw Journal.io("Cannot read " + file, e);
                    }
                    if (list == null) {
                        throw new PackageException(PackageException.Kind.INVALID_WORKSPACE, null, "Cannot activate packs: " + file
                                + " is not a JSON array");
                    }
                }
                JsonArray old = list.deepCopy();
                String kindKey = behavior ? "b" : "r";
                for (int i = list.size() - 1; i >= 0; i--) {
                    String id = packId(list.get(i));
                    if (id != null && gone.contains(kindKey + Resolver.key(id))) list.remove(i);
                }
                for (List<Bedrock.Pack> packs : installedPacks.values()) {
                    for (Bedrock.Pack pack : packs) {
                        if (behavior ? !pack.behavior : !pack.resource) continue;
                        JsonObject member = null;
                        for (JsonElement m : list) {
                            String id = packId(m);
                            if (id != null && id.equalsIgnoreCase(pack.id)) {
                                member = m.getAsJsonObject();
                                break;
                            }
                        }
                        if (member == null) {
                            member = new JsonObject();
                            member.addProperty("pack_id", pack.id);
                            list.add(member);
                        }
                        member.add("version", pack.version.deepCopy());
                    }
                }
                if (list.equals(old)) continue;
                createParents(file);
                byte[] data = new GsonBuilder().setPrettyPrinting().create().toJson(list).getBytes(java.nio.charset.StandardCharsets.UTF_8);
                if (journal == null) simulated.put(file, FILE);
                else journal.writeFile(file, new ByteArrayInputStream(data));
            }
        }
    }

    private static String packId(JsonElement m) {
        if (m == null || !m.isJsonObject()) return null;
        JsonElement id = m.getAsJsonObject().get("pack_id");
        return id != null && id.isJsonPrimitive() && id.getAsJsonPrimitive().isString() ? id.getAsString() : null;
    }

    /** The write rules of workspace 4, and a file never replaces a directory or goes below a file; me is null for a file no package owns. */
    private void checkWrite(String dest, String me) throws PackageException {
        String low = Resolver.key(dest); // .LIP names .lip on a case-insensitive file system (shared storage)
        if (low.equals(Journal.DIR) || low.startsWith(Journal.DIR + "/")) throw conflict("A package cannot write " + dest);
        if (!Journal.safe(dest, outside)) throw conflict("A package cannot write " + dest);
        String owner = owners.get(dest);
        if (owner != null && me != null && !owner.equals(me)) throw conflict(dest + " is owned by " + owner);
        if (kind(dest) == DIR) throw conflict(dest + " is a directory in the workspace");
        for (int i = firstParentEnd(dest); i >= 0; i = dest.indexOf('/', i + 1)) {
            if (kind(dest.substring(0, i)) == FILE) throw conflict(dest.substring(0, i) + " is not a directory in the workspace");
        }
    }

    private static PackageException conflict(String message) {
        return new PackageException(PackageException.Kind.CONFLICT, null, message);
    }

    static boolean matchesAny(List<String> globs, String path) {
        for (String g : globs) if (Glob.matches(g, path)) return true;
        return false;
    }

    // The workspace: simulated while planning, else on disk through the journal.

    private int firstParentEnd(String path) {
        for (String dir : outside) {
            if (path.startsWith(dir + "/")) return dir.length();
        }
        return path.indexOf('/');
    }

    /** NONE, FILE (a link too) or DIR; NONE below anything but a directory. */
    private int kind(String path) {
        Integer k = simulated.get(path);
        if (k != null) return k;
        int slash = path.lastIndexOf('/');
        if (slash > 0 && !outside.contains(path) && kind(path.substring(0, slash)) != DIR) return NONE;
        File f = Journal.resolve(root, path);
        return Files.isDirectory(f.toPath(), LinkOption.NOFOLLOW_LINKS) ? DIR : Files.exists(f.toPath(), LinkOption.NOFOLLOW_LINKS) ? FILE : NONE;
    }

    /** The names in a directory, sorted. */
    private List<String> list(String dir) {
        List<String> names = new ArrayList<>();
        String[] onDisk = dir.isEmpty() || kind(dir) == DIR ? Journal.resolve(root, dir).list() : null;
        if (onDisk != null) names.addAll(Arrays.asList(onDisk));
        String prefix = dir.isEmpty() ? "" : dir + "/";
        for (String p : simulated.keySet()) {
            if (p.startsWith(prefix) && p.indexOf('/', prefix.length()) < 0 && !names.contains(p.substring(prefix.length()))) {
                names.add(p.substring(prefix.length()));
            }
        }
        names.removeIf(n -> kind(prefix + n) == NONE);
        names.sort(null);
        return names;
    }

    private void mkdir(String path) throws PackageException {
        if (journal == null) {
            simulated.put(path, DIR);
        } else if (isOutside(path) && !Journal.below(path, outside)) {
            File f = Journal.resolve(root, path);
            if (!outside.contains(path) || !f.mkdirs() && !Files.isDirectory(f.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                throw Journal.io("Cannot create the directory " + path, null);
            }
        } else {
            journal.createDirectory(path);
        }
    }

    /** Whether a path leaves the workspace (it starts with '..'). */
    private static boolean isOutside(String path) {
        return path.equals("..") || path.startsWith("../");
    }

    private void write(String path, Archive a, String src) throws PackageException {
        if (journal == null) {
            simulated.put(path, FILE);
            return;
        }
        try {
            journal.writeFile(path, a.open(src));
        } catch (IOException e) {
            throw Journal.io("Cannot read " + src + " of an archive", e);
        }
    }

    /** Deletes a file; the directories above it, except {@code mods}, go when the operation completes if empty. */
    private void delete(String path) throws PackageException {
        if (!Journal.safe(path, outside)) throw conflict("A package operation cannot delete " + path);
        if (journal == null) simulated.put(path, NONE);
        else journal.deleteFile(path);
        if (path.indexOf('/') > 0) deleteOnCommit(path.substring(0, path.lastIndexOf('/')));
    }

    /** Records {@code dir} and the directories above it, except {@code mods}, for deletion at completion when empty. */
    private void deleteOnCommit(String dir) throws PackageException {
        for (int i = dir.length(); journal != null && i > 0; i = dir.lastIndexOf('/', i - 1)) {
            String d = dir.substring(0, i);
            // Never a directory of the layout beside the workspace, nor anything above it.
            if (isOutside(d) && !Journal.below(d, outside)) break;
            if (!d.equals(MODS)) journal.deleteDirectoryOnCommit(d);
        }
    }

    /**
     * Runs hook commands with {@code sh -c} in the workspace. Each runs in its own session so that cancelling
     * kills its whole process group; standard output and error go to the log.
     */
    private void hooks(List<String> commands, String pkg, String member) throws PackageException {
        if (!runHooks) return;
        for (String command : commands) {
            cancel.check();
            listener.log(Listener.Level.INFO, pkg + " " + member + ": " + command);
            listener.progress("script:" + pkg, Listener.Stage.SCRIPTS, pkg, 0, -1, false);
            Process p;
            try {
                p = new ProcessBuilder("sh", "-c", "echo $$; command -v setsid >/dev/null 2>&1 && exec setsid sh -c \"$0\"; "
                        + "exec sh -c \"$0\"", command).directory(root).redirectErrorStream(true).start();
            } catch (IOException e) {
                throw Journal.io("Cannot run a hook command of " + pkg, e);
            }
            String[] pid = new String[1];
            int exit;
            try (Cancel.Handle h = cancel.onCancel(() -> kill(p, pid[0]));
                 BufferedReader out = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
                p.getOutputStream().close();
                pid[0] = out.readLine();
                if (cancel.isCancelled()) kill(p, pid[0]);
                for (String line; (line = out.readLine()) != null; ) listener.log(Listener.Level.INFO, line);
                exit = p.waitFor();
            } catch (IOException | InterruptedException e) {
                kill(p, pid[0]);
                cancel.check();
                throw new PackageException(PackageException.Kind.HOOK_FAILED, pkg, "A hook command of " + pkg + " failed: " + e, e);
            }
            cancel.check();
            listener.progress("script:" + pkg, Listener.Stage.SCRIPTS, pkg, 1, 1, false);
            if (exit != 0) {
                throw new PackageException(PackageException.Kind.HOOK_FAILED, pkg,
                        "The " + member + " hook command of " + pkg + " exited with " + exit + ": " + command);
            }
        }
    }

    /** Kills the hook's process group (its pid is its group id under setsid), then the process. */
    private static void kill(Process p, String pid) {
        if (pid != null && pid.matches("[0-9]+")) {
            try {
                new ProcessBuilder("sh", "-c", "kill -9 -" + pid + " 2>/dev/null || kill -9 " + pid + " 2>/dev/null").start().waitFor();
            } catch (IOException | InterruptedException ignored) {
                // destroyed below
            }
        }
        p.destroy();
    }
}
