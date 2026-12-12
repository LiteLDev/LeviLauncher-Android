package org.levimc.launcher.core.mods;

import android.os.FileObserver;
import android.util.AtomicFile;
import android.util.Log;

import androidx.lifecycle.MutableLiveData;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import org.levimc.launcher.core.packages.InstalledPackages;
import org.levimc.launcher.core.packages.PackageService;
import org.levimc.launcher.core.versions.GameVersion;
import org.levimc.launcher.core.mods.config.ModConfigManager;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileReader;
import java.io.FileWriter;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

public class ModManager {
    private static final String TAG = "ModManager";
    private static final String MANIFEST_FILE_NAME = "manifest.json";
    /** A disabled mod's manifest: the desktop launcher's convention (internal/mods/mods.go), which loaders skip. */
    public static final String DISABLED_MANIFEST_FILE_NAME = MANIFEST_FILE_NAME + ".close";
    /**
     * The file that earlier versions kept the enabled state and a manual load order of mods in. Read once
     * ({@link #migrateLegacyConfig}): its disabled mods get {@link #DISABLED_MANIFEST_FILE_NAME}, and it is renamed
     * to {@code mods_config.json.migrated}, where its load order is still available.
     */
    private static final String LEGACY_CONFIG_FILE_NAME = "mods_config.json";
    private static final String LOAD_ORDER_FILE_NAME = "mods_load_order.json";
    private static final String PRELOAD_NATIVE_TYPE = "preload-native";
    /**
     * @deprecated The game versions a mod's manifest.json names: replaced by the package's dependency on the client
     * game ({@code github.com/LiteLDev/minecraft}) in its lip.toml. Still read, for mods placed by hand before.
     */
    @Deprecated
    private static final String MINECRAFT_VERSIONS_FIELD = "minecraft_versions";
    private static final String DEFAULT_MOD_AUTHOR = "Unknown";
    private static final String DEFAULT_MOD_ICON = "";
    private static final String DEFAULT_MOD_VERSION = "1.0.0";
    private static final int COPY_BUFFER_SIZE = 8192;

    private static volatile ModManager instance;
    private static volatile boolean preloaderLoadAttempted;
    private static volatile boolean preloaderLoaded;
    private File modsDir;
    private FileObserver modDirObserver;
    private GameVersion currentVersion;
    private final MutableLiveData<Void> modsChangedLiveData = new MutableLiveData<>();
    private final Gson gson = new Gson();
    private final Gson manifestGson = new GsonBuilder()
            .setPrettyPrinting()
            .disableHtmlEscaping()
            .create();
    private List<ModDescriptor> descriptorCache = new ArrayList<>();
    private boolean descriptorCacheDirty = true;

    private static final class ModDescriptor {
        final String id;
        final String fileName;
        final String entryPath;
        final String displayName;
        final List<String> minecraftVersions;
        final String author;
        final String version;
        final String iconPath;
        final String manifestPath;
        final String description;
        final File modRoot;
        final File configDir;
        final int configFileCount;
        /** Whether its manifest is manifest.json, not {@link #DISABLED_MANIFEST_FILE_NAME}. */
        final boolean enabled;

        ModDescriptor(String id, String fileName, String entryPath, String displayName, List<String> minecraftVersions,
                      String author, String version, String iconPath, String manifestPath, String description,
                      File modRoot, File configDir, int configFileCount, boolean enabled) {
            this.enabled = enabled;
            this.id = id;
            this.fileName = fileName;
            this.entryPath = entryPath;
            this.displayName = displayName;
            this.minecraftVersions = minecraftVersions;
            this.author = author;
            this.version = version;
            this.iconPath = iconPath;
            this.manifestPath = manifestPath;
            this.description = description;
            this.modRoot = modRoot;
            this.configDir = configDir;
            this.configFileCount = configFileCount;
        }
    }

    private ModManager() {}

    private static native boolean nativeLoadMod(String libPath, String modRootPath, Mod modObj);
    private static native void nativeEnableLoadedMods();
    private static native void nativeDisableAndUnloadLoadedMods();

    public static ModManager getInstance() {
        ModManager result = instance;
        if (result == null) {
            synchronized (ModManager.class) {
                result = instance;
                if (result == null) {
                    instance = result = new ModManager();
                }
            }
        }
        return result;
    }

