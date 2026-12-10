package org.levimc.launcher.core.packages;

import android.content.Context;
import android.content.SharedPreferences;

import org.levimc.launcher.core.packages.engine.BedrockLayout;
import org.levimc.launcher.core.versions.GameVersion;
import org.levimc.launcher.core.versions.VersionManager;
import org.levimc.launcher.settings.FeatureSettings;
import org.levimc.launcher.util.LauncherStorage;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/**
 * Where an instance keeps its worlds and packs: the {@code games/com.mojang} the Content page shows for it. Only an
 * instance with version isolation keeps them inside its folder, the package workspace, where packages and modpacks
 * can install them.
 */
public final class InstanceContent {
    static final String NOT_ISOLATED = "this instance cannot hold, as its worlds and packs are shared with other"
            + " instances; turn on version isolation for it";

    private InstanceContent() {
    }

    /** The games/com.mojang of an instance with version isolation, in the storage the Content page uses; else null. */
    public static File gameDataDir(Context context, GameVersion version) {
        if (context == null || version == null || !version.versionIsolation || version.versionDir == null) return null;
        SharedPreferences prefs = context.getSharedPreferences("content_management", Context.MODE_PRIVATE);
        FeatureSettings.StorageType type;
        try {
            type = FeatureSettings.StorageType.valueOf(prefs.getString("storage_type", "INTERNAL"));
        } catch (IllegalArgumentException e) {
            type = FeatureSettings.StorageType.INTERNAL;
        }
        type = LauncherStorage.normalizeContentStorageType(type, true);
        return LauncherStorage.getContentGameDataDir(context, version.getStorageProfileId(), type);
    }

    /** The Bedrock layout of the instance whose workspace is {@code workspace}: {@code version} ({@link #versionAt}), or null. */
    public static BedrockLayout layout(Context context, File workspace, GameVersion version) {
        File data = gameDataDir(context, version);
        String rel = data == null ? null : ModpackExport.relative(workspace.getAbsoluteFile(), data.getAbsoluteFile());
        return rel == null ? BedrockLayout.unavailable(NOT_ISOLATED) : BedrockLayout.gameData(rel);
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
