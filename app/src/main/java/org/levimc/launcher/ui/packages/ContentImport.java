package org.levimc.launcher.ui.packages;

import android.app.Activity;
import android.content.Context;
import android.net.Uri;

import androidx.annotation.Nullable;

import org.levimc.launcher.core.packages.ContentPackages;
import org.levimc.launcher.core.packages.LocalSources;
import org.levimc.launcher.core.packages.PackageService;
import org.levimc.launcher.core.versions.GameVersion;

import java.io.File;
import java.util.concurrent.Callable;

/**
 * Imports a picked file or folder into an instance through the package engine: a LeviMC package as it is, a mod,
 * world, addon or pack as its content package ({@link ContentPackages}), so that it is listed, exported and
 * uninstalled like any package.
 */
public final class ContentImport {
    private ContentImport() {
    }

    /** Installs the picked document {@code uri} (named {@code fileName}, or by its provider when null) into {@code v}. */
    public static void installFile(Activity a, GameVersion v, Uri uri, @Nullable String fileName, @Nullable PackageActions.Done done) {
        Context app = a.getApplicationContext();
        Callable<String> name = () -> fileName != null ? fileName : LocalSources.Saf.displayName(app, uri, "content.zip");
        PackageActions.installSource(a, v, name, () -> {
            String n = name.call();
            File copy = LocalSources.Saf.importDocument(app, uri);
            return ContentPackages.land(PackageService.get().dataDir(), copy, n, PackageService.rid()).source;
        }, done);
    }

    /** Installs the picked folder {@code treeUri} into {@code v}. */
    public static void installFolder(Activity a, GameVersion v, Uri treeUri, @Nullable PackageActions.Done done) {
        Context app = a.getApplicationContext();
        Callable<String> name = () -> InstalledFragment.folderLabel(treeUri);
        PackageActions.installSource(a, v, name, () -> {
            File copy = LocalSources.Saf.importTree(app, treeUri);
            return ContentPackages.land(PackageService.get().dataDir(), copy, copy.getName(), PackageService.rid()).source;
        }, done);
    }

    /** Installs the content package of what {@code prepare} gives (a source already landed) into {@code v}. */
    public static void installPrepared(Activity a, GameVersion v, String label, Callable<String> prepare,
                                       @Nullable PackageActions.Done done) {
        PackageActions.installSource(a, v, label, prepare, done);
    }
}