    public static boolean ensurePreloaderLoaded() {
        if (preloaderLoaded) return true;
        if (preloaderLoadAttempted) return false;

        synchronized (ModManager.class) {
            if (preloaderLoaded) return true;
            if (preloaderLoadAttempted) return false;

            preloaderLoadAttempted = true;
            try {
                System.loadLibrary("preloader");
                preloaderLoaded = true;
            } catch (UnsatisfiedLinkError e) {
                Log.e(TAG, "Failed to load preloader in launcher process", e);
            }
            return preloaderLoaded;
        }
    }

    public static boolean initializeLoadedMod(String libPath, Mod mod) {
        return initializeLoadedMod(libPath, null, mod);
    }

    public static boolean initializeLoadedMod(String libPath, String modRootPath, Mod mod) {
        if (!ensurePreloaderLoaded()) {
            return false;
        }

        try {
            return nativeLoadMod(libPath, modRootPath, mod);
        } catch (UnsatisfiedLinkError e) {
            Log.e(TAG, "Failed to invoke nativeLoadMod for " + libPath, e);
            return false;
        }
    }

    public static void enableLoadedMods() {
        if (!ensurePreloaderLoaded()) {
            return;
        }

        try {
            nativeEnableLoadedMods();
        } catch (UnsatisfiedLinkError e) {
            Log.e(TAG, "Failed to invoke nativeEnableLoadedMods", e);
        }
    }

    public static void disableAndUnloadLoadedMods() {
        if (!ensurePreloaderLoaded()) {
            return;
        }

        try {
            nativeDisableAndUnloadLoadedMods();
        } catch (UnsatisfiedLinkError e) {
            Log.e(TAG, "Failed to invoke nativeDisableAndUnloadLoadedMods", e);
        }
    }

    public synchronized void setCurrentVersion(GameVersion version) {
        if (Objects.equals(currentVersion, version)) return;
        stopFileObserver();
        currentVersion = version;
        invalidateDescriptorCache();

        if (version != null && version.modsDir != null) {
            modsDir = version.modsDir;
            modsDir.mkdirs();
            initFileObserver();
        } else {
            modsDir = null;
            invalidateDescriptorCache();
        }
        notifyModsChanged();
    }

    public GameVersion getCurrentVersion() {
        return currentVersion;
    }

    /**
     * The manager of version's mods: the app's manager when it is bound to
     * that instance (same mods directory), else a detached manager of that
     * instance (no file observer; its change notifications reach nobody
     * else). Screens that work on another instance than the launcher's
     * selected one (the Installed tab of the Marketplace) read and toggle its mods
     * through it without rebinding the app's manager. There is one detached manager
     * per mods directory, so concurrent callers (switch toggles, list
     * reloads, load-order fixes on worker threads) are serialized by its
     * lock; each call reads the mods folder again to see later changes.
     * Blocking (reads the folder): call it off the main thread.
     */
    public static ModManager forVersion(GameVersion version) {
        ModManager app = getInstance();
        synchronized (app) {
            GameVersion cur = app.currentVersion;
            if (cur == version || cur != null && version != null && cur.modsDir != null && version.modsDir != null
                    && cur.modsDir.getAbsoluteFile().equals(version.modsDir.getAbsoluteFile())) {
                return app;
            }
        }
        ModManager detached;
        if (version == null || version.modsDir == null) {
            detached = new ModManager();
        } else {
            String key = version.modsDir.getAbsolutePath();
            synchronized (DETACHED) {
                detached = DETACHED.get(key);
                if (detached == null) {
                    detached = new ModManager();
                    DETACHED.put(key, detached);
                }
            }
        }
        detached.bindDetached(version);
        return detached;
    }

