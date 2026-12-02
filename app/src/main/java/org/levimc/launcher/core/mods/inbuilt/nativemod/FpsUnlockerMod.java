package org.levimc.launcher.core.mods.inbuilt.nativemod;

import android.util.Log;

public final class FpsUnlockerMod {
    private FpsUnlockerMod() {}

    private static boolean available;

    public static synchronized boolean configure(boolean enabled, int targetFps) {
        if (!enabled && !available) return true;
        if (!InbuiltModsNative.loadLibrary()) return false;
        try {
            boolean ok = nativeConfigure(enabled, targetFps);
            if (enabled && ok) available = true;
            return ok;
        } catch (UnsatisfiedLinkError error) {
            Log.w("FpsUnlocker", "Rebuild libinbuiltmods.so with FPS Unlocker support.", error);
            return false;
        }
    }

    private static native boolean nativeConfigure(boolean enabled, int targetFps);
}
