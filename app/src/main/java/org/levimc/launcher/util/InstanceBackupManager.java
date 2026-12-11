package org.levimc.launcher.util;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.UriPermission;
import android.provider.DocumentsContract;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import android.text.TextUtils;
import android.util.Log;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;

import org.levimc.launcher.core.mods.config.ConfigFiles;
import org.levimc.launcher.core.packages.InstalledPackages;
import org.levimc.launcher.core.packages.InstanceContent;
import org.levimc.launcher.core.packages.PackageService;
import org.levimc.launcher.core.packages.engine.Bedrock;
import org.levimc.launcher.core.packages.engine.Cancel;
import org.levimc.launcher.core.packages.engine.Listener;
import org.levimc.launcher.core.minecraft.MinecraftLauncher;
import org.levimc.launcher.core.versions.GameVersion;
import org.levimc.launcher.core.versions.VersionManager;
import org.levimc.launcher.core.versions.VersionProfileMetadataStore;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

/**
 * Backs up and restores instances as .levibackup files of the format shared with the desktop launcher
 * ({@link LeviBackupFormat}, schema 2). Backups of the earlier Android format ({@code levilauncher_instance_backup},
 * schema 1) are still restored.
 */
public class InstanceBackupManager {
    public static final String BACKUP_EXTENSION = ".levibackup";
    public static final String ZIP_EXTENSION = ".zip";

    private static final String TAG = "InstanceBackupManager";
    /** The earlier Android format, still restored; new backups are {@link LeviBackupFormat#FORMAT}. */
    private static final String FORMAT_ID = LeviBackupFormat.LEGACY_FORMAT;
    private static final int SCHEMA_VERSION = 1;
    private static final int BUFFER_SIZE = 131072;
    private static final String MANIFEST_ENTRY = "manifest.json";
    private static final String PROFILE_PREFIX = "profile/";
    private static final String SHARED_PREFIX = "shared/";
    private static final String RUNTIME_LIBS_PREFIX = "runtime_libs/";
    private static final String PACKAGE_PREFIX = "package/";
    /** The games/com.mojang of the internal storage, in an instance folder or the shared folder. */
    private static final String INTERNAL_GAME_DATA = LauncherStorage.INTERNAL_STORAGE_DIR + "/" + LauncherStorage.GAME_DATA_RELATIVE_PATH_UNIX;
    private static final String DOWNLOAD_RELATIVE_PATH =
            Environment.DIRECTORY_DOWNLOADS + "/LeviLauncher/Backups";
    private static final Gson GSON = new GsonBuilder().serializeNulls().setPrettyPrinting().create();

    private final Context context;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService executor = Executors.newSingleThreadExecutor();

    public interface BackupCallback {
        void onStarted();
        void onProgress(int progress);
        void onSuccess(String displayPath);
        void onError(String message);
    }

    public interface RestoreCallback {
        void onStarted();
        void onProgress(int progress);
        void onSuccess(String restoredName);
        void onError(String message);

        /**
         * Restored, with what could not be: packages that could not be installed again, configuration files of mods
         * that are missing.
         */
        default void onSuccess(String restoredName, List<String> warnings) {
            onSuccess(restoredName);
        }
    }

    /**
     * The instance a backup is of: the whole manifest of the earlier format, and the {@code instance} of this
     * platform's record in a .levibackup.
     */
    public static class BackupManifest {
        public String format = FORMAT_ID;
        public int schemaVersion = SCHEMA_VERSION;
        public String instanceName;
        public String directoryName;
        public String profileId;
        public String versionName;
        public boolean installed;
        public String packageName;
        public boolean versionIsolation;
        public boolean launchVertically;
        public boolean modMenuEnabled = true;
        public long createdAt;
    }

    private static class OutputTarget {
        Uri uri;
        File file;
        OutputStream outputStream;
        String displayPath;
    }

    private static class NamedSource {
        final File file;
        final String entryPath;

        NamedSource(File file, String entryPath) {
            this.file = file;
            this.entryPath = entryPath;
        }
    }

    public InstanceBackupManager(Context context) {
        this.context = context.getApplicationContext();
    }

    public void shutdown() {
        if (!executor.isShutdown()) {
            executor.shutdown();
        }
    }