    /** The {@link #forVersion} managers of instances the app's manager is not bound to, by mods directory; the last few. */
    private static final Map<String, ModManager> DETACHED = new java.util.LinkedHashMap<String, ModManager>(8, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, ModManager> eldest) {
            return size() > 4;
        }
    };

    /** Whether this is the app's manager (bound by setCurrentVersion), not a {@link #forVersion} copy. */
    public boolean isAppManager() {
        return this == instance;
    }

    private synchronized void bindDetached(GameVersion version) {
        currentVersion = version;
        invalidateDescriptorCache();
        if (version != null && version.modsDir != null && version.modsDir.isDirectory()) {
            modsDir = version.modsDir;
            reconcileModsState();
        } else {
            modsDir = null;
        }
    }

    public synchronized List<Mod> getMods() {
        reconcileModsState();
        return readMods();
    }

    private List<Mod> readMods() {
        if (modsDir == null) return new ArrayList<>();
        List<ModDescriptor> descriptors = discoverMods();
        Map<String, ModDescriptor> descriptorMap = new LinkedHashMap<>();
        for (ModDescriptor descriptor : descriptors) {
            descriptorMap.put(descriptor.id, descriptor);
        }

        List<String> order = loadOrder(new ArrayList<>(descriptorMap.keySet()));
        List<Mod> mods = new ArrayList<>();
        for (int i = 0; i < order.size(); i++) {
            String modId = order.get(i);
            ModDescriptor descriptor = descriptorMap.get(modId);
            if (descriptor == null) {
                continue;
            }
            mods.add(new Mod(
                    descriptor.id,
                    descriptor.fileName,
                    descriptor.entryPath,
                    descriptor.displayName,
                    descriptor.minecraftVersions,
                    descriptor.author,
                    descriptor.version,
                    descriptor.iconPath,
                    descriptor.manifestPath,
                    descriptor.description,
                    descriptor.modRoot.getAbsolutePath(),
                    descriptor.configDir.getAbsolutePath(),
                    descriptor.configFileCount > 0,
                    descriptor.configFileCount,
                    descriptor.enabled,
                    i
            ));
        }

        return mods;
    }

    private List<String> loadOrder(List<String> byName) {
        File workspace = modsDir == null ? null : modsDir.getParentFile();
        if (workspace == null || byName.size() < 2) return byName;
        AtomicFile file = new AtomicFile(new File(modsDir, LOAD_ORDER_FILE_NAME));
        List<String> saved = new ArrayList<>();
        if (file.getBaseFile().isFile()) {
            try (java.io.InputStreamReader reader = new java.io.InputStreamReader(file.openRead(), StandardCharsets.UTF_8)) {
                JsonElement result = gson.fromJson(reader, JsonElement.class);
                if (result != null && result.isJsonArray()) {
                    for (JsonElement item : result.getAsJsonArray()) {
                        if (item.isJsonPrimitive() && item.getAsJsonPrimitive().isString()) saved.add(item.getAsString());
                    }
                }
            } catch (IOException | RuntimeException e) {
                Log.w(TAG, "Cannot read the mod load order", e);
            }
        } else {
            saved = legacyLoadOrder(new File(modsDir, LEGACY_CONFIG_FILE_NAME + ".migrated"));
            if (saved.isEmpty()) saved = legacyLoadOrder(new File(modsDir, LEGACY_CONFIG_FILE_NAME));
        }
        Set<String> present = new LinkedHashSet<>(byName);
        Set<String> preferred = new LinkedHashSet<>();
        for (String id : saved) if (present.contains(id)) preferred.add(id);
        preferred.addAll(present);
        List<String> order = new ArrayList<>(preferred);
        try {
            return InstalledPackages.order(order, InstalledPackages.read(workspace));
        } catch (PackageService.Failure | RuntimeException e) {
            return order;
        }
    }

    static List<String> legacyLoadOrder(File legacy) {
        Map<String, Integer> order = new LinkedHashMap<>();
        if (!legacy.isFile()) return new ArrayList<>();
        try (FileReader reader = new FileReader(legacy)) {
            JsonElement root = new Gson().fromJson(reader, JsonElement.class);
            if (root != null && root.isJsonArray()) {
                for (JsonElement item : root.getAsJsonArray()) {
                    if (!item.isJsonObject()) continue;
                    JsonElement name = item.getAsJsonObject().get("name"), index = item.getAsJsonObject().get("order");
                    if (name == null || !name.isJsonPrimitive() || !name.getAsJsonPrimitive().isString()
                            || index == null || !index.isJsonPrimitive() || !index.getAsJsonPrimitive().isNumber()) continue;
                    order.put(name.getAsString(), index.getAsInt());
                }
            }
        } catch (IOException | RuntimeException e) {
            Log.w(TAG, "Cannot read the previous mod load order", e);
        }
        List<String> result = new ArrayList<>(order.keySet());
        result.sort(Comparator.comparingInt(order::get));
        return result;
    }

    public synchronized boolean reorderMods(GameVersion expected, List<Mod> moved) {
        if (expected == null || currentVersion != expected || modsDir == null) return false;
        AtomicFile file = new AtomicFile(new File(modsDir, LOAD_ORDER_FILE_NAME));
        FileOutputStream out = null;
        try (PackageService.Held held = PackageService.get().tryLock(modsDir.getParentFile())) {
            if (held == null || org.levimc.launcher.core.packages.engine.PackageEngine.hasJournal(modsDir.getParentFile())) {
                return false;
            }
            List<Mod> all = readMods();
            Set<String> visible = new HashSet<>();
            for (Mod mod : moved) visible.add(mod.getId());
            Set<String> present = new HashSet<>();
            for (Mod mod : all) present.add(mod.getId());
            if (visible.size() != moved.size() || !present.containsAll(visible)) return false;

            List<String> order = new ArrayList<>();
            java.util.Iterator<Mod> next = moved.iterator();
            for (Mod mod : all) order.add(visible.contains(mod.getId()) ? next.next().getId() : mod.getId());

            out = file.startWrite();
            out.write(gson.toJson(order).getBytes(StandardCharsets.UTF_8));
            file.finishWrite(out);
            notifyModsChanged();
            return true;
        } catch (IOException e) {
            if (out != null) file.failWrite(out);
            Log.w(TAG, "Cannot save the mod load order", e);
            return false;
        }
    }

    /**
     * Enables or disables the mod folder modId by renaming its manifest.json to {@link #DISABLED_MANIFEST_FILE_NAME}
     * and back, as the desktop launcher does; false when the folder has no such manifest or it cannot be renamed.
     */
    public boolean setModEnabled(String modId, boolean enabled) {
        if (modId == null || modId.isEmpty() || modId.contains("/") || modId.contains("\\")
                || modId.equals(".") || modId.equals("..")) return false;
        File target;
        synchronized (this) {
            target = modsDir;
        }
        if (target == null || target.getParentFile() == null) return false;
        boolean ok = false;
        try (PackageService.Held held = PackageService.get().waitWorkspace(target.getParentFile(),
                new org.levimc.launcher.core.packages.engine.Cancel().withTimeout(30_000L))) {
            synchronized (this) {
                if (!target.equals(modsDir)) return false;
                File dir = new File(target, modId);
                File open = new File(dir, MANIFEST_FILE_NAME), closed = new File(dir, DISABLED_MANIFEST_FILE_NAME);
                if (enabled) {
                    ok = open.isFile() && !closed.exists() || closed.isFile() && !open.exists() && closed.renameTo(open);
                } else {
                    ok = closed.isFile() && !open.exists() || open.isFile() && !closed.exists() && open.renameTo(closed);
                }
                invalidateDescriptorCache();
            }
        } catch (IOException | org.levimc.launcher.core.packages.engine.PackageException e) {
            Log.w(TAG, "Cannot change the state of " + modId, e);
        }
        if (!ok) Log.w(TAG, "Cannot " + (enabled ? "enable" : "disable") + " the mod " + modId);
        notifyModsChanged();
        return ok;
    }

    /**
     * Moves the enabled state of the mods of the folder from mods_config.json, which earlier versions kept, to their
     * manifests: a mod it disables gets {@link #DISABLED_MANIFEST_FILE_NAME}. Then the file is renamed, so this
     * happens once.
     */
    private void migrateLegacyConfig() {
        if (modsDir == null) return;
        File legacy = new File(modsDir, LEGACY_CONFIG_FILE_NAME);
        if (!legacy.isFile()) return;
        for (String modId : disabledInLegacyConfig(legacy)) {
            File dir = new File(modsDir, modId);
            if (!dir.isDirectory() || !dir.getParentFile().equals(modsDir)) continue;
            File open = new File(dir, MANIFEST_FILE_NAME), closed = new File(dir, DISABLED_MANIFEST_FILE_NAME);
            if (open.isFile() && !closed.exists() && !open.renameTo(closed)) {
                Log.w(TAG, "Cannot disable the mod " + modId + " that " + LEGACY_CONFIG_FILE_NAME + " disables");
            }
        }
        File done = new File(modsDir, LEGACY_CONFIG_FILE_NAME + ".migrated");
        if (done.exists()) done.delete();
        if (!legacy.renameTo(done) && !legacy.delete()) {
            Log.w(TAG, "Cannot retire " + legacy.getAbsolutePath());
        }
        invalidateDescriptorCache();
    }

    /** The mod folders that a mods_config.json (a list of {name, enabled, order}) disables; none when unreadable. */
    static List<String> disabledInLegacyConfig(File legacy) {
        List<String> out = new ArrayList<>();
        try (FileReader reader = new FileReader(legacy)) {
            JsonElement root = new Gson().fromJson(reader, JsonElement.class);
            if (root == null || !root.isJsonArray()) return out;
            for (JsonElement e : root.getAsJsonArray()) {
                if (!e.isJsonObject()) continue;
                JsonObject o = e.getAsJsonObject();
                JsonElement name = o.get("name"), enabled = o.get("enabled");
                if (name != null && name.isJsonPrimitive() && enabled != null && enabled.isJsonPrimitive()
                        && enabled.getAsJsonPrimitive().isBoolean() && !enabled.getAsBoolean()) {
                    String id = name.getAsString();
                    if (!id.isEmpty() && !id.contains("/") && !id.contains("\\") && !id.equals(".") && !id.equals("..")) out.add(id);
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "Cannot read " + legacy.getAbsolutePath() + ": " + e.getMessage());
        }
        return out;
    }

    private void initFileObserver() {
        if (modsDir == null) return;
        modDirObserver = new FileObserver(modsDir.getAbsolutePath(),
                FileObserver.CREATE | FileObserver.DELETE | FileObserver.MOVED_FROM | FileObserver.MOVED_TO) {
            @Override
            public void onEvent(int event, String path) {
                synchronized (ModManager.this) {
                    invalidateDescriptorCache();
                }
                notifyModsChanged();
            }
        };
        modDirObserver.startWatching();
    }

    private void stopFileObserver() {
        if (modDirObserver != null) {
            modDirObserver.stopWatching();
            modDirObserver = null;
        }
    }

    /**
     * Deletes the mod folder modId. A folder a package owns is refused (returns false): it is removed by
     * uninstalling its package ({@code InstalledPackages.removeFolder}). Also refused when the package
     * state cannot be read, since ownership cannot be told then.
     */
    public synchronized boolean deleteMod(String modId) {
        if (modsDir == null) return false;

        boolean deleted;
        File workspace = modsDir.getParentFile();
        try (PackageService.Held held = PackageService.get().tryLock(workspace)) {
            if (held == null || org.levimc.launcher.core.packages.engine.PackageEngine.hasJournal(workspace)) return false;
            if (InstalledPackages.read(workspace).ownerOf(modId) != null) return false;
            deleted = deleteModFolder(modsDir, modId);
        } catch (PackageService.Failure e) {
            return false;
        }

        if (deleted) {
            invalidateDescriptorCache();
            notifyModsChanged();
        }
        return deleted;
    }

    private void notifyModsChanged() {
        modsChangedLiveData.postValue(null);
    }

    public MutableLiveData<Void> getModsChangedLiveData() {
        return modsChangedLiveData;
    }

    public synchronized void refreshMods() {
        invalidateDescriptorCache();
        notifyModsChanged();
    }

    public synchronized List<Mod> reloadMods() {
        invalidateDescriptorCache();
        return getMods();
    }

    private void invalidateDescriptorCache() {
        descriptorCacheDirty = true;
        descriptorCache = new ArrayList<>();
    }

    private void reconcileModsState() {
        if (modsDir == null || modsDir.getParentFile() == null) return;
        PackageService service = PackageService.get();
        try (PackageService.Held held = service.tryLock(modsDir.getParentFile())) {
            if (held == null || org.levimc.launcher.core.packages.engine.PackageEngine.hasJournal(modsDir.getParentFile())) return;
            reconcileLockedModsState();
        }
    }

    private void reconcileLockedModsState() {
        migrateLegacyConfig();
        boolean changed = migrateTopLevelSoMods();
        changed |= keepDisabledAfterReinstall();
        if (changed) invalidateDescriptorCache();
    }

    public synchronized List<Mod> reloadModsForLaunch(GameVersion version) {
        setCurrentVersion(version);
        invalidateDescriptorCache();
        if (modsDir != null) reconcileLockedModsState();
        return readMods();
    }

    /**
     * A disabled mod whose package was updated (or reinstalled) has a new manifest.json beside its
     * {@link #DISABLED_MANIFEST_FILE_NAME}: it stays disabled, with the new manifest. Not while a package
     * operation runs, which may be writing it.
     */
    private boolean keepDisabledAfterReinstall() {
        File[] dirs = modsDir == null ? null : modsDir.listFiles(File::isDirectory);
        if (dirs == null) return false;
        boolean changed = false;
        for (File dir : dirs) {
            File open = new File(dir, MANIFEST_FILE_NAME), closed = new File(dir, DISABLED_MANIFEST_FILE_NAME);
            if (!open.isFile() || !closed.isFile()) continue;
            try {
                java.nio.file.Files.move(open.toPath(), closed.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                changed = true;
            } catch (IOException e) {
                Log.w(TAG, "Cannot preserve disabled state of " + dir.getName(), e);
            }
        }
        return changed;
    }

    private List<ModDescriptor> discoverMods() {
        if (!descriptorCacheDirty) return new ArrayList<>(descriptorCache);

        List<ModDescriptor> descriptors = new ArrayList<>();
        if (modsDir != null && modsDir.exists()) {
            File[] entries = modsDir.listFiles();
            if (entries != null) {
                Arrays.sort(entries, Comparator.comparing(File::getName, String.CASE_INSENSITIVE_ORDER));
                for (File entry : entries) {
                    if (!entry.isDirectory()) continue;
                    ModDescriptor descriptor = parseDirectoryMod(entry);
                    if (descriptor != null) descriptors.add(descriptor);
                }
            }
        }

        descriptorCache = descriptors;
        descriptorCacheDirty = false;
        return new ArrayList<>(descriptorCache);
    }

    private boolean migrateTopLevelSoMods() {
        if (modsDir == null || !modsDir.exists()) {
            return false;
        }

        File[] looseLibraries = modsDir.listFiles(file ->
                file.isFile() && file.getName().toLowerCase().endsWith(".so"));
        if (looseLibraries == null || looseLibraries.length == 0) {
            return false;
        }

        InstalledPackages pkgWorkspace;
        try {
            pkgWorkspace = InstalledPackages.read(modsDir.getParentFile());
        } catch (PackageService.Failure e) {
            Log.w(TAG, "Not migrating loose mod libraries: the package state cannot be read: "
                    + PackageService.message(e));
            return false;
        }

        boolean changed = false;
        Arrays.sort(looseLibraries, Comparator.comparing(File::getName, String.CASE_INSENSITIVE_ORDER));
        for (File looseLibrary : looseLibraries) {
            if (pkgWorkspace.ownsFile(modsDir.getName() + "/" + looseLibrary.getName())) {
                continue;
            }
            try {
                changed |= migrateLooseSoMod(looseLibrary);
            } catch (Exception e) {
                Log.e(TAG, "Failed to migrate loose mod library: " + looseLibrary.getAbsolutePath(), e);
            }
        }
        return changed;
    }

    private boolean migrateLooseSoMod(File looseLibrary) throws IOException {
        String fileName = looseLibrary.getName();
        String displayName = deriveDisplayNameFromLibrary(fileName);
        String targetId = buildTargetId(displayName, stripExtension(fileName));
        File targetDirectory = allocateModDirectory(targetId);
        File migratedLibrary = new File(targetDirectory, fileName);

        if (!targetDirectory.exists() && !targetDirectory.mkdirs()) {
            throw new IOException("Failed to create mod directory: " + targetDirectory.getAbsolutePath());
        }

        moveFile(looseLibrary, migratedLibrary);
        writeManifest(targetDirectory, displayName, fileName);
        return true;
    }

    private File allocateModDirectory(String preferredId) {
        File targetDirectory = new File(modsDir, preferredId);
        if (!targetDirectory.exists()) {
            return targetDirectory;
        }

        int index = 1;
        while (true) {
            File candidate = new File(modsDir, preferredId + "_" + index);
            if (!candidate.exists()) {
                return candidate;
            }
            index++;
        }
    }

    private void moveFile(File source, File target) throws IOException {
        if (source.renameTo(target)) {
            return;
        }

        copyFile(source, target);
        if (!source.delete()) {
            throw new IOException("Failed to delete original file after migration: " + source.getAbsolutePath());
        }
    }

    private void writeManifest(File modDirectory, String displayName, String entryFileName) throws IOException {
        JsonObject manifest = new JsonObject();
        manifest.addProperty("type", PRELOAD_NATIVE_TYPE);
        manifest.addProperty("name", displayName);
        manifest.addProperty("entry", entryFileName);
        manifest.addProperty("author", DEFAULT_MOD_AUTHOR);
        manifest.addProperty("icon", DEFAULT_MOD_ICON);
        manifest.addProperty("version", DEFAULT_MOD_VERSION);

        File manifestFile = new File(modDirectory, MANIFEST_FILE_NAME);
        try (FileWriter writer = new FileWriter(manifestFile)) {
            manifestGson.toJson(manifest, writer);
        }
    }

    private void copyFile(File source, File target) throws IOException {
        File parent = target.getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs()) {
            throw new IOException("Failed to create directory: " + parent.getAbsolutePath());
        }

        try (FileInputStream in = new FileInputStream(source);
             FileOutputStream out = new FileOutputStream(target)) {
            byte[] buffer = new byte[COPY_BUFFER_SIZE];
            int read;
            while ((read = in.read(buffer)) > 0) {
                out.write(buffer, 0, read);
            }
        }
    }

    private ModDescriptor parseDirectoryMod(File modDirectory) {
        File manifestFile = new File(modDirectory, MANIFEST_FILE_NAME);
        boolean enabled = manifestFile.isFile();
        if (!enabled) manifestFile = new File(modDirectory, DISABLED_MANIFEST_FILE_NAME);
        if (!manifestFile.isFile()) {
            return null;
        }

        try (FileReader reader = new FileReader(manifestFile)) {
            JsonObject manifest = gson.fromJson(reader, JsonObject.class);
            if (manifest == null || !manifest.has("type") || !manifest.get("type").isJsonPrimitive()) {
                return null;
            }

            String type = manifest.get("type").getAsString();
            if (!PRELOAD_NATIVE_TYPE.equals(type)) {
                return null;
            }

            String entryPath = manifest.has("entry") && manifest.get("entry").isJsonPrimitive()
                    ? sanitizeEntryPath(manifest.get("entry").getAsString())
                    : null;
            if (entryPath == null) {
                Log.w(TAG, "Ignoring mod with invalid entry path: " + modDirectory.getAbsolutePath());
                return null;
            }

            File entryFile = new File(modDirectory, entryPath);
            if (!entryFile.isFile() || !entryFile.getName().endsWith(".so")) {
                Log.w(TAG, "Ignoring mod with missing entry file: " + entryFile.getAbsolutePath());
                return null;
            }

            String displayName = manifest.has("name") && manifest.get("name").isJsonPrimitive()
                    ? manifest.get("name").getAsString()
                    : modDirectory.getName();
            if (displayName == null || displayName.trim().isEmpty()) {
                displayName = modDirectory.getName();
            }

            File configDir = new File(modDirectory, ModConfigManager.CONFIG_DIR_NAME);
            int configFileCount = ModConfigManager.listFiles(modDirectory).size();
            File iconFile = resolveSafeIconFile(modDirectory, parseOptionalString(manifest, "icon", DEFAULT_MOD_ICON));
            String description = parseOptionalString(manifest, "description", null);

            return new ModDescriptor(
                    modDirectory.getName(),
                    entryFile.getName(),
                    entryPath,
                    displayName,
                    parseMinecraftVersions(manifest),
                    parseOptionalString(manifest, "author", DEFAULT_MOD_AUTHOR),
                    parseOptionalString(manifest, "version", DEFAULT_MOD_VERSION),
                    iconFile == null ? null : iconFile.getAbsolutePath(),
                    manifestFile.getAbsolutePath(),
                    description,
                    modDirectory,
                    configDir,
                    configFileCount,
                    enabled
            );
        } catch (Exception e) {
            Log.w(TAG, "Failed to parse mod manifest: " + manifestFile.getAbsolutePath(), e);
            return null;
        }
    }

    /** @deprecated {@link #MINECRAFT_VERSIONS_FIELD}: read for mods placed by hand before lip.toml's game dependency. */
    @Deprecated
    private List<String> parseMinecraftVersions(JsonObject manifest) {
        List<String> versions = new ArrayList<>();
        if (manifest == null || !manifest.has(MINECRAFT_VERSIONS_FIELD)) {
            return versions;
        }

        JsonElement value = manifest.get(MINECRAFT_VERSIONS_FIELD);
        if (value == null || value.isJsonNull()) {
            return versions;
        }

        if (value.isJsonArray()) {
            JsonArray array = value.getAsJsonArray();
            for (JsonElement element : array) {
                addMinecraftVersionPattern(versions, element);
            }
            return versions;
        }

        addMinecraftVersionPattern(versions, value);
        return versions;
    }

    private String parseOptionalString(JsonObject manifest, String fieldName, String fallback) {
        if (manifest == null || !manifest.has(fieldName)) {
            return fallback;
        }

        JsonElement value = manifest.get(fieldName);
        if (value == null || value.isJsonNull() || !value.isJsonPrimitive()) {
            return fallback;
        }

        try {
            String text = value.getAsString();
            if (text == null || text.trim().isEmpty()) {
                return fallback;
            }
            return text.trim();
        } catch (UnsupportedOperationException | IllegalStateException ignored) {
            return fallback;
        }
    }

    private void addMinecraftVersionPattern(List<String> versions, JsonElement element) {
        if (element == null || !element.isJsonPrimitive()) {
            return;
        }

        try {
            String pattern = element.getAsString();
            if (pattern != null && !pattern.trim().isEmpty()) {
                versions.add(pattern.trim());
            }
        } catch (UnsupportedOperationException | IllegalStateException ignored) {
        }
    }

    public static boolean deleteModFolder(File modsDir, String modId) {
        if (modsDir == null || modId == null || modId.isEmpty() || modId.contains("/") || modId.contains("\\")
                || modId.equals(".") || modId.equals("..") || java.nio.file.Files.isSymbolicLink(modsDir.toPath())) return false;
        File folder = new File(modsDir, modId);
        return deleteRecursively(folder);
    }

    private static boolean deleteRecursively(File file) {
        if (java.nio.file.Files.isSymbolicLink(file.toPath())) return file.delete();
        if (!file.exists()) {
            return true;
        }
        if (file.isDirectory()) {
            File[] children = file.listFiles();
            if (children != null) {
                for (File child : children) {
                    if (!deleteRecursively(child)) {
                        return false;
                    }
                }
            }
        }
        return file.delete();
    }

    private String sanitizeEntryPath(String entryPath) {
        if (entryPath == null) {
            return null;
        }

        String normalized = entryPath.trim().replace('\\', '/');
        if (normalized.isEmpty() || normalized.startsWith("/")) {
            return null;
        }

        String[] parts = normalized.split("/");
        for (String part : parts) {
            if (part.isEmpty() || ".".equals(part) || "..".equals(part)) {
                return null;
            }
        }

        return normalized;
    }

    private File resolveSafeIconFile(File modDirectory, String iconPath) {
        String safePath = sanitizeEntryPath(iconPath);
        if (safePath == null) {
            return null;
        }

        File iconFile = new File(modDirectory, safePath);
        try {
            String modRoot = modDirectory.getCanonicalPath();
            String iconCanonicalPath = iconFile.getCanonicalPath();
            if (!iconCanonicalPath.equals(modRoot) && !iconCanonicalPath.startsWith(modRoot + File.separator)) {
                return null;
            }
        } catch (IOException e) {
            return null;
        }

        if (!iconFile.isFile() || !isSupportedIconFile(iconFile)) {
            return null;
        }
        return iconFile;
    }

    private boolean isSupportedIconFile(File iconFile) {
        String name = iconFile.getName().toLowerCase();
        return name.endsWith(".png")
                || name.endsWith(".jpg")
                || name.endsWith(".jpeg")
                || name.endsWith(".webp");
    }

    private String deriveDisplayNameFromLibrary(String fileName) {
        String baseName = stripExtension(fileName);
        if (baseName.startsWith("lib") && baseName.length() > 3) {
            baseName = baseName.substring(3);
        }
        return baseName.isEmpty() ? "mod" : baseName;
    }

    private String buildTargetId(String preferredName, String fallbackName) {
        String candidate = sanitizeDirectoryName(preferredName);
        if (!candidate.isEmpty()) {
            return candidate;
        }

        candidate = sanitizeDirectoryName(fallbackName);
        if (!candidate.isEmpty()) {
            return candidate;
        }

        return "mod_" + System.currentTimeMillis();
    }

    private String sanitizeDirectoryName(String value) {
        if (value == null) {
            return "";
        }

        String sanitized = value.trim()
                .replace('/', '_')
                .replace('\\', '_')
                .replace(':', '_')
                .replace('*', '_')
                .replace('?', '_')
                .replace('"', '_')
                .replace('<', '_')
                .replace('>', '_')
                .replace('|', '_');

        while (sanitized.endsWith(".")) {
            sanitized = sanitized.substring(0, sanitized.length() - 1);
        }
        return sanitized.trim();
    }

    private String stripExtension(String fileName) {
        if (fileName == null) {
            return "";
        }

        int dotIndex = fileName.lastIndexOf('.');
        if (dotIndex <= 0) {
            return fileName;
        }
        return fileName.substring(0, dotIndex);
    }
}
