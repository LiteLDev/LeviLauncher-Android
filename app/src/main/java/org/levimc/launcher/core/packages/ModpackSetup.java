package org.levimc.launcher.core.packages;

import android.content.Context;

import org.levimc.launcher.core.play.GameDownloads;
import org.levimc.launcher.core.play.GameRelease;
import org.levimc.launcher.core.versions.GameVersion;
import org.levimc.launcher.core.versions.VersionManager;
import org.levimc.launcher.util.ApkInstaller;
import org.levimc.launcher.util.LauncherStorage;

import java.io.File;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;

/**
 * Makes the new instance a modpack version runs on (InstallPlanner.setupTarget): downloads its game from Google
 * Play, unless it is downloaded already, and imports it as a new instance, as the Download page does. LeviLamina
 * and the modpack are then installed on it as any package is.
 */
public final class ModpackSetup {
    /** The longest directory name of an instance (ApkVersionConfirmDialog). */
    static final int MAX_DIR_NAME = 40;

    private static final Object INSTANCE_IMPORT_LOCK = new Object();

    public enum Stage { DOWNLOAD, IMPORT }

    public interface Progress {
        /** percent is 0..100 within the stage. Called on any thread. */
        void onProgress(Stage stage, int percent);
    }

    /** Why the instance could not be made: a message for the user, or null when cancelled. */
    public static final class Failure extends Exception {
        public final boolean cancelled;

        Failure(String message, boolean cancelled) {
            super(message);
            this.cancelled = cancelled;
        }
    }

    private ModpackSetup() {
    }

    /**
     * A directory name for the new instance of a modpack on a game: "&lt;name&gt;_&lt;game&gt;", with only the
     * characters an instance's directory may have ([a-zA-Z0-9._]), at most 40 long, and "_2", "_3", … appended
     * while taken says it is taken.
     */
    public static String dirName(String packageName, String game, Predicate<String> taken) {
        String g = clean(game);
        String n = clean(packageName);
        if (n.isEmpty()) n = "modpack";
        String base = g.isEmpty() ? n : n + "_" + g;
        if (base.length() > MAX_DIR_NAME) {
            int keep = Math.max(1, MAX_DIR_NAME - g.length() - 1);
            base = g.isEmpty() || keep >= n.length() ? base.substring(0, MAX_DIR_NAME)
                    : n.substring(0, keep) + "_" + g;
            if (base.length() > MAX_DIR_NAME) base = base.substring(0, MAX_DIR_NAME);
        }
        String name = base;
        for (int i = 2; taken.test(name); i++) {
            String suffix = "_" + i;
            name = base.substring(0, Math.min(base.length(), MAX_DIR_NAME - suffix.length())) + suffix;
        }
        return name;
    }

    private static String clean(String s) {
        String out = (s == null ? "" : s.trim()).replaceAll("[^a-zA-Z0-9._]+", "_");
        return out.replaceAll("^_+|_+$", "");
    }

    /** Whether the user is signed in to Google Play, which downloading a game needs. */
    public static boolean canDownload(Context context) {
        return org.levimc.launcher.core.play.PlayClient.isSignedIn(context);
    }

    public static List<GameRelease> availableGames(Context context, List<GameRelease> catalog) {
        Map<Long, GameRelease> games = new LinkedHashMap<>();
        for (GameRelease release : catalog) games.put(release.versionCode, release);
        for (GameRelease release : GameDownloads.get(context).knownReleases()) games.put(release.versionCode, release);
        return new ArrayList<>(games.values());
    }

    public static boolean needsDownload(Context context, GameRelease release) {
        return GameDownloads.get(context).downloaded(release.versionCode) == null;
    }

