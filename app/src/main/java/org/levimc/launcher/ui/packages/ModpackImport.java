package org.levimc.launcher.ui.packages;

import android.app.Activity;
import android.content.Context;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;

import org.levimc.launcher.R;
import org.levimc.launcher.core.packages.CatalogModels;
import org.levimc.launcher.core.packages.InstallPlanner;
import org.levimc.launcher.core.packages.LeviLamina;
import org.levimc.launcher.core.packages.LocalSources;
import org.levimc.launcher.core.packages.ModpackExport;
import org.levimc.launcher.core.packages.ModpackSetup;
import org.levimc.launcher.core.packages.PackageService;
import org.levimc.launcher.core.packages.engine.PackageEngine;
import org.levimc.launcher.core.packages.engine.PackageException;
import org.levimc.launcher.core.play.GameRelease;
import org.levimc.launcher.core.play.VersionCatalog;
import org.levimc.launcher.core.versions.GameVersion;
import org.levimc.launcher.ui.dialogs.CustomAlertDialog;
import org.levimc.launcher.ui.dialogs.InstallProgressDialog;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Imports a package file, such as a modpack exported by a launcher (LiteLDev/LeviLauncher#311). A modpack (with
 * "@modpack") is set up as lip sets up a pack: a new instance of the game it runs on (its game dependency
 * github.com/LiteLDev/minecraft, else its LeviLamina), LeviLamina when it depends on it, then the package.
 * Any other package is installed into an instance the user picks. A {@code .mcmodpack} file must be a modpack.
 */
public final class ModpackImport {
    private ModpackImport() {
    }

    /** Whether the ZIP archive at uri is a package: it has {@code lip.toml} at its root. */
    public static boolean isPackage(Context context, Uri uri) {
        try (InputStream in = context.getContentResolver().openInputStream(uri);
             ZipInputStream zip = in == null ? null : new ZipInputStream(in)) {
            if (zip == null) return false;
            for (ZipEntry e; (e = zip.getNextEntry()) != null; ) {
                if (e.getName().equals("lip.toml")) return true;
            }
        } catch (IOException | RuntimeException e) {
            return false;
        }
        return false;
    }

    /** What reading the file found. */
    private static final class Read {
        File file;
        PackageEngine.PackageInfo info;
        InstallPlanner.SetupTarget target;
        List<String> llRanges = new ArrayList<>();
        /** The ranges of its game dependency (the client game). */
        List<String> gameRanges = new ArrayList<>();
        final List<GameVersion> compatibleInstances = new ArrayList<>();
        String error;
    }

    /**
     * Reads the package at uri, then asks how to import it. When {@code fileName} has the modpack extension, a file
     * must have a client entry marked with "@modpack" and a compatible Minecraft or LeviLamina dependency.
     */
    public static void start(Activity a, Uri uri, String fileName) {
        if (a.isFinishing() || a.isDestroyed()) return;
        InstallProgressDialog progress = new InstallProgressDialog(a);
        progress.setTitleText(a.getString(R.string.pkg_modpack_import_title));
        progress.setStatusText(a.getString(R.string.pkg_modpack_import_reading));
        progress.setProgress(0);
        progress.show();
        Context app = a.getApplicationContext();
        Handler ui = new Handler(Looper.getMainLooper());
        List<GameVersion> instances = PackagesActivity.Instances.all(a);
        PackageService.EXECUTOR.execute(() -> {
            Read r = read(app, uri, ModpackExport.isModpackFile(fileName) ? fileName : null, isPackageFile(fileName),
                    instances);
            ui.post(() -> {
                progress.dismiss();
                if (a.isFinishing() || a.isDestroyed()) return;
                if (r.error != null) {
                    new CustomAlertDialog(a)
                            .setTitleText(a.getString(R.string.pkg_modpack_import_title))
                            .setMessage(a.getString(R.string.pkg_modpack_import_failed, r.error))
                            .setPositiveButton(a.getString(R.string.confirm), null)
                            .show();
                    return;
                }
                if (r.info.modpack && r.target == null) chooseInstance(a, r, r.compatibleInstances);
                else if (r.info.modpack) confirmModpack(a, r);
                else chooseInstance(a, r);
            });
        });
    }

