package org.levimc.launcher.core.packages;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import org.levimc.launcher.core.mods.config.TextFormats;
import org.levimc.lip.Cancel;
import org.levimc.lip.ErrorCodes;
import org.levimc.lip.LipException;
import org.levimc.lip.host.AdoptedContent;
import org.levimc.lip.host.ArchiveReader;
import org.levimc.lip.host.AssetFinalizeRequest;
import org.levimc.lip.host.AssetHandler;
import org.levimc.lip.host.AssetPlanRequest;
import org.levimc.lip.host.AssetPlanResult;
import org.levimc.lip.host.FileWrite;
import org.levimc.lip.host.PackageAssetState;
import org.levimc.lip.host.PlannedWrite;
import org.levimc.lip.host.UnownedScanRequest;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Android {@link AssetHandler} for client workspaces: handles {@code mcmod}, {@code mcpack}, {@code mcaddon},
 * and {@code mcworld} assets against a {@link BedrockLayout}, updates world pack activation lists atomically,
 * and scans unowned content for {@code Engine.adopt}.
 */
public final class AndroidAssetHandler implements AssetHandler {
    private static final String MODS_DIR = "mods";
    private static final Pattern MOD_NAME = Pattern.compile("^[A-Za-z0-9][A-Za-z0-9._-]*$");
    private static final Gson PRETTY_GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final Gson COMPACT_GSON = new Gson();
    private static final String NO_LAYOUT = "this instance cannot hold, as where its game keeps its data is not known";

    private final BedrockLayout layout;

    public AndroidAssetHandler(BedrockLayout layout) {
        this.layout = layout != null ? layout : BedrockLayout.unavailable(NO_LAYOUT);
    }

    @Override
    public boolean handles(String assetType) {
        return "mcmod".equals(assetType) || "mcpack".equals(assetType)
                || "mcaddon".equals(assetType) || "mcworld".equals(assetType);
    }

    @Override
    public AssetPlanResult planInstall(AssetPlanRequest request, Cancel cancel) throws LipException {
        if (cancel != null) cancel.check();
        switch (request.assetType()) {
            case "mcmod":
                return planMcmod(request, cancel);
            case "mcpack":
                return planMcpack(request, cancel);
            case "mcaddon":
                return planMcaddon(request, cancel);
            case "mcworld":
                return planMcworld(request, cancel);
            default:
                throw new LipException(ErrorCodes.ERR_PKG_UNSUPPORTED_ASSET,
                        "Asset type '" + request.assetType() + "' is not supported.");
        }
    }

    private AssetPlanResult planMcmod(AssetPlanRequest req, Cancel cancel) throws LipException {
        File modsFull = new File(req.workspace(), MODS_DIR);
        if (Files.isSymbolicLink(modsFull.toPath())) {
            throw new LipException(ErrorCodes.ERR_PKG_OPERATION_FAILED,
                    "The mods directory '" + modsFull + "' is a symbolic link, but LeviLauncher only installs into a real directory.");
        }
        ArchiveReader archive = req.archive();
        List<String> files = archive.files();
        if (!files.contains(Bedrock.MANIFEST)) {
            throw new LipException(ErrorCodes.ERR_PKG_INVALID_PACKAGE,
                    "Cannot install " + req.packageIdentity() + " " + req.packageVersion()
                            + ": its asset of type \"mcmod\" has no manifest.json at the root of its archive.");
        }
        byte[] manifestBytes = archive.open(Bedrock.MANIFEST, cancel);
        String modName = readModNameStrict(manifestBytes, req.packageIdentity(), req.packageVersion());

        List<String> existing = readStringArrayState(req.existingState(), "mods");
        for (String m : existing) {
            if (m.equalsIgnoreCase(modName)) {
                throw new LipException(ErrorCodes.ERR_PKG_OPERATION_FAILED,
                        "Cannot install " + req.packageIdentity() + " " + req.packageVersion()
                                + ": multiple assets of type \"mcmod\" have the same mod name '" + modName + "'.");
            }
        }
        List<String> nextMods = new ArrayList<>(existing);
        nextMods.add(modName);

        List<PlannedWrite> writes = new ArrayList<>(files.size());
        for (String f : files) {
            writes.add(new PlannedWrite(MODS_DIR + "/" + modName + "/" + f, archive, f, null, true, false));
        }
        return new AssetPlanResult(writes, writeStringArrayState("mods", nextMods));
    }