    /**
     * Downloads game (unless downloaded already) and imports it as a new instance; blocks, so it runs on a
     * background thread. cancel is polled; the download is cancelled with it.
     */
    public static GameVersion prepare(Context context, GameRelease game, String name, Progress progress,
                                      java.util.function.BooleanSupplier cancel) throws Failure, InterruptedException {
        Context app = context.getApplicationContext();
        GameDownloads downloads = GameDownloads.get(app);
        if (downloads.downloaded(game.versionCode) == null) {
            download(downloads, game, progress, cancel);
        }
        List<File> files = downloads.downloadedFiles(game.versionCode);
        if (files.isEmpty()) throw new Failure("The download of Minecraft " + game.versionName + " is missing.", false);
        if (cancel.getAsBoolean()) throw new Failure(null, true);
        File root = LauncherStorage.getMinecraftRoot(app);
        String dirName;
        synchronized (INSTANCE_IMPORT_LOCK) {
            if (cancel.getAsBoolean()) throw new Failure(null, true);
            dirName = dirName(name, game.versionName, n -> new File(root, n).exists());
            importFiles(app, files, dirName, progress);
        }
        // The lists of VersionManager are read on the main thread: they are reloaded there too.
        String dir = LauncherStorage.getVersionDir(app, dirName).getAbsolutePath();
        AtomicReference<GameVersion> found = new AtomicReference<>();
        CountDownLatch loaded = new CountDownLatch(1);
        new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
            try {
                VersionManager versions = VersionManager.get(app);
                versions.loadAllVersions();
                for (GameVersion v : versions.getCustomVersions()) {
                    if (v.versionDir != null && v.versionDir.getAbsolutePath().equals(dir)) {
                        found.set(v);
                        versions.selectVersion(v);
                    }
                }
            } finally {
                loaded.countDown();
            }
        });
        loaded.await();
        if (found.get() != null) return found.get();
        throw new Failure("The new instance " + dirName + " was not found after the import.", false);
    }

    private static void download(GameDownloads downloads, GameRelease game, Progress progress,
                                 java.util.function.BooleanSupplier cancel) throws Failure, InterruptedException {
        CountDownLatch done = new CountDownLatch(1);
        AtomicReference<GameDownloads.Task> last = new AtomicReference<>();
        GameDownloads.Listener listener = task -> {
            if (task.versionCode != game.versionCode) return;
            last.set(task);
            progress.onProgress(Stage.DOWNLOAD, task.percent());
            if (!task.isActive()) done.countDown();
        };
        downloads.addListener(listener);
        try {
            GameDownloads.Task task = downloads.start(game.versionCode, game.versionName);
            last.set(task);
            while (task.isActive() && !done.await(250, java.util.concurrent.TimeUnit.MILLISECONDS)) {
                if (cancel.getAsBoolean()) {
                    downloads.cancel(game.versionCode);
                    throw new Failure(null, true);
                }
            }
            GameDownloads.Task end = last.get();
            if (end.state == GameDownloads.State.CANCELLED) throw new Failure(null, true);
            if (end.state != GameDownloads.State.DONE) {
                String why = end.error == null || end.error.isEmpty() ? String.valueOf(end.errorKind) : end.error;
                throw new Failure(String.format(Locale.ROOT, "Downloading Minecraft %s failed: %s", game.versionName, why),
                        false);
            }
        } finally {
            downloads.removeListener(listener);
        }
    }

    private static void importFiles(Context app, List<File> files, String dirName, Progress progress)
            throws Failure, InterruptedException {
        CountDownLatch done = new CountDownLatch(1);
        AtomicReference<String> error = new AtomicReference<>();
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            new ApkInstaller(app, executor, new ApkInstaller.InstallCallback() {
                @Override
                public void onProgress(int percent) {
                    progress.onProgress(Stage.IMPORT, percent);
                }

                @Override
                public void onSuccess(String versionName) {
                    done.countDown();
                }

                @Override
                public void onError(String errorMessage) {
                    error.set(errorMessage == null ? "unknown error" : errorMessage);
                    done.countDown();
                }
            }).installFiles(files, dirName);
            done.await();
        } finally {
            executor.shutdown();
        }
        if (error.get() != null) throw new Failure("Importing the game failed: " + error.get(), false);
    }
}