    /** Whether a file name is of a package file on its own (a lip.toml, any name ending in ".toml"). */
    static boolean isPackageFile(String fileName) {
        return fileName != null && fileName.trim().toLowerCase(java.util.Locale.ROOT).endsWith(".toml");
    }

    /**
     * Reads the package at uri; {@code modpackFile} is the name of a .mcmodpack, which must be a modpack, or null;
     * {@code packageFile} reads it as a package file on its own (a lip.toml), the package of a folder with only it.
     */
    private static Read read(Context app, Uri uri, String modpackFile, boolean packageFile, List<GameVersion> instances) {
        Read r = new Read();
        try {
            r.file = packageFile ? importPackageFile(app, uri) : LocalSources.Saf.importDocument(app, uri);
            r.info = PackageEngine.readPackage(r.file, PackageService.rid());
        } catch (IOException | PackageException | RuntimeException e) {
            r.error = String.valueOf(e.getMessage());
            return r;
        }
        if (!r.info.hasEntry) {
            r.error = app.getString(R.string.pkg_modpack_import_no_entry, PackageService.rid());
            return r;
        }
        CatalogModels.PackageFile deps = CatalogModels.PackageFile.of(r.info.version, r.info.deps);
        r.llRanges.addAll(deps.llRanges);
        r.gameRanges.addAll(deps.gameRanges);
        if (modpackFile != null && !r.info.modpack) {
            r.error = app.getString(R.string.pkg_not_a_modpack, modpackFile);
            return r;
        }
        if (!r.info.modpack) return r;
        // The game is set up from the game dependency, or from what LeviLamina runs on; one of them is enough.
        if (r.gameRanges.isEmpty() && r.llRanges.isEmpty()) {
            r.error = app.getString(R.string.pkg_modpack_import_no_game_dependency);
            return r;
        }
        LeviLamina.Db db = null;
        if (!r.llRanges.isEmpty()) {
            try {
                db = LeviLamina.DbClient.get().load(new org.levimc.launcher.core.packages.engine.Cancel(), false).db;
            } catch (PackageService.Failure | RuntimeException e) {
                PackageService.warn("modpack import: LeviLamina database unavailable: " + e.getMessage());
            }
        }
        for (GameVersion instance : instances) {
            if (!CatalogModels.Versions.gameCompatible(instance.versionCode, r.gameRanges)) continue;
            if (r.llRanges.isEmpty()) {
                r.compatibleInstances.add(instance);
                continue;
            }
            CatalogModels.InstallState loader = PackageService.get().installState(instance, PackageService.LEVILAMINA_PACKAGE_ID);
            if (loader.installed && CatalogModels.Versions.compatible(loader.installedVersion, r.llRanges)) {
                r.compatibleInstances.add(instance);
            }
        }

        VersionCatalog versions = new VersionCatalog(app);
        List<GameRelease> releases = ModpackSetup.availableGames(app, versions.cached());
        r.target = InstallPlanner.setupTarget(r.llRanges, r.gameRanges, db, releases);
        if (r.target != null || !r.compatibleInstances.isEmpty()) return r;
        try {
            releases = ModpackSetup.availableGames(app, versions.refresh());
            r.target = InstallPlanner.setupTarget(r.llRanges, r.gameRanges, db, releases);
        } catch (IOException e) {
            PackageService.warn("modpack import: could not refresh Minecraft releases", e);
        } finally {
            versions.close();
        }
        if (r.target != null) return r;
        String ll = String.join(" ", r.llRanges), game = String.join(" || ", r.gameRanges);
        if (r.gameRanges.isEmpty()) r.error = app.getString(R.string.pkg_modpack_import_no_game, ll);
        else if (r.llRanges.isEmpty()) r.error = app.getString(R.string.pkg_modpack_import_no_game_release, game);
        else r.error = app.getString(R.string.pkg_modpack_import_no_release_loader, game, ll);
        return r;
    }