    private void requireBedrockLayout(AssetPlanRequest req) throws LipException {
        if (layout.unavailable != null && !layout.unavailable.isEmpty()) {
            throw new LipException(ErrorCodes.ERR_PKG_OPERATION_FAILED,
                    "Cannot install " + req.packageIdentity() + " " + req.packageVersion()
                            + ": asset of type \"" + req.assetType() + "\" is Bedrock content, which "
                            + layout.unavailable + ".");
        }
    }

    private AssetPlanResult planMcpack(AssetPlanRequest req, Cancel cancel) throws LipException {
        requireBedrockLayout(req);
        ArchiveReader archive = req.archive();
        String dir = Bedrock.shallowest(Bedrock.dirsOf(archive.files(), Bedrock.MANIFEST));
        Bedrock.Pack pack = dir == null ? null : readPack(archive, dir, cancel);
        if (pack == null) {
            throw new LipException(ErrorCodes.ERR_PKG_INVALID_PACKAGE,
                    "Cannot install " + req.packageIdentity() + " " + req.packageVersion()
                            + ": asset of type \"mcpack\" has no manifest.json of a pack (a JSON object with header.uuid, a UUID, and header.version).");
        }
        List<PackRecord> packs = readPacksState(req.existingState());
        List<PlannedWrite> writes = new ArrayList<>();
        addPackWrites(archive, null, pack, writes, packs);
        return new AssetPlanResult(writes, writePacksState(packs));
    }

    private AssetPlanResult planMcaddon(AssetPlanRequest req, Cancel cancel) throws LipException {
        requireBedrockLayout(req);
        ArchiveReader archive = req.archive();
        List<String> files = archive.files();
        List<PackRecord> packs = readPacksState(req.existingState());
        List<PlannedWrite> writes = new ArrayList<>();
        int found = 0;

        List<String> nested = new ArrayList<>();
        for (String f : files) {
            if (f.toLowerCase(Locale.ROOT).endsWith(".mcpack")) nested.add(f);
        }
        Collections.sort(nested);
        for (String name : nested) {
            if (cancel != null) cancel.check();
            byte[] zipBytes = archive.open(name, cancel);
            ZipBytesArchiveReader nestedReader = ZipBytesArchiveReader.parse(zipBytes, name);
            String dir = Bedrock.shallowest(Bedrock.dirsOf(nestedReader.files(), Bedrock.MANIFEST));
            Bedrock.Pack pack = dir == null ? null : readPack(nestedReader, dir, cancel);
            if (pack == null) {
                throw new LipException(ErrorCodes.ERR_PKG_INVALID_PACKAGE,
                        "Cannot install " + req.packageIdentity() + " " + req.packageVersion()
                                + ": asset of type \"mcaddon\" holds '" + name + "', which has no manifest.json of a pack.");
            }
            addPackWrites(nestedReader, nestedReader, pack, writes, packs);
            found++;
        }

        List<String> dirs = Bedrock.dirsOf(files, Bedrock.MANIFEST);
        dirs.sort((a, b) -> {
            int da = Bedrock.depth(a), db = Bedrock.depth(b);
            return da != db ? Integer.compare(da, db) : a.compareTo(b);
        });
        List<String> packDirs = new ArrayList<>();
        for (String dir : dirs) {
            if (dir.isEmpty()) continue;
            boolean below = false;
            for (String pd : packDirs) {
                if (dir.startsWith(pd + "/")) {
                    below = true;
                    break;
                }
            }
            if (below) continue;
            Bedrock.Pack pack = readPack(archive, dir, cancel);
            if (pack == null) continue;
            packDirs.add(dir);
            addPackWrites(archive, null, pack, writes, packs);
            found++;
        }
        if (found == 0) {
            throw new LipException(ErrorCodes.ERR_PKG_INVALID_PACKAGE,
                    "Cannot install " + req.packageIdentity() + " " + req.packageVersion()
                            + ": asset of type \"mcaddon\" holds no pack (a .mcpack file, or a directory with the manifest.json of a pack).");
        }
        return new AssetPlanResult(writes, writePacksState(packs));
    }

