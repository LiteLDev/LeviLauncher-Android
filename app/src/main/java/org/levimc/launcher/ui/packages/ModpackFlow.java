package org.levimc.launcher.ui.packages;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;

import org.levimc.launcher.R;
import org.levimc.launcher.core.packages.InstallPlanner;
import org.levimc.launcher.core.packages.LeviLamina;
import org.levimc.launcher.core.packages.ModpackSetup;
import org.levimc.launcher.core.packages.PackageService;
import org.levimc.launcher.core.versions.GameVersion;
import org.levimc.launcher.ui.activities.GameDownloadActivity;
import org.levimc.launcher.ui.dialogs.InstallProgressDialog;
import org.levimc.launcher.util.LauncherStorage;

import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Sets up a modpack as lip does (lip-install(1), "Setting up"): a new instance of the game it runs on (downloaded
 * from Google Play unless it is downloaded already), then LeviLamina (only when the modpack depends on it) and the
 * modpack installed on it. Used for a
 * catalogue modpack (InstallDialog) and for a modpack file imported (ModpackImport).
 */
final class ModpackFlow {
    static final List<String> METHODS = Arrays.asList("Install", "Update");

    private ModpackFlow() {
    }

    /** Installs the modpack on the new instance, in a package task; returns an error code or null. */
    interface InstallStep {
        String install(TaskSession.Tools tools, GameVersion target);
    }

    /**
     * Makes the new instance of target for the modpack named name, then runs LeviLamina's install (when target has a
     * LeviLamina) and step. Without
     * a Google Play sign-in, the user is sent to the Download page.
     */
    static void newInstance(Activity a, InstallPlanner.SetupTarget t, String name, InstallStep step) {
        if (!ModpackSetup.canDownload(a)) {
            Toast.makeText(a, R.string.pkg_new_instance_sign_in_redirect, Toast.LENGTH_LONG).show();
            a.startActivity(new Intent(a, GameDownloadActivity.class));
            return;
        }
        Context app = a.getApplicationContext();
        String dirName = ModpackSetup.dirName(name, t.game.versionName,
                n -> LauncherStorage.getVersionDir(app, n).exists() || LauncherStorage.getProfileMetadataDir(app, n).exists());
        InstallProgressDialog progressDialog = new InstallProgressDialog(a);
        AtomicBoolean cancelled = new AtomicBoolean();
        progressDialog.setTitleText(a.getString(R.string.pkg_new_instance_title, t.game.versionName));
        progressDialog.setStatusText(a.getString(R.string.pkg_new_instance_downloading));
        progressDialog.setCancelable(true);
        progressDialog.setOnCancelListener(d -> cancelled.set(true));
        progressDialog.show();
        Handler ui = new Handler(Looper.getMainLooper());
        new Thread(() -> {
            GameVersion created = null;
            String error = null;
            boolean wasCancelled = false;
            try {
                created = ModpackSetup.prepare(app, t.game, dirName, (stage, percent) -> ui.post(() -> {
                    progressDialog.setStatusText(a.getString(stage == ModpackSetup.Stage.DOWNLOAD
                            ? R.string.pkg_new_instance_downloading : R.string.pkg_new_instance_importing));
                    progressDialog.setProgress(percent);
                }), cancelled::get);
            } catch (ModpackSetup.Failure e) {
                wasCancelled = e.cancelled;
                error = e.getMessage();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                wasCancelled = true;
            } catch (RuntimeException e) {
                PackageService.warn("new instance for a modpack failed", e);
                error = String.valueOf(e.getMessage());
            }
            GameVersion instanceMade = created;
            String why = error;
            boolean stopped = wasCancelled;
            ui.post(() -> {
                progressDialog.dismiss();
                if (a.isFinishing() || a.isDestroyed()) {
                    return;
                }
                if (instanceMade == null) {
                    Toast.makeText(a, stopped ? a.getString(R.string.pkg_err_task_cancelled)
                            : a.getString(R.string.pkg_new_instance_failed, why), Toast.LENGTH_LONG).show();
                    return;
                }
                install(a, instanceMade, t.loaderVersion, step);
            });
        }, "ModpackSetup").start();
    }

    /**
     * Installs LeviLamina loader ("" for none: the modpack does not depend on it) and the modpack on the new instance;
     * the instance stays when that fails.
     */
    private static void install(Activity a, GameVersion target, String loader, InstallStep step) {
        TaskSession.Options options = TaskSession.Options
                .builder(PackagesActivity.Instances.targetName(a, target))
                .title(R.string.pkg_task_title_install)
                .methods(METHODS)
                .build();
        Context app = a.getApplicationContext();
        TaskDialog.start(a, options,
                tools -> {
                    if (!loader.isEmpty()) {
                        tools.addLog(TaskSession.LogLevel.INFO, "LeviLamina@" + loader);
                        String code = LeviLamina.install(tools.cancel(), tools.listener(), target, loader);
                        if (code != null && !code.isEmpty()) {
                            return code;
                        }
                    }
                    return step.install(tools, target);
                },
                (finished, result) -> {
                    Context c = a.isDestroyed() ? app : a;
                    if (result.isSuccess()) {
                        Toast.makeText(c, c.getString(R.string.pkg_new_instance_done,
                                PackagesActivity.Instances.displayName(target)), Toast.LENGTH_LONG).show();
                    } else if (!result.isCancelled()) {
                        Toast.makeText(c, c.getString(R.string.pkg_new_instance_package_failed,
                                PackagesActivity.Instances.displayName(target), PkgUi.ErrorText.describe(c, result)),
                                Toast.LENGTH_LONG).show();
                    }
                });
    }
}