    public boolean needsDownloadsFolderSelection() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) return false;
        Uri tree = getBackupDownloadsTree();
        if (tree == null) return true;
        for (UriPermission permission : context.getContentResolver().getPersistedUriPermissions()) {
            if (tree.equals(permission.getUri()) && permission.isReadPermission() && permission.isWritePermission()) return false;
        }
        return true;
    }

    public Intent downloadsFolderPicker() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        intent.putExtra(DocumentsContract.EXTRA_INITIAL_URI,
                DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", "primary:Download"));
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION | Intent.FLAG_GRANT_PREFIX_URI_PERMISSION);
        return intent;
    }

    public void setDownloadsFolder(Intent data) throws IOException {
        Uri tree = data == null ? null : data.getData();
        if (tree == null || !"com.android.externalstorage.documents".equals(tree.getAuthority())
                || !"primary:Download".equals(DocumentsContract.getTreeDocumentId(tree))) {
            throw new IOException(context.getString(org.levimc.launcher.R.string.backup_select_downloads));
        }
        int flags = data.getFlags() & (Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        if ((flags & (Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION))
                != (Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION)) {
            throw new IOException(context.getString(org.levimc.launcher.R.string.backup_select_downloads));
        }
        context.getContentResolver().takePersistableUriPermission(tree, flags);
        context.getSharedPreferences("instance_backups", Context.MODE_PRIVATE).edit()
                .putString("downloads_tree", tree.toString()).apply();
    }

    private Uri getBackupDownloadsTree() {
        String value = context.getSharedPreferences("instance_backups", Context.MODE_PRIVATE)
                .getString("downloads_tree", null);
        return value == null ? null : Uri.parse(value);
    }

    private Uri getOrCreateBackupDirectory(Uri tree, Uri parent, String name) throws IOException {
        Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getDocumentId(parent));
        String[] projection = {DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_MIME_TYPE};
        try (Cursor cursor = context.getContentResolver().query(children, projection, null, null, null)) {
            if (cursor == null) throw new IOException("Cannot read Downloads");
            while (cursor.moveToNext()) {
                if (name.equals(cursor.getString(1))) {
                    if (!DocumentsContract.Document.MIME_TYPE_DIR.equals(cursor.getString(2))) {
                        throw new IOException("Backup path is not a folder");
                    }
                    return DocumentsContract.buildDocumentUriUsingTree(tree, cursor.getString(0));
                }
            }
        }
        Uri directory = DocumentsContract.createDocument(context.getContentResolver(), parent,
                DocumentsContract.Document.MIME_TYPE_DIR, name);
        if (directory == null) throw new IOException("Cannot create backup folder");
        return directory;
    }

    public void backup(GameVersion version, BackupCallback callback) {
        executor.execute(() -> {
            postStarted(callback);
            OutputTarget target = null;
            PackageService.Held pkgLock = null;
            try {
                if (version == null) {
                    throw new IOException("No instance selected");
                }

                BackupManifest manifest = createManifest(version);
                String fileName = buildBackupFileName(manifest);
                // The package state (.lip and the packages' files) is read as it is; no package operation may change
                // it meanwhile.
                File profileRoot = getProfileRoot(version);
                pkgLock = lockPackages(profileRoot);
                target = createOutputTarget(fileName);

                List<NamedSource> packageSources = collectInstalledPackageSources(version);
                long totalBytes = countBackupBytes(version, packageSources);
                long[] copiedBytes = {0L};
                int[] lastProgress = {-1};
                Set<String> addedEntries = new HashSet<>();
                File sharedRoot = LauncherStorage.getSharedRoot(context);
                Packages pkgs = packagesOf(profileRoot);
                LeviBackupFormat.Writer layout = new LeviBackupFormat.Writer(PackageService.rid(),
                        (scope, packPath) -> packUuid(new File(LeviBackupFormat.SHARED.equals(scope) ? sharedRoot : profileRoot, packPath)));
                for (String folder : pkgs.modFolders) layout.packageModFolder(folder);
                Map<String, Set<String>> configFiles = new HashMap<>();
                EntryNamer profileNames = (file, rel) -> {
                    boolean config = false;
                    String[] parts = rel.split("/", 3);
                    if (parts.length == 3 && parts[0].equals("mods")) {
                        config = configFiles.computeIfAbsent(parts[1], f -> new HashSet<>(ConfigFiles.list(new File(profileRoot, "mods/" + f))))
                                .contains(parts[2]);
                    }
                    return layout.entryOf(LeviBackupFormat.PROFILE, rel, config, pkgs.owns(file));
                };

                try (ZipOutputStream zos = new ZipOutputStream(target.outputStream)) {
                    postProgress(callback, 2, lastProgress);
                    zipDirectory(profileRoot, profileNames, zos, addedEntries, copiedBytes, totalBytes, lastProgress, callback);

                    if (!version.versionIsolation) {
                        zipDirectory(sharedRoot, (file, rel) -> layout.entryOf(LeviBackupFormat.SHARED, rel, false, pkgs.owns(file)),
                                zos, addedEntries, copiedBytes, totalBytes, lastProgress, callback);
                    }

                    File runtimeLibDir = MinecraftLauncher.getRuntimeLibDir(context, manifest.profileId);
                    zipDirectory(runtimeLibDir, (file, rel) -> layout.entryOf(LeviBackupFormat.RUNTIME_LIBS, rel, false, false),
                            zos, addedEntries, copiedBytes, totalBytes, lastProgress, callback);

                    for (NamedSource source : packageSources) {
                        String rel = source.entryPath.substring(PACKAGE_PREFIX.length());
                        zipSingleFile(source.file, layout.entryOf(LeviBackupFormat.PACKAGE, rel, false, false), zos, addedEntries,
                                copiedBytes, totalBytes, lastProgress, callback);
                    }

                    if (!pkgs.explicit.isEmpty()) {
                        writeText(zos, LeviBackupFormat.PACKAGES, LeviBackupFormat.packagesJson(pkgs.explicit), addedEntries);
                    }
                    JsonObject instance = GSON.toJsonTree(manifest).getAsJsonObject();
                    instance.remove("format");
                    instance.remove("schemaVersion");
                    writeText(zos, MANIFEST_ENTRY, layout.manifest(manifest.createdAt, manifest.versionName,
                            manifest.instanceName, instance, !pkgs.explicit.isEmpty()), addedEntries);
                }

                finishOutputTarget(target, true);
                postProgress(callback, 100, lastProgress);
                postBackupSuccess(callback, target.displayPath);
            } catch (Exception e) {
                Log.e(TAG, "Failed to backup instance", e);
                if (target != null) {
                    finishOutputTarget(target, false);
                }
                postBackupError(callback, e.getMessage());
            } finally {
                if (pkgLock != null) {
                    pkgLock.close();
                }
            }
        });
    }

    public void restore(Uri backupUri, RestoreCallback callback) {
        executor.execute(() -> {
            postStarted(callback);
            File tempFile = new File(context.getCacheDir(), "instance_restore_" + System.currentTimeMillis() + ".zip");
            try {
                copyUriToTempFile(backupUri, tempFile, callback);
                postProgress(callback, 10, new int[]{-1});

                try (ZipFile zipFile = new ZipFile(tempFile)) {
                    validateZipFile(zipFile);
                    LeviBackupFormat.Manifest read = readSharedManifest(zipFile);
                    if (read.isShared()) {
                        List<String> warnings = new ArrayList<>();
                        String restoredName = restoreShared(zipFile, read, callback, warnings);
                        postRestoreSuccess(callback, restoredName, warnings);
                        return;
                    }
                    BackupManifest manifest = readManifest(zipFile);
                    validateManifest(manifest);

                    boolean restoredInstalledData = manifest.installed;
                    String restoredName = restoredInstalledData
                            ? restoreInstalledData(zipFile, manifest, null, callback)
                            : restoreCustomInstance(zipFile, manifest, null, callback);

                    VersionManager.get(context).loadAllVersions();
                    postRestoreSuccess(callback, restoredName, new ArrayList<>());
                }
            } catch (Exception e) {
                Log.e(TAG, "Failed to restore instance backup", e);
                postRestoreError(callback, e.getMessage());
            } finally {
                if (tempFile.exists()) {
                    tempFile.delete();
                }
            }
        });
    }

    public static boolean isBackupFileName(String fileName) {
        if (fileName == null) return false;
        String lower = fileName.toLowerCase(Locale.ROOT);
        return lower.endsWith(BACKUP_EXTENSION) || lower.endsWith(ZIP_EXTENSION);
    }

    public static boolean isBackupIntent(Context context, Intent intent) {
        if (intent == null) return false;
        Uri data = intent.getData();
        if (hasStrongBackupExtension(context, data)) {
            return true;
        }
        if (intent.getClipData() == null) {
            return false;
        }
        for (int i = 0; i < intent.getClipData().getItemCount(); i++) {
            if (hasStrongBackupExtension(context, intent.getClipData().getItemAt(i).getUri())) {
                return true;
            }
        }
        return false;
    }

    public static String toManifestJson(BackupManifest manifest) {
        return GSON.toJson(manifest);
    }

    public static BackupManifest parseManifestJson(String json) {
        return GSON.fromJson(json, BackupManifest.class);
    }

    public static String generateRestoredDirectoryName(File minecraftRoot, String originalName) {
        String sanitized = LauncherStorage.sanitizeProfileId(originalName);
        File original = new File(minecraftRoot, sanitized);
        if (!original.exists()) {
            return sanitized;
        }

        String restoredBase = sanitized + "_restored";
        File restored = new File(minecraftRoot, restoredBase);
        if (!restored.exists()) {
            return restoredBase;
        }

        int index = 1;
        while (new File(minecraftRoot, restoredBase + "_" + index).exists()) {
            index++;
        }
        return restoredBase + "_" + index;
    }

    public static String normalizeZipEntryName(String name) {
        if (name == null) return "";
        String normalized = name.trim().replace('\\', '/');
        while (normalized.startsWith("./")) {
            normalized = normalized.substring(2);
        }
        while (normalized.contains("//")) {
            normalized = normalized.replace("//", "/");
        }
        return normalized;
    }

    public static boolean isSafeZipEntryName(String name) {
        if (name == null) return false;
        String raw = name.trim();
        if (raw.isEmpty() || raw.indexOf('\0') >= 0) return false;
        if (raw.startsWith("/") || raw.startsWith("\\") || raw.matches("^[A-Za-z]:.*")) {
            return false;
        }

        String normalized = normalizeZipEntryName(raw);
        if (normalized.isEmpty() || normalized.startsWith("/") || normalized.matches("^[A-Za-z]:.*")) {
            return false;
        }

        String[] segments = normalized.split("/");
        for (String segment : segments) {
            if ("..".equals(segment)) {
                return false;
            }
        }
        return true;
    }

    private BackupManifest createManifest(GameVersion version) {
        BackupManifest manifest = new BackupManifest();
        manifest.instanceName = firstNonEmpty(stripVersionSuffix(version.displayName, version.versionCode),
                version.directoryName, version.versionCode, "instance");
        manifest.directoryName = firstNonEmpty(version.directoryName, version.getStorageProfileId());
        manifest.profileId = version.getStorageProfileId();
        manifest.versionName = firstNonEmpty(version.versionCode, manifest.directoryName);
        manifest.installed = version.isInstalled;
        manifest.packageName = version.packageName;
        manifest.versionIsolation = version.versionIsolation;
        manifest.launchVertically = version.launchVertically;
        manifest.modMenuEnabled = VersionManager.get(context).isInstanceModMenuEnabled(version);
        manifest.createdAt = System.currentTimeMillis();
        return manifest;
    }

    private String buildBackupFileName(BackupManifest manifest) {
        String timestamp = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date(manifest.createdAt));
        return "levilauncher_instance_"
                + sanitizeFileName(firstNonEmpty(manifest.directoryName, manifest.instanceName, "instance"))
                + "_"
                + timestamp
                + BACKUP_EXTENSION;
    }

    private OutputTarget createOutputTarget(String fileName) throws IOException {
        OutputTarget target = new OutputTarget();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ContentValues values = new ContentValues();
            values.put(MediaStore.MediaColumns.DISPLAY_NAME, fileName);
            values.put(MediaStore.MediaColumns.MIME_TYPE, "application/zip");
            values.put(MediaStore.MediaColumns.RELATIVE_PATH, DOWNLOAD_RELATIVE_PATH);
            values.put(MediaStore.MediaColumns.IS_PENDING, 1);

            ContentResolver resolver = context.getContentResolver();
            target.uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
            if (target.uri == null) {
                throw new IOException("Failed to create backup file");
            }
            target.outputStream = resolver.openOutputStream(target.uri);
            if (target.outputStream == null) {
                throw new IOException("Failed to open backup output");
            }
            target.displayPath = DOWNLOAD_RELATIVE_PATH + "/" + fileName;
            return target;
        }

        Uri tree = getBackupDownloadsTree();
        if (tree == null) throw new IOException(context.getString(org.levimc.launcher.R.string.backup_select_downloads));
        Uri downloads = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree));
        Uri launcherFolder = getOrCreateBackupDirectory(tree, downloads, "LeviLauncher");
        Uri backupFolder = getOrCreateBackupDirectory(tree, launcherFolder, "Backups");
        target.uri = DocumentsContract.createDocument(context.getContentResolver(), backupFolder, "application/zip", fileName);
        if (target.uri == null) throw new IOException("Cannot create backup file");
        try {
            target.outputStream = context.getContentResolver().openOutputStream(target.uri);
            if (target.outputStream == null) throw new IOException("Cannot open backup file");
        } catch (IOException | RuntimeException error) {
            DocumentsContract.deleteDocument(context.getContentResolver(), target.uri);
            throw error;
        }
        target.displayPath = DOWNLOAD_RELATIVE_PATH + "/" + fileName;
        return target;
    }

    private void finishOutputTarget(OutputTarget target, boolean success) {
        try {
            if (target.outputStream != null) {
                target.outputStream.close();
            }
        } catch (Exception ignored) {}

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && target.uri != null) {
            ContentResolver resolver = context.getContentResolver();
            if (success) {
                ContentValues values = new ContentValues();
                values.put(MediaStore.MediaColumns.IS_PENDING, 0);
                resolver.update(target.uri, values, null, null);
            } else {
                resolver.delete(target.uri, null, null);
            }
        } else if (!success && target.uri != null) {
            try {
                DocumentsContract.deleteDocument(context.getContentResolver(), target.uri);
            } catch (Exception ignored) {
            }
        } else if (!success && target.file != null && target.file.exists()) {
            target.file.delete();
        }
    }

    private File getProfileRoot(GameVersion version) {
        if (version.versionDir != null) {
            return version.versionDir;
        }
        return LauncherStorage.getVersionRoot(context, version.getStorageProfileId());
    }

    private List<NamedSource> collectInstalledPackageSources(GameVersion version) {
        List<NamedSource> result = new ArrayList<>();
        if (version == null || !version.isInstalled) {
            return result;
        }

        String packageName = firstNonEmpty(version.packageName, MinecraftLauncher.MC_PACKAGE_NAME);
        try {
            ApplicationInfo info = context.getPackageManager().getApplicationInfo(packageName, 0);
            addPackageSource(result, info.sourceDir, PACKAGE_PREFIX + "base.apk");
            if (info.splitSourceDirs != null) {
                for (String split : info.splitSourceDirs) {
                    addPackageSource(result, split, PACKAGE_PREFIX + "splits/" + new File(split).getName());
                }
            }
            if (info.splitPublicSourceDirs != null) {
                for (String split : info.splitPublicSourceDirs) {
                    addPackageSource(result, split, PACKAGE_PREFIX + "splits/" + new File(split).getName());
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "Failed to collect installed package sources", e);
        }
        return result;
    }

    private void addPackageSource(List<NamedSource> result, String path, String entryPath) {
        if (TextUtils.isEmpty(path)) return;
        File file = new File(path);
        if (!file.isFile()) return;
        for (NamedSource existing : result) {
            if (existing.file.equals(file)) return;
        }
        result.add(new NamedSource(file, entryPath));
    }

    private long countBackupBytes(GameVersion version, List<NamedSource> packageSources) {
        long total = 0L;
        total += countFileBytes(getProfileRoot(version));
        if (!version.versionIsolation) {
            total += countFileBytes(LauncherStorage.getSharedRoot(context));
        }
        total += countFileBytes(MinecraftLauncher.getRuntimeLibDir(context, version.getStorageProfileId()));
        for (NamedSource source : packageSources) {
            total += Math.max(0L, source.file.length());
        }
        return Math.max(total, 1L);
    }

    private long countFileBytes(File file) {
        if (file == null || !file.exists()) return 0L;
        if (file.isFile()) return Math.max(0L, file.length());
        long total = 0L;
        File[] children = file.listFiles();
        if (children != null) {
            for (File child : children) {
                total += countFileBytes(child);
            }
        }
        return total;
    }

    /** The entry of a file of a directory being archived (its path relative to the directory), or null to leave it out. */
    private interface EntryNamer {
        String entryOf(File file, String relativePath);
    }

    private void writeText(ZipOutputStream zos, String name, String text, Set<String> addedEntries) throws IOException {
        ZipEntry entry = new ZipEntry(name);
        zos.putNextEntry(entry);
        zos.write(text.getBytes(StandardCharsets.UTF_8));
        zos.closeEntry();
        addedEntries.add(name);
    }

    private void zipDirectory(
            File root,
            EntryNamer names,
            ZipOutputStream zos,
            Set<String> addedEntries,
            long[] copiedBytes,
            long totalBytes,
            int[] lastProgress,
            BackupCallback callback
    ) throws IOException {
        if (root == null || !root.isDirectory()) return;
        File[] children = root.listFiles();
        if (children == null) return;
        String rootPath = root.getCanonicalPath();
        for (File child : children) {
            zipDirectoryChild(root, rootPath, child, names, zos, addedEntries,
                    copiedBytes, totalBytes, lastProgress, callback);
        }
    }

    private void zipDirectoryChild(
            File root,
            String rootPath,
            File file,
            EntryNamer names,
            ZipOutputStream zos,
            Set<String> addedEntries,
            long[] copiedBytes,
            long totalBytes,
            int[] lastProgress,
            BackupCallback callback
    ) throws IOException {
        String filePath = file.getCanonicalPath();
        if (!isWithinRoot(rootPath, filePath)) {
            return;
        }

        if (file.isDirectory()) {
            File[] children = file.listFiles();
            if (children != null) {
                for (File child : children) {
                    zipDirectoryChild(root, rootPath, child, names, zos, addedEntries,
                            copiedBytes, totalBytes, lastProgress, callback);
                }
            }
        } else {
            String relativePath = normalizeZipEntryName(root.toURI().relativize(file.toURI()).getPath());
            String entryPath = names.entryOf(file, relativePath);
            if (entryPath != null) {
                zipSingleFile(file, entryPath, zos, addedEntries, copiedBytes, totalBytes, lastProgress, callback);
            }
        }
    }

    private void zipSingleFile(
            File file,
            String entryPath,
            ZipOutputStream zos,
            Set<String> addedEntries,
            long[] copiedBytes,
            long totalBytes,
            int[] lastProgress,
            BackupCallback callback
    ) throws IOException {
        if (file == null || !file.isFile() || entryPath == null) return;
        String normalizedEntryPath = normalizeZipEntryName(entryPath);
        if (!isSafeZipEntryName(normalizedEntryPath) || !addedEntries.add(normalizedEntryPath)) {
            return;
        }

        ZipEntry entry = new ZipEntry(normalizedEntryPath);
        entry.setTime(file.lastModified());
        zos.putNextEntry(entry);
        try (InputStream input = new BufferedInputStream(new FileInputStream(file))) {
            byte[] buffer = new byte[BUFFER_SIZE];
            int len;
            while ((len = input.read(buffer)) != -1) {
                zos.write(buffer, 0, len);
                copiedBytes[0] += len;
                postProgressFromBytes(callback, copiedBytes[0], totalBytes, 2, 99, lastProgress);
            }
        }
        zos.closeEntry();
    }

    private void copyUriToTempFile(Uri uri, File tempFile, RestoreCallback callback) throws IOException {
        if (uri == null) {
            throw new IOException("Backup file is missing");
        }

        long totalBytes = getContentSize(uri);
        int[] lastProgress = {-1};
        try (InputStream input = context.getContentResolver().openInputStream(uri);
             OutputStream output = new FileOutputStream(tempFile)) {
            if (input == null) {
                throw new IOException("Cannot open backup file");
            }
            byte[] buffer = new byte[BUFFER_SIZE];
            long copied = 0L;
            int len;
            while ((len = input.read(buffer)) != -1) {
                output.write(buffer, 0, len);
                copied += len;
                if (totalBytes > 0) {
                    postProgressFromBytes(callback, copied, totalBytes, 0, 10, lastProgress);
                }
            }
        }
    }

    private long getContentSize(Uri uri) {
        if (uri == null) return -1L;
        if ("file".equals(uri.getScheme()) && uri.getPath() != null) {
            return new File(uri.getPath()).length();
        }

        try (Cursor cursor = context.getContentResolver().query(uri, null, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                int sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE);
                if (sizeIndex >= 0) {
                    return cursor.getLong(sizeIndex);
                }
            }
        } catch (Exception ignored) {}

        try (ParcelFileDescriptor fd = context.getContentResolver().openFileDescriptor(uri, "r")) {
            if (fd != null) {
                return fd.getStatSize();
            }
        } catch (Exception ignored) {}
        return -1L;
    }

    private void validateZipFile(ZipFile zipFile) throws IOException {
        boolean hasManifest = false;
        Enumeration<? extends ZipEntry> entries = zipFile.entries();
        while (entries.hasMoreElements()) {
            ZipEntry entry = entries.nextElement();
            String entryName = normalizeZipEntryName(entry.getName());
            if (!isSafeZipEntryName(entryName)) {
                throw new IOException("Unsafe backup entry: " + entry.getName());
            }
            if (MANIFEST_ENTRY.equals(entryName)) {
                hasManifest = true;
            }
        }
        if (!hasManifest) {
            throw new IOException("Invalid backup: manifest.json not found");
        }
    }

    private BackupManifest readManifest(ZipFile zipFile) throws IOException {
        ZipEntry manifestEntry = findEntry(zipFile, MANIFEST_ENTRY);
        if (manifestEntry == null || manifestEntry.isDirectory()) {
            throw new IOException("Invalid backup manifest");
        }

        try (InputStream input = zipFile.getInputStream(manifestEntry)) {
            byte[] data = readAllBytes(input, Math.max(1L, manifestEntry.getSize()));
            String json = new String(data, StandardCharsets.UTF_8);
            return parseManifestJson(json);
        } catch (Exception e) {
            throw new IOException("Invalid backup manifest", e);
        }
    }

    private void validateManifest(BackupManifest manifest) throws IOException {
        if (manifest == null || !FORMAT_ID.equals(manifest.format)) {
            throw new IOException("Unknown backup format");
        }
        if (manifest.schemaVersion <= 0 || manifest.schemaVersion > SCHEMA_VERSION) {
            throw new IOException("Unsupported backup version");
        }
        if (TextUtils.isEmpty(manifest.profileId) && TextUtils.isEmpty(manifest.directoryName)) {
            throw new IOException("Backup manifest is missing instance identity");
        }
    }

    private String restoreCustomInstance(ZipFile zipFile, BackupManifest manifest, LeviBackupFormat.Manifest shared,
                                         RestoreCallback callback) throws IOException {
        File minecraftRoot = LauncherStorage.getMinecraftRoot(context);
        String originalName = firstNonEmpty(manifest.directoryName, manifest.profileId, "restored_instance");
        String targetName = generateRestoredDirectoryName(minecraftRoot, originalName);
        File targetProfileRoot = new File(minecraftRoot, targetName);
        File targetRuntimeRoot = MinecraftLauncher.getRuntimeLibDir(context, targetName);
        boolean sharedRestoredIntoProfile = shared == null ? containsPrefix(zipFile, SHARED_PREFIX)
                : containsPrefix(zipFile, LeviBackupFormat.PLATFORM + "/" + PackageService.rid() + "/" + SHARED_PREFIX)
                || hasSharedOrigin(shared);

        boolean success = false;
        try {
            if (!targetProfileRoot.exists() && !targetProfileRoot.mkdirs()) {
                throw new IOException("Failed to create instance directory");
            }
            try (PackageService.Held ignored = lockPackages(targetProfileRoot)) {
                Portable portable = shared == null ? null : new Portable(shared, targetProfileRoot, targetProfileRoot,
                        new File(targetProfileRoot, INTERNAL_GAME_DATA));
                extractBackupEntries(zipFile, callback, resolver(shared, targetProfileRoot, targetProfileRoot,
                        targetRuntimeRoot, false, portable));
            }
            recoverRestoredPackages(targetProfileRoot);
            updateCustomMetadata(targetName, manifest, sharedRestoredIntoProfile);
            selectRestoredCustomVersion(targetName);
            success = true;
            return targetName;
        } finally {
            if (!success) {
                deleteDir(targetProfileRoot);
                deleteDir(targetRuntimeRoot);
            }
        }
    }

    private String restoreInstalledData(ZipFile zipFile, BackupManifest manifest, LeviBackupFormat.Manifest shared,
                                        RestoreCallback callback) throws IOException {
        String packageName = firstNonEmpty(manifest.packageName, MinecraftLauncher.MC_PACKAGE_NAME);
        try {
            context.getPackageManager().getPackageInfo(packageName, 0);
        } catch (PackageManager.NameNotFoundException e) {
            throw new IOException("Minecraft is not installed");
        }

        File profileRoot = LauncherStorage.getVersionRoot(context, LauncherStorage.INSTALLED_MINECRAFT_PROFILE_ID);
        File sharedRoot = LauncherStorage.getSharedRoot(context);
        File runtimeRoot = MinecraftLauncher.getRuntimeLibDir(context, LauncherStorage.INSTALLED_MINECRAFT_PROFILE_ID);

        try (PackageService.Held ignored = lockPackages(profileRoot)) {
            Portable portable = shared == null ? null : new Portable(shared, profileRoot, sharedRoot,
                    new File(sharedRoot, INTERNAL_GAME_DATA));
            extractBackupEntries(zipFile, callback, resolver(shared, profileRoot, sharedRoot, runtimeRoot, true, portable));
        }
        recoverRestoredPackages(profileRoot);
        return firstNonEmpty(manifest.instanceName, LauncherStorage.INSTALLED_MINECRAFT_PROFILE_ID);
    }

    /** Recovers an interrupted package operation of root, then holds it so no operation changes it. */
    private PackageService.Held lockPackages(File root) throws IOException {
        return PackageService.get().lockWorkspace(root);
    }

    /** A restored instance may hold the journal of an operation interrupted before the backup. */
    private void recoverRestoredPackages(File root) {
        try {
            PackageService.get().lockWorkspace(root).close();
        } catch (IOException e) {
            Log.w(TAG, "Recovering the restored packages failed: " + e.getMessage(), e);
        }
    }

    private boolean shouldSkipInstalledProfileEntry(String relativePath) {
        String normalized = normalizeZipEntryName(relativePath);
        return "base.apk.levi".equals(normalized) || normalized.startsWith("splits/");
    }

    private void extractBackupEntries(ZipFile zipFile, RestoreCallback callback, RestoreTargetResolver resolver) throws IOException {
        long totalBytes = countRestorableBytes(zipFile, resolver);
        long[] copiedBytes = {0L};
        int[] lastProgress = {-1};

        Enumeration<? extends ZipEntry> entries = zipFile.entries();
        while (entries.hasMoreElements()) {
            ZipEntry entry = entries.nextElement();
            String entryName = normalizeZipEntryName(entry.getName());
            if (entry.isDirectory() || MANIFEST_ENTRY.equals(entryName) || entryName.startsWith(PACKAGE_PREFIX)) {
                continue;
            }

            RestoreTarget target = resolver.resolve(entryName);
            if (target == null) {
                continue;
            }
            copyZipEntry(zipFile, entry, target.baseDir, target.relativePath,
                    copiedBytes, totalBytes, lastProgress, callback);
        }
        postProgress(callback, 100, lastProgress);
    }

    private long countRestorableBytes(ZipFile zipFile, RestoreTargetResolver resolver) {
        long total = 0L;
        Enumeration<? extends ZipEntry> entries = zipFile.entries();
        while (entries.hasMoreElements()) {
            ZipEntry entry = entries.nextElement();
            String entryName = normalizeZipEntryName(entry.getName());
            if (entry.isDirectory() || MANIFEST_ENTRY.equals(entryName) || entryName.startsWith(PACKAGE_PREFIX)) {
                continue;
            }
            try {
                if (resolver.resolve(entryName) == null) {
                    continue;
                }
            } catch (IOException ignored) {
                continue;
            }
            long size = entry.getSize();
            if (size > 0) {
                total += size;
            }
        }
        return Math.max(total, 1L);
    }

    private void copyZipEntry(
            ZipFile zipFile,
            ZipEntry entry,
            File baseDir,
            String relativePath,
            long[] copiedBytes,
            long totalBytes,
            int[] lastProgress,
            RestoreCallback callback
    ) throws IOException {
        if (baseDir == null || TextUtils.isEmpty(relativePath)) return;
        File target = resolveTargetFile(baseDir, relativePath);
        File parent = target.getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs()) {
            throw new IOException("Failed to create directory: " + parent.getAbsolutePath());
        }

        try (InputStream input = zipFile.getInputStream(entry);
             OutputStream output = new FileOutputStream(target)) {
            byte[] buffer = new byte[BUFFER_SIZE];
            int len;
            while ((len = input.read(buffer)) != -1) {
                output.write(buffer, 0, len);
                copiedBytes[0] += len;
                postProgressFromBytes(callback, copiedBytes[0], totalBytes, 10, 99, lastProgress);
            }
        }
        if (entry.getTime() > 0) {
            target.setLastModified(entry.getTime());
        }
    }

    private File resolveTargetFile(File baseDir, String relativePath) throws IOException {
        if (!baseDir.exists() && !baseDir.mkdirs()) {
            throw new IOException("Failed to create directory: " + baseDir.getAbsolutePath());
        }
        File target = new File(baseDir, relativePath);
        String basePath = baseDir.getCanonicalPath();
        String targetPath = target.getCanonicalPath();
        if (!isWithinRoot(basePath, targetPath)) {
            throw new IOException("Unsafe backup entry target: " + relativePath);
        }
        return target;
    }

    private void updateCustomMetadata(String targetName, BackupManifest manifest, boolean sharedRestoredIntoProfile) throws IOException {
        VersionProfileMetadataStore store = new VersionProfileMetadataStore();
        File metadataDir = LauncherStorage.getProfileMetadataDir(context, targetName);
        store.update(metadataDir,
                VersionProfileMetadataStore.Defaults.custom(targetName, manifest.versionName),
                metadata -> {
                    metadata.profileId = LauncherStorage.sanitizeProfileId(targetName);
                    metadata.directoryName = targetName;
                    metadata.versionName = firstNonEmpty(manifest.versionName, targetName);
                    metadata.displayName = firstNonEmpty(manifest.instanceName, null);
                    metadata.versionIsolation = sharedRestoredIntoProfile || manifest.versionIsolation;
                    metadata.launchVertically = manifest.launchVertically;
                    metadata.modMenuEnabled = manifest.modMenuEnabled;
                    metadata.installed = false;
                    metadata.packageName = null;
                });
    }

    private void selectRestoredCustomVersion(String targetName) {
        VersionManager manager = VersionManager.get(context);
        manager.loadAllVersions();
        for (GameVersion version : manager.getCustomVersions()) {
            if (targetName.equals(version.directoryName)) {
                manager.selectVersion(version);
                return;
            }
        }
    }

    private boolean containsPrefix(ZipFile zipFile, String prefix) {
        Enumeration<? extends ZipEntry> entries = zipFile.entries();
        while (entries.hasMoreElements()) {
            String name = normalizeZipEntryName(entries.nextElement().getName());
            if (name.startsWith(prefix) && name.length() > prefix.length()) {
                return true;
            }
        }
        return false;
    }

    private ZipEntry findEntry(ZipFile zipFile, String normalizedName) {
        Enumeration<? extends ZipEntry> entries = zipFile.entries();
        while (entries.hasMoreElements()) {
            ZipEntry entry = entries.nextElement();
            if (normalizedName.equals(normalizeZipEntryName(entry.getName()))) {
                return entry;
            }
        }
        return null;
    }

    private byte[] readAllBytes(InputStream input, long expectedSize) throws IOException {
        java.io.ByteArrayOutputStream output = new java.io.ByteArrayOutputStream(
                expectedSize > 0 && expectedSize < Integer.MAX_VALUE ? (int) expectedSize : BUFFER_SIZE
        );
        byte[] buffer = new byte[8192];
        int len;
        while ((len = input.read(buffer)) != -1) {
            output.write(buffer, 0, len);
        }
        return output.toByteArray();
    }

    private static boolean hasStrongBackupExtension(Context context, Uri uri) {
        if (uri == null) return false;
        return hasLevibackupExtension(uri.getPath())
                || hasLevibackupExtension(uri.getLastPathSegment())
                || hasLevibackupExtension(resolveDisplayName(context, uri));
    }

    private static boolean hasLevibackupExtension(String value) {
        return value != null && value.toLowerCase(Locale.ROOT).endsWith(BACKUP_EXTENSION);
    }

    private static String resolveDisplayName(Context context, Uri uri) {
        if (context == null || uri == null) return null;
        try (Cursor cursor = context.getContentResolver().query(uri, null, null, null, null)) {
            if (cursor == null || !cursor.moveToFirst()) return null;
            int nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
            return nameIndex >= 0 ? cursor.getString(nameIndex) : null;
        } catch (Exception ignored) {
            return null;
        }
    }

    private boolean isWithinRoot(String rootPath, String childPath) {
        return childPath.equals(rootPath) || childPath.startsWith(rootPath + File.separator);
    }

    private void postStarted(BackupCallback callback) {
        if (callback != null) {
            mainHandler.post(callback::onStarted);
        }
    }

    private void postStarted(RestoreCallback callback) {
        if (callback != null) {
            mainHandler.post(callback::onStarted);
        }
    }

    private void postProgress(BackupCallback callback, int progress, int[] lastProgress) {
        if (callback == null) return;
        int clamped = Math.max(0, Math.min(100, progress));
        if (lastProgress != null && clamped <= lastProgress[0] && clamped < 100) return;
        if (lastProgress != null) lastProgress[0] = clamped;
        mainHandler.post(() -> callback.onProgress(clamped));
    }

    private void postProgress(RestoreCallback callback, int progress, int[] lastProgress) {
        if (callback == null) return;
        int clamped = Math.max(0, Math.min(100, progress));
        if (lastProgress != null && clamped <= lastProgress[0] && clamped < 100) return;
        if (lastProgress != null) lastProgress[0] = clamped;
        mainHandler.post(() -> callback.onProgress(clamped));
    }

    private void postProgressFromBytes(
            BackupCallback callback,
            long copied,
            long total,
            int start,
            int end,
            int[] lastProgress
    ) {
        if (total <= 0) return;
        int progress = start + (int) ((Math.min(copied, total) * (end - start)) / total);
        postProgress(callback, progress, lastProgress);
    }

    private void postProgressFromBytes(
            RestoreCallback callback,
            long copied,
            long total,
            int start,
            int end,
            int[] lastProgress
    ) {
        if (total <= 0) return;
        int progress = start + (int) ((Math.min(copied, total) * (end - start)) / total);
        postProgress(callback, progress, lastProgress);
    }

    private void postBackupSuccess(BackupCallback callback, String displayPath) {
        if (callback != null) {
            mainHandler.post(() -> callback.onSuccess(displayPath));
        }
    }

    private void postBackupError(BackupCallback callback, String message) {
        if (callback != null) {
            mainHandler.post(() -> callback.onError(firstNonEmpty(message, "Backup failed")));
        }
    }

    private void postRestoreSuccess(RestoreCallback callback, String restoredName, List<String> warnings) {
        mainHandler.post(() -> {
            if (callback != null) callback.onSuccess(restoredName, warnings);
        });
    }

    private void postRestoreError(RestoreCallback callback, String message) {
        if (callback != null) {
            mainHandler.post(() -> callback.onError(firstNonEmpty(message, "Restore failed")));
        }
    }

    private static String sanitizeFileName(String value) {
        String safe = firstNonEmpty(value, "instance").replaceAll("[^A-Za-z0-9._-]+", "_");
        while (safe.startsWith(".")) safe = safe.substring(1);
        while (safe.endsWith(".")) safe = safe.substring(0, safe.length() - 1);
        return safe.isEmpty() ? "instance" : safe;
    }

    private static String stripVersionSuffix(String displayName, String versionCode) {
        if (TextUtils.isEmpty(displayName)) return "";
        String trimmed = displayName.trim();
        if (TextUtils.isEmpty(versionCode)) return trimmed;
        String suffix = " (" + versionCode + ")";
        if (trimmed.endsWith(suffix)) {
            return trimmed.substring(0, trimmed.length() - suffix.length()).trim();
        }
        return trimmed;
    }

    private static String firstNonEmpty(String... values) {
        if (values == null) return "";
        for (String value : values) {
            if (value != null && !value.trim().isEmpty()) {
                return value.trim();
            }
        }
        return "";
    }

    private boolean deleteDir(File file) {
        if (file == null || !file.exists()) return true;
        if (file.isDirectory()) {
            File[] children = file.listFiles();
            if (children != null) {
                for (File child : children) {
                    if (!deleteDir(child)) return false;
                }
            }
        }
        return file.delete();
    }

    private interface RestoreTargetResolver {
        /** Where the file of an entry goes, or null to leave it out. */
        RestoreTarget resolve(String entryName) throws IOException;
    }

    // #region .levibackup (schema 2)

    /** The packages of an instance as a backup sees them. */
    private static final class Packages {
        /** The canonical paths of the files of packages that a restore installs again. */
        final Set<String> owned = new HashSet<>();
        /** The mod folders of those packages, whose configuration files are kept. */
        final Set<String> modFolders = new LinkedHashSet<>();
        /** The explicit packages, for packages.json. */
        final List<LeviBackupFormat.Pkg> explicit = new ArrayList<>();

        boolean owns(File f) {
            if (owned.isEmpty()) return false;
            try {
                return owned.contains(f.getCanonicalPath());
            } catch (IOException e) {
                return false;
            }
        }
    }

    /**
     * The packages of a workspace that a restore installs again: those from remote repositories (GitHub, CurseForge),
     * not local files, URLs or content of the launcher ({@code levimc.internal}), whose files stay in the backup.
     */
    private Packages packagesOf(File workspace) {
        Packages out = new Packages();
        InstalledPackages ws;
        try {
            ws = InstalledPackages.read(workspace);
        } catch (PackageService.Failure e) {
            Log.w(TAG, "Backing up without packages: " + PackageService.message(e));
            return out;
        }
        for (InstalledPackages.Pkg p : ws.packages()) {
            String ref = p.ref.toLowerCase(Locale.ROOT);
            if (p.isLocal() || ref.startsWith("https://") || p.id.toLowerCase(Locale.ROOT).startsWith("levimc.internal/")) continue;
            for (String f : p.files) {
                try {
                    out.owned.add(new File(workspace, f).getCanonicalPath());
                } catch (IOException ignored) {
                    // not a path of this device
                }
            }
            out.modFolders.addAll(p.folders);
            if (p.explicit) out.explicit.add(new LeviBackupFormat.Pkg(p.id, p.variant, p.version));
        }
        return out;
    }

    /** The header UUID of the pack folder dir, or null. */
    private static String packUuid(File dir) {
        try {
            Bedrock.Pack pack = Bedrock.pack(java.nio.file.Files.readAllBytes(new File(dir, "manifest.json").toPath()), "");
            return pack == null ? null : pack.id;
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    private LeviBackupFormat.Manifest readSharedManifest(ZipFile zipFile) throws IOException {
        ZipEntry manifestEntry = findEntry(zipFile, MANIFEST_ENTRY);
        if (manifestEntry == null || manifestEntry.isDirectory()) {
            throw new IOException("Invalid backup manifest");
        }
        LeviBackupFormat.Manifest m;
        try (InputStream input = zipFile.getInputStream(manifestEntry)) {
            m = LeviBackupFormat.Manifest.parse(new String(readAllBytes(input, Math.max(1L, manifestEntry.getSize())), StandardCharsets.UTF_8));
        } catch (Exception e) {
            throw new IOException("Invalid backup manifest", e);
        }
        if (m.isShared() && (m.schemaVersion() < 1 || m.schemaVersion() > LeviBackupFormat.SCHEMA_VERSION)) {
            throw new IOException("Unsupported backup version");
        }
        if (!m.isShared() && !m.isLegacy()) throw new IOException("Unknown backup format");
        return m;
    }

    /** Whether a world or pack of the backup came from the shared folder of this platform. */
    private static boolean hasSharedOrigin(LeviBackupFormat.Manifest shared) {
        JsonObject own = shared.ownPlatform(PackageService.rid());
        JsonObject origins = own != null && own.get("origins") instanceof JsonObject ? own.getAsJsonObject("origins") : null;
        if (origins == null) return false;
        for (String k : origins.keySet()) {
            if (origins.get(k).isJsonPrimitive() && origins.get(k).getAsString().startsWith(LeviBackupFormat.SHARED + "/")) return true;
        }
        return false;
    }

    /**
     * Where the entries of a backup go: the platform data of the earlier format ({@code shared} null) or of this
     * platform in a .levibackup into the instance folder, the shared folder and the runtime libraries; the worlds and
     * packs of a .levibackup through {@code portable}.
     */
    private RestoreTargetResolver resolver(LeviBackupFormat.Manifest shared, File profile, File sharedRoot, File runtime,
                                           boolean installedProfile, Portable portable) {
        String rid = PackageService.rid();
        return entryName -> {
            String scope, rel;
            if (shared == null) {
                if (entryName.startsWith(PROFILE_PREFIX)) {
                    scope = LeviBackupFormat.PROFILE;
                    rel = entryName.substring(PROFILE_PREFIX.length());
                } else if (entryName.startsWith(SHARED_PREFIX)) {
                    scope = LeviBackupFormat.SHARED;
                    rel = entryName.substring(SHARED_PREFIX.length());
                } else if (entryName.startsWith(RUNTIME_LIBS_PREFIX)) {
                    scope = LeviBackupFormat.RUNTIME_LIBS;
                    rel = entryName.substring(RUNTIME_LIBS_PREFIX.length());
                } else {
                    return null;
                }
            } else {
                String[] p = LeviBackupFormat.platformEntry(entryName, rid);
                if (p == null) return portable == null ? null : portable.resolve(entryName);
                scope = p[0];
                rel = p[1];
            }
            if (rel.isEmpty()) return null;
            switch (scope) {
                case LeviBackupFormat.PROFILE:
                    return installedProfile && shouldSkipInstalledProfileEntry(rel) ? null : new RestoreTarget(profile, rel);
                case LeviBackupFormat.SHARED:
                    return new RestoreTarget(sharedRoot, rel);
                case LeviBackupFormat.RUNTIME_LIBS:
                    return new RestoreTarget(runtime, rel);
                default:
                    return null;
            }
        };
    }

    /**
     * Where the worlds and packs of a .levibackup go: back where they came from on this platform (the origins of its
     * record), else into {@code gameData}, a world under a new folder name when its folder is taken.
     */
    private final class Portable {
        private final LeviBackupFormat.Manifest manifest;
        private final File profile, sharedRoot, gameData;
        private final Map<String, File> placed = new HashMap<>();

        Portable(LeviBackupFormat.Manifest manifest, File profile, File sharedRoot, File gameData) {
            this.manifest = manifest;
            this.profile = profile;
            this.sharedRoot = sharedRoot;
            this.gameData = gameData;
        }

        RestoreTarget resolve(String entryName) throws IOException {
            String[] e = LeviBackupFormat.portableEntry(entryName);
            if (e == null || e[1].isEmpty()) return null;
            File dir = placed.get(e[0]);
            if (dir == null) placed.put(e[0], dir = destination(e[0]));
            return new RestoreTarget(dir, e[1]);
        }

        private File destination(String key) throws IOException {
            String origin = manifest.origin(PackageService.rid(), key);
            if (origin != null && isSafeZipEntryName(origin)) {
                int slash = origin.indexOf('/');
                String scope = slash < 0 ? "" : origin.substring(0, slash);
                File root = LeviBackupFormat.PROFILE.equals(scope) ? profile : LeviBackupFormat.SHARED.equals(scope) ? sharedRoot : null;
                if (root != null) return resolveTargetFile(root, origin.substring(slash + 1));
            }
            String[] parts = key.split("/");
            if (parts[0].equals(LeviBackupFormat.WORLDS)) {
                File worlds = new File(gameData, "minecraftWorlds");
                String name = parts[1];
                File dir = new File(worlds, name);
                for (int i = 0; dir.exists(); i++) dir = new File(worlds, name + "_restored" + (i == 0 ? "" : "_" + i));
                return resolveTargetFile(worlds, dir.getName());
            }
            return resolveTargetFile(new File(gameData, LeviBackupFormat.packFolder(parts[1])), parts[2]);
        }
    }

    /**
     * Restores a .levibackup. Made on this platform, it restores the instance as the earlier format did (a new
     * instance, or the data of the installed game); made on another one, its worlds and packs go into the selected
     * instance. Then its packages are installed again and the configuration files of their mods put back.
     */
    private String restoreShared(ZipFile zipFile, LeviBackupFormat.Manifest shared, RestoreCallback callback,
                                 List<String> warnings) throws IOException {
        JsonObject own = shared.ownPlatform(PackageService.rid());
        BackupManifest instance = null;
        if (own != null && own.get("instance") instanceof JsonObject) {
            instance = GSON.fromJson(own.get("instance"), BackupManifest.class);
            if (instance != null && TextUtils.isEmpty(instance.profileId) && TextUtils.isEmpty(instance.directoryName)) instance = null;
        }
        VersionManager versions = VersionManager.get(context);
        String restoredName;
        GameVersion target = null;
        if (instance != null) {
            restoredName = instance.installed
                    ? restoreInstalledData(zipFile, instance, shared, callback)
                    : restoreCustomInstance(zipFile, instance, shared, callback);
            versions.loadAllVersions();
            for (GameVersion v : instance.installed ? versions.getInstalledVersions() : versions.getCustomVersions()) {
                if (instance.installed || restoredName.equals(v.directoryName)) {
                    target = v;
                    break;
                }
            }
        } else {
            target = versions.getSelectedVersion();
            if (target == null) throw new IOException(context.getString(org.levimc.launcher.R.string.not_found_version));
            File profile = getProfileRoot(target);
            File gameData = InstanceContent.gameDataDir(context, target);
            if (gameData == null) throw new IOException("The selected instance has no game data folder");
            try (PackageService.Held ignored = lockPackages(profile)) {
                Portable portable = new Portable(shared, profile, LauncherStorage.getSharedRoot(context), gameData);
                extractBackupEntries(zipFile, callback, portable::resolve);
            }
            restoredName = firstNonEmpty(target.displayName, target.directoryName, "instance");
        }
        if (target == null) {
            warnings.add("The restored instance is not found, so its packages are not installed again");
            return restoredName;
        }
        reinstallPackages(zipFile, target, warnings);
        restoreModConfigs(zipFile, target, warnings);
        return restoredName;
    }

    /** Installs the packages of packages.json into the instance; a failure is a warning. */
    private void reinstallPackages(ZipFile zipFile, GameVersion target, List<String> warnings) throws IOException {
        ZipEntry entry = findEntry(zipFile, LeviBackupFormat.PACKAGES);
        if (entry == null || entry.isDirectory()) return;
        String json;
        try (InputStream input = zipFile.getInputStream(entry)) {
            json = new String(readAllBytes(input, Math.max(1L, entry.getSize())), StandardCharsets.UTF_8);
        }
        Listener listener = new Listener() {
            @Override
            public void log(Level level, String message) {
                if (level == Level.WARN || level == Level.ERROR) Log.w(TAG, message);
            }

            @Override
            public void progress(String id, Stage stage, String pkg, long current, long total, boolean bytes) {
            }
        };
        for (LeviBackupFormat.Pkg p : LeviBackupFormat.parsePackages(json)) {
            String code = PackageService.get().installSource(new Cancel(), listener, target, p.source());
            if (!code.isEmpty()) warnings.add(p.source() + ": " + code);
        }
    }

    /** Puts the configuration files of config/mcmod/ into the mod folders the packages installed again. */
    private void restoreModConfigs(ZipFile zipFile, GameVersion target, List<String> warnings) throws IOException {
        File mods = new File(PackageService.get().workspaceDir(target), LauncherStorage.PROFILE_MODS_DIR);
        Set<String> missing = new LinkedHashSet<>();
        Enumeration<? extends ZipEntry> entries = zipFile.entries();
        while (entries.hasMoreElements()) {
            ZipEntry entry = entries.nextElement();
            String[] c = entry.isDirectory() ? null : LeviBackupFormat.configEntry(normalizeZipEntryName(entry.getName()));
            if (c == null) continue;
            File modDir = new File(mods, c[0]);
            if (!modDir.isDirectory() || c[0].contains("..")) {
                missing.add(c[0]);
                continue;
            }
            File file = resolveTargetFile(modDir, c[1]);
            File parent = file.getParentFile();
            if (parent != null && !parent.isDirectory() && !parent.mkdirs()) throw new IOException("Failed to create " + parent);
            try (InputStream input = zipFile.getInputStream(entry); OutputStream output = new FileOutputStream(file)) {
                byte[] buffer = new byte[8192];
                for (int len; (len = input.read(buffer)) != -1; ) output.write(buffer, 0, len);
            }
        }
        for (String m : missing) warnings.add("The configuration of the mod " + m + " is not restored, as the mod is missing");
    }

    // #endregion

    private static class RestoreTarget {
        final File baseDir;
        final String relativePath;

        RestoreTarget(File baseDir, String relativePath) {
            this.baseDir = baseDir;
            this.relativePath = relativePath;
        }
    }
}
