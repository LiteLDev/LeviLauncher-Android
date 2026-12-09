package org.levimc.launcher.core.packages;

import android.content.Context;
import android.content.SharedPreferences;

import org.levimc.launcher.core.packages.engine.BedrockLayout;
import org.levimc.launcher.core.versions.GameVersion;
import org.levimc.launcher.core.versions.VersionManager;
import org.levimc.launcher.settings.FeatureSettings;
import org.levimc.launcher.util.LauncherStorage;

import java.io.File;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Where an instance keeps its worlds and packs: the {@code games/com.mojang} the Content page shows for it. An instance
 * with version isolation keeps them inside its folder, the package workspace; any other shares the games/com.mojang of
 * the launcher with the other instances without isolation. Packages and modpacks install Bedrock content into either.
 */
public final class InstanceContent {
    static final String NO_GAME_DATA = "this instance cannot hold, as where its game keeps its data is not known";

    private InstanceContent() {
    }

    /**
     * The games/com.mojang of an instance in the storage the Content page uses: its own with version isolation, else the
     * shared one; null when the instance is unknown.
     */
    public static File gameDataDir(Context context, GameVersion version) {
        if (context == null || version == null || version.versionDir == null) return null;
        SharedPreferences prefs = context.getSharedPreferences("content_management", Context.MODE_PRIVATE);
        FeatureSettings.StorageType type;
        try {
            type = FeatureSettings.StorageType.valueOf(prefs.getString("storage_type", "INTERNAL"));
        } catch (IllegalArgumentException e) {
            type = FeatureSettings.StorageType.INTERNAL;
        }
        type = LauncherStorage.normalizeContentStorageType(type, version.versionIsolation);
        return LauncherStorage.getContentGameDataDir(context, version.getStorageProfileId(), type);
    }

    /** Whether the worlds and packs of the instance are its own (version isolation), not shared with other instances. */
    public static boolean isolated(GameVersion version) {
        return version != null && version.versionIsolation;
    }

    /** The Bedrock layout of the instance whose workspace is {@code workspace}. */
    public static BedrockLayout layout(Context context, File workspace) {
        return layout(context, workspace, versionAt(context, workspace));
    }

    /** The Bedrock layout of the instance whose workspace is {@code workspace}: {@code version} ({@link #versionAt}), or null. */
    public static BedrockLayout layout(Context context, File workspace, GameVersion version) {
        File data = gameDataDir(context, version);
        String rel = data == null ? null : relativePath(workspace, data);
        return rel == null ? BedrockLayout.unavailable(NO_GAME_DATA) : BedrockLayout.gameData(rel);
    }

    /**
     * The path of {@code f} relative to the workspace {@code root}, '/'-separated: below it, or (the shared
     * games/com.mojang) beside it with leading ".." segments; "" for the root itself, null when there is none.
     */
    public static String relativePath(File root, File f) {
        try {
            Path r = root.getAbsoluteFile().toPath().normalize(), p = f.getAbsoluteFile().toPath().normalize();
            if (r.getRoot() == null || !r.getRoot().equals(p.getRoot())) return null;
            String rel = r.relativize(p).toString().replace(File.separatorChar, '/');
            return rel;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /** The instance whose folder is {@code dir}, or null. */
    static GameVersion versionAt(Context context, File dir) {
        if (context == null || dir == null) return null;
        List<GameVersion> all = new ArrayList<>();
        try {
            VersionManager vm = VersionManager.get(context);
            if (vm.getCustomVersions() != null) all.addAll(vm.getCustomVersions());
            if (vm.getInstalledVersions() != null) all.addAll(vm.getInstalledVersions());
        } catch (RuntimeException e) { // the lists are changed on the main thread
            return null;
        }
        String target = dir.getAbsolutePath();
        for (GameVersion v : all) {
            if (v.versionDir != null && v.versionDir.getAbsolutePath().equals(target)) return v;
        }
        return null;
    }
}