    /** Copies a package file into the local store as the lip.toml of a folder of its own; returns the folder. */
    private static File importPackageFile(Context app, Uri uri) throws IOException {
        File tmp = new File(LocalSources.localDir(PackageService.get().dataDir()), ".tmp-" + java.util.UUID.randomUUID());
        File dir = new File(tmp, "package");
        if (!dir.mkdirs()) throw new IOException("cannot create " + dir);
        try {
            try (InputStream in = app.getContentResolver().openInputStream(uri)) {
                if (in == null) throw new IOException("cannot open " + uri);
                java.nio.file.Files.copy(in, new File(dir, "lip.toml").toPath());
            }
            return LocalSources.importDirectory(PackageService.get().dataDir(), LocalSources.fileNode(dir));
        } finally {
            org.levimc.launcher.core.packages.engine.Config.delete(tmp);
        }
    }

    private static String title(PackageEngine.PackageInfo info) {
        String name = info.name == null || info.name.trim().isEmpty() ? info.id : info.name.trim();
        return name + " " + info.version;
    }

    private static void confirmModpack(Activity a, Read r) {
        InstallPlanner.SetupTarget t = r.target;
        String body = t.needsLoader()
                ? a.getString(R.string.pkg_modpack_import_modpack_body, title(r.info), t.game.versionName, t.loaderVersion)
                : a.getString(R.string.pkg_modpack_import_modpack_body_game, title(r.info), t.game.versionName);
        if (ModpackSetup.needsDownload(a, t.game) && !ModpackSetup.canDownload(a)) {
            body += "\n\n" + a.getString(R.string.pkg_notice_new_instance_sign_in);
        }
        String name = r.info.name == null || r.info.name.trim().isEmpty() ? r.info.id.substring(r.info.id.lastIndexOf('/') + 1) : r.info.name;
        String path = r.file.getAbsolutePath();
        CustomAlertDialog dialog = new CustomAlertDialog(a)
                .setTitleText(a.getString(R.string.pkg_modpack_import_title))
                .setMessage(body)
                .setPositiveButton(a.getString(R.string.pkg_modpack_import_create), v -> ModpackFlow.newInstance(a, t, name,
                        (tools, target) -> {
                            tools.addLog(TaskSession.LogLevel.INFO, a.getString(R.string.pkg_log_install, title(r.info)));
                            return PackageService.get().installSource(tools.cancel(), tools.listener(), target, path);
                        }))
                .setNegativeButton(a.getString(R.string.dialog_negative_cancel), null);
        if (!r.compatibleInstances.isEmpty()) {
            dialog.setNeutralButton(a.getString(R.string.pkg_modpack_import_existing),
                    v -> chooseInstance(a, r, r.compatibleInstances));
        }
        dialog.show();
    }

    private static void chooseInstance(Activity a, Read r) {
        chooseInstance(a, r, PackagesActivity.Instances.all(a));
    }

    private static void chooseInstance(Activity a, Read r, List<GameVersion> all) {
        if (all.isEmpty()) {
            new CustomAlertDialog(a)
                    .setTitleText(a.getString(R.string.pkg_modpack_import_title))
                    .setMessage(a.getString(R.string.pkg_modpack_import_no_instance))
                    .setPositiveButton(a.getString(R.string.confirm), null)
                    .show();
            return;
        }
        String[] names = new String[all.size()];
        for (int i = 0; i < all.size(); i++) names[i] = PackagesActivity.Instances.displayName(all.get(i));
        String path = r.file.getAbsolutePath();
        new CustomAlertDialog(a)
                .setTitleText(a.getString(R.string.pkg_modpack_import_choose_title, title(r.info)))
                .setItems(names, (d, which) -> PackageActions.installSource(a, all.get(which), title(r.info), () -> path, null))
                .setNegativeButton(a.getString(R.string.dialog_negative_cancel), null)
                .show();
    }
}