    private AssetPlanResult planMcworld(AssetPlanRequest req, Cancel cancel) throws LipException {
        requireBedrockLayout(req);
        ArchiveReader archive = req.archive();
        List<String> files = archive.files();
        String worldDir = Bedrock.shallowest(Bedrock.dirsOf(files, Bedrock.LEVEL_DAT));
        if (worldDir == null) {
            throw new LipException(ErrorCodes.ERR_PKG_INVALID_PACKAGE,
                    "Cannot install " + req.packageIdentity() + " " + req.packageVersion()
                            + ": asset of type \"mcworld\" has no level.dat of a world.");
        }
        if (layout.worlds == null || layout.worlds.isEmpty()) {
            throw new LipException(ErrorCodes.ERR_PKG_OPERATION_FAILED,
                    "Cannot install " + req.packageIdentity() + " " + req.packageVersion()
                            + ": no worlds directory is configured.");
        }
        String prefix = worldDir.isEmpty() ? "" : worldDir + "/";
        String levelName = "";
        String levelNameKey = prefix + Bedrock.LEVEL_NAME;
        if (files.contains(levelNameKey)) {
            byte[] bytes = archive.open(levelNameKey, cancel);
            try {
                levelName = Bedrock.firstLine(new ByteArrayInputStream(bytes));
            } catch (IOException e) {
                throw new LipException(ErrorCodes.ERR_PKG_OPERATION_FAILED,
                        "Cannot read " + levelNameKey + ": " + e.getMessage(), e);
            }
        }
        String directory = trimTrailingSlash(layout.worlds) + "/" + Bedrock.worldName(levelName, req.assetHint());
        List<String> worlds = new ArrayList<>(readStringArrayState(req.existingState(), "worlds"));
        boolean alreadyListed = false;
        for (String w : worlds) {
            if (w.equalsIgnoreCase(directory)) {
                alreadyListed = true;
                break;
            }
        }
        if (!alreadyListed) worlds.add(directory);
        String state = writeStringArrayState("worlds", worlds);

        File fullDir = new File(req.workspace(), directory);
        if (Files.exists(fullDir.toPath(), LinkOption.NOFOLLOW_LINKS)) {
            return new AssetPlanResult(Collections.emptyList(), state);
        }

        List<PlannedWrite> writes = new ArrayList<>();
        for (String f : files) {
            if (!f.startsWith(prefix)) continue;
            writes.add(new PlannedWrite(directory + "/" + f.substring(prefix.length()), archive, f, null, false, true));
        }
        return new AssetPlanResult(writes, state);
    }

