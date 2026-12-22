package org.levimc.launcher.ui.packages;

import android.app.Activity;
import android.content.Context;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;

import org.levimc.launcher.R;
import org.levimc.launcher.core.packages.InstallPlanner;
import org.levimc.launcher.core.packages.LeviLamina;
import org.levimc.launcher.core.packages.LocalSources;
import org.levimc.launcher.core.packages.ModpackExport;
import org.levimc.launcher.core.packages.PackageService;
import org.levimc.lip.Cancel;
import org.levimc.lip.LipException;
import org.levimc.lip.ids.DependencyKey;
import org.levimc.lip.ids.Ids;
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
import java.util.Locale;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Imports a package file, such as a modpack exported by a launcher (LiteLDev/LeviLauncher#311). A modpack (with
 * "@modpack") is set up as lip sets up a pack: a new instance of the game it runs on, LeviLamina when it depends on it,
 * then the package.
 * Any other package is installed into an instance the user picks.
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
        PackageService.PackageInfo info;
        InstallPlanner.SetupTarget target;
        List<String> llRanges = new ArrayList<>();
        /** The ranges of its game dependency (the client game). */
        List<String> gameRanges = new ArrayList<>();
        String error;
    }

    /** Reads the package at uri, then asks how to import it. */
    public static void start(Activity a, Uri uri) {
        if (a.isFinishing() || a.isDestroyed()) return;
        InstallProgressDialog progress = new InstallProgressDialog(a);
        progress.setTitleText(a.getString(R.string.pkg_modpack_import_title));
        progress.setStatusText(a.getString(R.string.pkg_modpack_import_reading));
        progress.setProgress(0);
        progress.show();
        Context app = a.getApplicationContext();
        Handler ui = new Handler(Looper.getMainLooper());
        PackageService.EXECUTOR.execute(() -> {
            Read r = read(app, uri);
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
                if (r.info.modpack) confirmModpack(a, r);
                else chooseInstance(a, r);
            });
        });
    }

    private static Read read(Context app, Uri uri) {
        Read r = new Read();
        try {
            r.file = LocalSources.Saf.importDocument(app, uri);
            r.info = PackageService.readPackage(r.file, PackageService.rid());
        } catch (IOException | LipException | RuntimeException e) {
            r.error = String.valueOf(e.getMessage());
            return r;
        }
        if (!r.info.hasEntry) {
            r.error = app.getString(R.string.pkg_modpack_import_no_entry, PackageService.rid());
            return r;
        }
        if (!r.info.modpack) return r;
        for (Map.Entry<String, String> d : r.info.deps.entrySet()) {
            String id = d.getKey();
            try {
                DependencyKey dk = Ids.classifyDependency(id, d.getValue());
                if ("virtual".equals(dk.kind()) && (dk.variant() == null || dk.variant().isEmpty())) r.gameRanges.add(d.getValue());
            } catch (LipException ignored) {
            }
            int hash = id.indexOf('#');
            if (hash >= 0) id = id.substring(0, hash);
            if (id.toLowerCase(Locale.ROOT).equals(ModpackExport.LEVILAMINA_ID.toLowerCase(Locale.ROOT))) r.llRanges.add(d.getValue());
        }
        // The game is set up from the game dependency, or from what LeviLamina runs on; one of them is enough.
        if (r.llRanges.isEmpty() && r.gameRanges.isEmpty()) {
            r.error = app.getString(R.string.pkg_modpack_import_no_game_dependency);
            return r;
        }
        LeviLamina.Db db = null;
        if (!r.llRanges.isEmpty()) {
            try {
                db = LeviLamina.DbClient.get().load(new Cancel(), false).db;
            } catch (PackageService.Failure | RuntimeException e) {
                PackageService.warn("modpack import: LeviLamina database unavailable: " + e.getMessage());
            }
        }
        List<GameRelease> releases = new VersionCatalog(app).cached();
        r.target = InstallPlanner.setupTarget(r.llRanges, r.gameRanges, db, releases);
        if (r.target == null) {
            r.error = r.llRanges.isEmpty()
                    ? app.getString(R.string.pkg_modpack_import_no_game_release, String.join(" || ", r.gameRanges))
                    : app.getString(R.string.pkg_modpack_import_no_game, String.join(" ", r.llRanges));
        }
        return r;
    }

    private static String title(PackageService.PackageInfo info) {
        String name = info.name == null || info.name.trim().isEmpty() ? info.id : info.name.trim();
        return name + " " + info.version;
    }

    private static void confirmModpack(Activity a, Read r) {
        InstallPlanner.SetupTarget t = r.target;
        String body = t.needsLoader()
                ? a.getString(R.string.pkg_modpack_import_modpack_body, title(r.info), t.game.versionName, t.loaderVersion)
                : a.getString(R.string.pkg_modpack_import_modpack_body_game, title(r.info), t.game.versionName);
        if (!org.levimc.launcher.core.packages.ModpackSetup.canDownload(a)) {
            body += "\n\n" + a.getString(R.string.pkg_notice_new_instance_sign_in);
        }
        String name = r.info.name == null || r.info.name.trim().isEmpty() ? r.info.id.substring(r.info.id.lastIndexOf('/') + 1) : r.info.name;
        String path = r.file.getAbsolutePath();
        new CustomAlertDialog(a)
                .setTitleText(a.getString(R.string.pkg_modpack_import_title))
                .setMessage(body)
                .setPositiveButton(a.getString(R.string.pkg_modpack_import_create), v -> ModpackFlow.newInstance(a, t, name,
                        (tools, target) -> {
                            tools.addLog(TaskSession.LogLevel.INFO, a.getString(R.string.pkg_log_install, title(r.info)));
                            return PackageService.get().installSource(tools.cancel(), tools.listener(), target, path);
                        }))
                .setNegativeButton(a.getString(R.string.dialog_negative_cancel), null)
                .show();
    }

    private static void chooseInstance(Activity a, Read r) {
        List<GameVersion> all = PackagesActivity.Instances.all(a);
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
