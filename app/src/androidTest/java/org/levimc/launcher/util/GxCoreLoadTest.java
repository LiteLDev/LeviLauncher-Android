package org.levimc.launcher.util;

import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import androidx.test.ext.junit.runners.AndroidJUnit4;

import org.junit.Test;
import org.junit.runner.RunWith;

/**
 * Checks that the launcher can load its native core.
 *
 * libgxcore.so is a prebuilt that links against libdiscord_partner_sdk.so. On a build
 * without the Discord SDK that library is a stub generated from gxcore's own symbol
 * table, so this test is what tells a working fallback from a build that merely
 * compiles: a missing or mismatched stub fails here, not on a device in the field.
 */
@RunWith(AndroidJUnit4.class)
public class GxCoreLoadTest {

    @Test
    public void gxcoreLoads() {
        try {
            System.loadLibrary("gxcore");
        } catch (Throwable error) {
            fail("libgxcore.so did not load: " + error);
        }
        assertTrue("ensureGxCoreLoaded() returned false", NativeBridgeHelper.ensureGxCoreLoaded());
    }
}
