package org.levimc.launcher.core.packages;

import org.levimc.launcher.settings.FeatureSettings;
import org.levimc.lip.Cancel;
import org.levimc.lip.ErrorCodes;
import org.levimc.lip.LipException;
import org.levimc.lip.config.Config;
import org.levimc.lip.host.ConfigProvider;

import java.io.File;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Stores the settings of the lip SDK that the launcher has in {@link FeatureSettings}. The launcher has no settings
 * per instance, so a workspace has no values and cannot be given any.
 */
final class SettingsConfigProvider implements ConfigProvider {
    private final FeatureSettings settings;

    SettingsConfigProvider(FeatureSettings settings) {
        this.settings = settings;
    }

    @Override
    public String get(File workspace, String key, Cancel cancel) {
        return list(workspace, cancel).get(key);
    }

    @Override
    public Map<String, String> list(File workspace, Cancel cancel) {
        Map<String, String> values = new LinkedHashMap<>();
        if (workspace != null) return values;
        String proxy = settings.getPkgGithubProxy();
        if (proxy != null) values.put(Config.GITHUB_PROXY, proxy);
        values.put(Config.RUN_HOOKS, String.valueOf(settings.isPkgRunScripts()));
        return values;
    }

    @Override
    public void set(File workspace, String key, String value, Cancel cancel) throws LipException {
        if (workspace != null) throw refused("The launcher has no settings per instance");
        switch (key) {
            case Config.GITHUB_PROXY:
                // The launcher stores no empty proxy: none set follows the mirror mode instead of going direct.
                if (value.isEmpty()) throw refused("The launcher cannot store an empty " + key);
                save(settings.setPkgGithubProxy(value));
                break;
            case Config.RUN_HOOKS:
                settings.setPkgRunScripts(Boolean.parseBoolean(value));
                break;
            default:
                throw refused("The launcher does not store " + key);
        }
    }

    @Override
    public void delete(File workspace, String key, Cancel cancel) throws LipException {
        if (workspace != null) return;
        if (Config.GITHUB_PROXY.equals(key)) save(settings.setPkgGithubProxy(null));
        else if (Config.RUN_HOOKS.equals(key)) settings.setPkgRunScripts(true);
    }

    private static void save(boolean saved) throws LipException {
        if (!saved) throw refused("The launcher could not save its settings");
    }

    private static LipException refused(String message) {
        return new LipException(ErrorCodes.ERR_PKG_OPERATION_FAILED, message);
    }
}
