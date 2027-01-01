package org.levimc.launcher.settings;

import android.content.Context;

public class FeatureSettings {
    private static volatile FeatureSettings INSTANCE;
    private static Context appContext;
    private boolean versionIsolationEnabled = false;
    private boolean launcherManagedMcLoginEnabled = false;
    private boolean logcatOverlayEnabled = false;
    private boolean foregroundServiceEnabled = false;
    private boolean lowerTouchLatencyEnabled = false;
    private Boolean crashUploadEnabled = true;
    private boolean discordRichPresenceEnabled = true;
    /** Package mirror mode: "on" or "off"; null means auto (region detection). */
    private String pkgMirrorMode;
    /** The GitHub proxy of packages; null means none is set. */
    private String pkgGithubProxy;
    /** Whether packages' hook scripts run; null means true. */
    private Boolean pkgRunScripts = true;

    public enum StorageType {
        INTERNAL,
        EXTERNAL,
        VERSION_ISOLATION,
        VERSION_ISOLATION_INTERNAL,
        VERSION_ISOLATION_EXTERNAL
    }

    public static void init(Context context) {
        appContext = context.getApplicationContext();
    }

    public static FeatureSettings getInstance() {
        if (INSTANCE == null) {
            synchronized (FeatureSettings.class) {
                if (INSTANCE == null) {
                    INSTANCE = SettingsStorage.load(appContext);
                    if (INSTANCE == null) {
                        INSTANCE = new FeatureSettings();
                    }
                }
            }
        }
        return INSTANCE;
    }

    public boolean isVersionIsolationEnabled() { return versionIsolationEnabled; }
    public void setVersionIsolationEnabled(boolean enabled) { this.versionIsolationEnabled = enabled; autoSave(); }

    public boolean isLauncherManagedMcLoginEnabled() { return launcherManagedMcLoginEnabled; }
    public void setLauncherManagedMcLoginEnabled(boolean enabled) { this.launcherManagedMcLoginEnabled = enabled; autoSave(); }

    public boolean isLogcatOverlayEnabled() { return logcatOverlayEnabled; }
    public void setLogcatOverlayEnabled(boolean enabled) { this.logcatOverlayEnabled = enabled; autoSave(); }

    public boolean isForegroundServiceEnabled() { return foregroundServiceEnabled; }
    public void setForegroundServiceEnabled(boolean enabled) { this.foregroundServiceEnabled = enabled; autoSave(); }

    public boolean isLowerTouchLatencyEnabled() { return lowerTouchLatencyEnabled; }
    public void setLowerTouchLatencyEnabled(boolean enabled) { this.lowerTouchLatencyEnabled = enabled; autoSave(); }

    public boolean isCrashUploadEnabled() { return crashUploadEnabled == null || crashUploadEnabled; }
    public void setCrashUploadEnabled(boolean enabled) { this.crashUploadEnabled = enabled; autoSave(); }

    public boolean isDiscordRichPresenceEnabled() { return discordRichPresenceEnabled; }
    public void setDiscordRichPresenceEnabled(boolean enabled) { this.discordRichPresenceEnabled = enabled; autoSave(); }

    public String getPkgMirrorMode() { return pkgMirrorMode; }
    public void setPkgMirrorMode(String mode) { this.pkgMirrorMode = mode; autoSave(); }

    public String getPkgGithubProxy() { return pkgGithubProxy; }

    /** Sets the GitHub proxy of packages; false, leaving it unchanged, when it could not be saved. */
    public synchronized boolean setPkgGithubProxy(String proxy) {
        String old = pkgGithubProxy;
        pkgGithubProxy = proxy;
        if (appContext == null || SettingsStorage.saveNow(appContext, this)) return true;
        pkgGithubProxy = old;
        return false;
    }

    public boolean isPkgRunScripts() { return pkgRunScripts == null || pkgRunScripts; }
    public void setPkgRunScripts(boolean enabled) { this.pkgRunScripts = enabled; autoSave(); }

    private void autoSave() {
        if (appContext != null) {
            SettingsStorage.save(appContext, this);
        }
    }
}