    @Override
    public List<FileWrite> finalizeAssets(AssetFinalizeRequest request, Cancel cancel) throws LipException {
        if (cancel != null) cancel.check();
        if (layout.unavailable != null && !layout.unavailable.isEmpty()) {
            return Collections.emptyList();
        }
        List<PackRecord> installedPacks = new ArrayList<>();
        List<String> extraWorlds = new ArrayList<>();
        for (PackageAssetState pkg : request.installed()) {
            installedPacks.addAll(readInstalledPacks(pkg));
            extraWorlds.addAll(readWorldsFromAssetData(pkg.assetData()));
        }
        List<PackRecord> uninstalledPacks = new ArrayList<>();
        for (PackageAssetState pkg : request.uninstalled()) {
            uninstalledPacks.addAll(readUninstalledPacks(pkg));
        }
        if (installedPacks.isEmpty() && uninstalledPacks.isEmpty()) {
            return Collections.emptyList();
        }

        Set<String> targetWorlds = new LinkedHashSet<>();
        Set<String> seenLower = new HashSet<>();
        if (layout.worlds != null && !layout.worlds.isEmpty()) {
            String worldsRel = trimTrailingSlash(layout.worlds);
            File worldsDir = new File(request.workspace(), worldsRel);
            File[] children = worldsDir.listFiles();
            if (children != null) {
                Arrays.sort(children, Comparator.comparing(File::getName));
                for (File child : children) {
                    if (Files.isDirectory(child.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                        addWorldTarget(worldsRel + "/" + child.getName(), targetWorlds, seenLower);
                    }
                }
            }
        }
        for (String w : extraWorlds) {
            addWorldTarget(w, targetWorlds, seenLower);
        }

        List<FileWrite> writes = new ArrayList<>();
        for (String world : targetWorlds) {
            for (boolean behavior : new boolean[]{true, false}) {
                if (cancel != null) cancel.check();
                FileWrite fw = buildPackListWrite(request.workspace(), world, behavior, request.installed(), uninstalledPacks);
                if (fw != null) writes.add(fw);
            }
        }
        return writes;
    }

    @Override
    public List<AdoptedContent> scanUnowned(UnownedScanRequest request, Cancel cancel) throws LipException {
        if (cancel != null) cancel.check();
        // Android adopts content through its dedicated import flows; keep scanUnowned safe and non-destructive.
        return Collections.emptyList();
    }

    public static List<String> readWorldsFromAssetData(Map<String, String> assetData) {
        if (assetData == null || assetData.isEmpty()) return Collections.emptyList();
        String raw = assetData.get("mcworld");
        return readStringArrayState(raw, "worlds");
    }

    private FileWrite buildPackListWrite(File workspace, String world, boolean behavior,
                                         List<PackageAssetState> installed, List<PackRecord> uninstalled)
            throws LipException {
        Set<String> added = new HashSet<>();
        boolean anyAdded = false;
        for (PackageAssetState pkg : installed) {
            for (PackRecord p : readInstalledPacks(pkg)) {
                if (behavior ? p.behavior : p.resource) {
                    added.add(p.id.toLowerCase(Locale.ROOT));
                    anyAdded = true;
                }
            }
        }
        Set<String> removed = new HashSet<>();
        for (PackRecord p : uninstalled) {
            String k = p.id.toLowerCase(Locale.ROOT);
            if ((behavior ? p.behavior : p.resource) && !added.contains(k)) {
                removed.add(k);
            }
        }
        if (!anyAdded && removed.isEmpty()) return null;

        String fileName = behavior ? Bedrock.WORLD_BEHAVIOR_PACKS : Bedrock.WORLD_RESOURCE_PACKS;
        String rel = world + "/" + fileName;
        File full = new File(workspace, rel);
        if (Files.isDirectory(full.toPath(), LinkOption.NOFOLLOW_LINKS)) {
            throw new LipException(ErrorCodes.ERR_PKG_FILE_CONFLICT, rel + " is a directory in the workspace");
        }
        JsonArray list = new JsonArray();
        boolean exists = Files.exists(full.toPath(), LinkOption.NOFOLLOW_LINKS);
        if (exists) {
            try {
                list = Bedrock.lenientArray(Files.readAllBytes(full.toPath()));
            } catch (IOException e) {
                throw new LipException(ErrorCodes.ERR_PKG_OPERATION_FAILED, "Cannot read " + rel + ": " + e.getMessage(), e);
            }
            if (list == null) {
                throw new LipException(ErrorCodes.ERR_PKG_INVALID_STATE,
                        "Cannot activate packs: " + rel + " is not a JSON array");
            }
        }
        JsonArray old = list.deepCopy();

        for (int i = list.size() - 1; i >= 0; i--) {
            String id = packIdOf(list.get(i));
            if (id != null && removed.contains(id.toLowerCase(Locale.ROOT))) {
                list.remove(i);
            }
        }

        for (PackageAssetState pkg : installed) {
            List<PackRecord> packs = new ArrayList<>(readInstalledPacks(pkg));
            packs.sort(Comparator.comparing(a -> a.id));
            for (PackRecord pack : packs) {
                if (behavior ? !pack.behavior : !pack.resource) continue;
                JsonObject member = null;
                for (JsonElement m : list) {
                    String id = packIdOf(m);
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
                if (pack.version != null) {
                    member.add("version", pack.version.deepCopy());
                }
            }
        }

        if (list.equals(old) && (exists || list.size() == 0)) return null;
        byte[] data = (PRETTY_GSON.toJson(list) + "\n").getBytes(StandardCharsets.UTF_8);
        return new FileWrite(rel, data);
    }

    private static String packIdOf(JsonElement m) {
        if (m == null || !m.isJsonObject()) return null;
        JsonElement id = m.getAsJsonObject().get("pack_id");
        return id != null && id.isJsonPrimitive() && id.getAsJsonPrimitive().isString() ? id.getAsString() : null;
    }

    private static void addWorldTarget(String w, Set<String> targetWorlds, Set<String> seenLower) {
        if (w == null) return;
        String norm = trimTrailingSlash(w.trim().replace('\\', '/'));
        if (norm.isEmpty()) return;
        if (seenLower.add(norm.toLowerCase(Locale.ROOT))) {
            targetWorlds.add(norm);
        }
    }

    private void addPackWrites(ArchiveReader archive, ArchiveReader sourceOverride, Bedrock.Pack pack,
                               List<PlannedWrite> writes, List<PackRecord> packs) {
        String prefix = pack.dir.isEmpty() ? "" : pack.dir + "/";
        List<String> targets = new ArrayList<>();
        if (pack.behavior && layout.behaviorPacks != null && !layout.behaviorPacks.isEmpty()) {
            targets.add(trimTrailingSlash(layout.behaviorPacks) + "/" + pack.id + "/");
        }
        if (pack.resource && layout.resourcePacks != null && !layout.resourcePacks.isEmpty()) {
            targets.add(trimTrailingSlash(layout.resourcePacks) + "/" + pack.id + "/");
        }
        if (pack.skin && layout.skinPacks != null && !layout.skinPacks.isEmpty()) {
            targets.add(trimTrailingSlash(layout.skinPacks) + "/" + pack.id + "/");
        }
        ArchiveReader src = sourceOverride != null ? sourceOverride : archive;
        for (String t : targets) {
            for (String f : archive.files()) {
                if (!f.startsWith(prefix)) continue;
                writes.add(new PlannedWrite(t + f.substring(prefix.length()), src, f, null, true, false));
            }
        }
        if (pack.behavior || pack.resource) {
            packs.removeIf(p -> p.id.equalsIgnoreCase(pack.id));
            packs.add(new PackRecord(pack.id, pack.version, pack.behavior, pack.resource));
        }
    }

    private static Bedrock.Pack readPack(ArchiveReader archive, String dir, Cancel cancel) throws LipException {
        String key = dir.isEmpty() ? Bedrock.MANIFEST : dir + "/" + Bedrock.MANIFEST;
        if (!archive.files().contains(key)) return null;
        byte[] data = archive.open(key, cancel);
        return data == null ? null : Bedrock.pack(data, dir);
    }

    private static String readModNameStrict(byte[] manifestBytes, String identity, String version) throws LipException {
        try {
            JsonElement el = TextFormats.parseJson(manifestBytes);
            if (el == null || !el.isJsonObject()) {
                throw new LipException(ErrorCodes.ERR_PKG_INVALID_PACKAGE,
                        "Cannot install " + identity + " " + version + ": manifest.json must be a JSON object.");
            }
            JsonElement nameEl = el.getAsJsonObject().get("name");
            String name = nameEl != null && nameEl.isJsonPrimitive() && nameEl.getAsJsonPrimitive().isString()
                    ? nameEl.getAsString() : null;
            if (name == null || !MOD_NAME.matcher(name).matches()) {
                throw new LipException(ErrorCodes.ERR_PKG_INVALID_PACKAGE,
                        "Cannot install " + identity + " " + version + ": manifest.json must contain a valid \"name\".");
            }
            return name;
        } catch (IllegalArgumentException e) {
            throw new LipException(ErrorCodes.ERR_PKG_INVALID_PACKAGE,
                    "Cannot install " + identity + " " + version + ": invalid manifest.json: " + e.getMessage(), e);
        }
    }

    private static List<PackRecord> readInstalledPacks(PackageAssetState pkg) {
        if (pkg.assetData() == null || pkg.assetData().isEmpty()) return Collections.emptyList();
        List<PackRecord> out = new ArrayList<>();
        for (String key : new String[]{"mcpack", "mcaddon"}) {
            String raw = pkg.assetData().get(key);
            if (raw != null && !raw.isEmpty()) out.addAll(readPacksState(raw));
        }
        return out;
    }

    private List<PackRecord> readUninstalledPacks(PackageAssetState pkg) {
        List<PackRecord> fromState = readInstalledPacks(pkg);
        if (!fromState.isEmpty()) return fromState;
        if (!pkg.assetTypes().contains("mcpack") && !pkg.assetTypes().contains("mcaddon")) {
            return Collections.emptyList();
        }
        String behDir = layout.behaviorPacks == null ? "" : trimTrailingSlash(layout.behaviorPacks.replace('\\', '/'));
        String resDir = layout.resourcePacks == null ? "" : trimTrailingSlash(layout.resourcePacks.replace('\\', '/'));
        Map<String, PackRecord> byId = new LinkedHashMap<>();
        for (String file : pkg.files()) {
            String f = file.trim().replace('\\', '/');
            int slash = f.lastIndexOf('/');
            String base = slash < 0 ? f : f.substring(slash + 1);
            if (!base.equalsIgnoreCase(Bedrock.MANIFEST)) continue;
            String dir = slash < 0 ? "" : f.substring(0, slash);
            int pSlash = dir.lastIndexOf('/');
            if (pSlash < 0) continue;
            String parent = dir.substring(0, pSlash);
            String id = dir.substring(pSlash + 1);
            boolean behavior = !behDir.isEmpty() && parent.equalsIgnoreCase(behDir);
            boolean resource = !resDir.isEmpty() && parent.equalsIgnoreCase(resDir);
            if (!behavior && !resource) continue;
            String key = id.toLowerCase(Locale.ROOT);
            PackRecord prev = byId.get(key);
            if (prev != null) {
                byId.put(key, new PackRecord(prev.id, prev.version, prev.behavior || behavior, prev.resource || resource));
            } else {
                byId.put(key, new PackRecord(id, null, behavior, resource));
            }
        }
        return new ArrayList<>(byId.values());
    }

    private static List<PackRecord> readPacksState(String state) {
        List<PackRecord> out = new ArrayList<>();
        if (state == null || state.isEmpty()) return out;
        try {
            JsonElement el = JsonParser.parseString(state);
            if (!el.isJsonObject()) return out;
            JsonElement arr = el.getAsJsonObject().get("packs");
            if (arr == null || !arr.isJsonArray()) return out;
            for (JsonElement item : arr.getAsJsonArray()) {
                if (!item.isJsonObject()) continue;
                JsonObject o = item.getAsJsonObject();
                String id = o.has("id") && o.get("id").isJsonPrimitive() ? o.get("id").getAsString() : null;
                if (id == null || id.isEmpty()) continue;
                JsonElement ver = o.get("version");
                boolean b = o.has("behavior") && o.get("behavior").isJsonPrimitive() && o.get("behavior").getAsBoolean();
                boolean r = o.has("resource") && o.get("resource").isJsonPrimitive() && o.get("resource").getAsBoolean();
                out.add(new PackRecord(id, ver, b, r));
            }
        } catch (RuntimeException ignored) {
        }
        return out;
    }

    private static String writePacksState(List<PackRecord> packs) {
        JsonObject doc = new JsonObject();
        JsonArray arr = new JsonArray();
        for (PackRecord p : packs) {
            JsonObject o = new JsonObject();
            o.addProperty("id", p.id);
            if (p.version != null) o.add("version", p.version.deepCopy());
            o.addProperty("behavior", p.behavior);
            o.addProperty("resource", p.resource);
            arr.add(o);
        }
        doc.add("packs", arr);
        return COMPACT_GSON.toJson(doc);
    }

    private static List<String> readStringArrayState(String state, String field) {
        List<String> out = new ArrayList<>();
        if (state == null || state.isEmpty()) return out;
        try {
            JsonElement el = JsonParser.parseString(state);
            if (!el.isJsonObject()) return out;
            JsonElement arr = el.getAsJsonObject().get(field);
            if (arr == null || !arr.isJsonArray()) return out;
            for (JsonElement item : arr.getAsJsonArray()) {
                if (item.isJsonPrimitive() && item.getAsJsonPrimitive().isString()) {
                    String s = item.getAsString();
                    if (!s.isEmpty()) out.add(s);
                }
            }
        } catch (RuntimeException ignored) {
        }
        return out;
    }

    private static String writeStringArrayState(String field, List<String> values) {
        JsonObject doc = new JsonObject();
        JsonArray arr = new JsonArray();
        for (String v : values) arr.add(v);
        doc.add(field, arr);
        return COMPACT_GSON.toJson(doc);
    }

    private static String trimTrailingSlash(String s) {
        int end = s.length();
        while (end > 0 && s.charAt(end - 1) == '/') end--;
        return s.substring(0, end);
    }

    private static final class PackRecord {
        final String id;
        final JsonElement version;
        final boolean behavior;
        final boolean resource;

        PackRecord(String id, JsonElement version, boolean behavior, boolean resource) {
            this.id = id;
            this.version = version;
            this.behavior = behavior;
            this.resource = resource;
        }
    }

    private static final class ZipBytesArchiveReader implements ArchiveReader {
        private final Map<String, byte[]> entries;
        private final List<String> files;

        private ZipBytesArchiveReader(Map<String, byte[]> entries, List<String> files) {
            this.entries = entries;
            this.files = files;
        }

        static ZipBytesArchiveReader parse(byte[] zipBytes, String label) throws LipException {
            Map<String, byte[]> map = new HashMap<>();
            try (ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(zipBytes))) {
                ZipEntry entry;
                byte[] buf = new byte[8192];
                while ((entry = zis.getNextEntry()) != null) {
                    if (entry.isDirectory()) continue;
                    String key = entry.getName();
                    if (key == null || key.isEmpty() || key.startsWith("/") || key.contains("\\")
                            || Arrays.asList(key.split("/")).contains("..")) {
                        throw new LipException(ErrorCodes.ERR_PKG_INVALID_PACKAGE,
                                "Archive '" + label + "' contains invalid entry path '" + key + "'.");
                    }
                    ByteArrayOutputStream bos = new ByteArrayOutputStream();
                    int n;
                    while ((n = zis.read(buf)) >= 0) bos.write(buf, 0, n);
                    map.put(key, bos.toByteArray());
                }
            } catch (IOException e) {
                throw new LipException(ErrorCodes.ERR_PKG_INVALID_PACKAGE,
                        "Archive '" + label + "' is not a valid ZIP archive: " + e.getMessage(), e);
            }
            List<String> names = new ArrayList<>(map.keySet());
            Collections.sort(names);
            return new ZipBytesArchiveReader(map, Collections.unmodifiableList(names));
        }

        @Override
        public List<String> files() {
            return files;
        }

        @Override
        public byte[] open(String file, Cancel cancel) throws LipException {
            if (cancel != null) cancel.check();
            byte[] data = entries.get(file);
            if (data == null) {
                throw new LipException(ErrorCodes.ERR_PKG_OPERATION_FAILED, "Entry not found: " + file);
            }
            return data;
        }

        @Override
        public void close() {
        }
    }
}
