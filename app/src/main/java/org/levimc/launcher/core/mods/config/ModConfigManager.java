package org.levimc.launcher.core.mods.config;

import android.content.Context;

import java.io.File;
import java.util.List;

import okhttp3.OkHttpClient;

/** What the launcher needs of the configuration files of a mod: which there are, and a service to edit them. */
public final class ModConfigManager {
    public static final String CONFIG_DIR_NAME = ConfigFiles.CONFIG_DIR_NAME;

    private static volatile OkHttpClient client;

    private ModConfigManager() {
    }

    /** The configuration files of a mod directory, as relative paths. */
    public static List<String> listFiles(File modRoot) {
        return ConfigFiles.list(modRoot);
    }

    public static boolean hasEditableConfig(File modRoot) {
        return !listFiles(modRoot).isEmpty();
    }

    /** A service for the mod directory; https schemas are fetched and cached below the cache directory. */
    public static ModConfigService open(Context context, File modRoot) {
        OkHttpClient c = client;
        if (c == null) client = c = new OkHttpClient();
        return new ModConfigService(new SchemaSource(modRoot, SchemaFetch.https(c), new File(context.getCacheDir(), "schemas")));
    }
}
