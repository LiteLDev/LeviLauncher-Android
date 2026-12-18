package org.levimc.launcher.core.minecraft;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.junit.Test;

public class MinecraftLauncherAbiTest {
    @Test
    public void arm64LauncherOnX86_64HostWithArmTranslationUsesArm64() {
        String abi = MinecraftLauncher.resolveRuntimeAbi(
                "/data/app/~~abc==/org.levimc.launcher-xyz==/lib/arm64",
                "x86_64",
                true,
                new String[]{"x86_64", "arm64-v8a"});
        assertEquals("arm64-v8a", abi);
    }

    @Test
    public void nativeArm64DeviceUsesArm64() {
        String abi = MinecraftLauncher.resolveRuntimeAbi(
                "/data/app/~~abc==/org.levimc.launcher-xyz==/lib/arm64",
                "aarch64",
                true,
                new String[]{"arm64-v8a"});
        assertEquals("arm64-v8a", abi);
    }

    @Test
    public void nativeX86_64LauncherUsesX86_64() {
        String abi = MinecraftLauncher.resolveRuntimeAbi(
                "/data/app/~~abc==/org.levimc.launcher-xyz==/lib/x86_64",
                "x86_64",
                true,
                new String[]{"x86_64", "arm64-v8a"});
        assertEquals("x86_64", abi);
    }

    @Test
    public void arm32LauncherOnX86HostUsesArmeabiV7a() {
        String abi = MinecraftLauncher.resolveRuntimeAbi(
                "/data/app/~~abc==/org.levimc.launcher-xyz==/lib/arm",
                "i686",
                false,
                new String[]{"x86", "armeabi-v7a"});
        assertEquals("armeabi-v7a", abi);
    }

    @Test
    public void bitnessMismatchInNativeLibraryDirIsIgnored() {
        String fromArch = MinecraftLauncher.resolveRuntimeAbi(
                "/data/app/~~abc==/org.levimc.launcher-xyz==/lib/arm",
                "aarch64",
                true,
                new String[]{"x86_64", "arm64-v8a"});
        assertEquals("arm64-v8a", fromArch);

        String fromSupported = MinecraftLauncher.resolveRuntimeAbi(
                "/data/app/~~abc==/org.levimc.launcher-xyz==/lib/arm",
                "unknown",
                true,
                new String[]{"x86_64", "arm64-v8a"});
        assertEquals("x86_64", fromSupported);
    }

    @Test
    public void nullNativeLibraryDirUsesOsArchWhenMatchingBitness() {
        assertEquals("arm64-v8a", MinecraftLauncher.resolveRuntimeAbi(
                null,
                "aarch64",
                true,
                new String[]{"x86_64", "arm64-v8a"}));
        assertEquals("arm64-v8a", MinecraftLauncher.resolveRuntimeAbi(
                null,
                "aarch64",
                true,
                new String[0]));
    }

    @Test
    public void nullNativeLibraryDirAndUnknownOsArchFallsBackToFirstSupportedAbi() {
        String abi = MinecraftLauncher.resolveRuntimeAbi(
                null,
                "riscv64",
                true,
                new String[]{"x86_64", "arm64-v8a"});
        assertEquals("x86_64", abi);
    }

    @Test(expected = IllegalStateException.class)
    public void emptySupportedAbisWithoutDirOrArchThrows() {
        MinecraftLauncher.resolveRuntimeAbi(null, null, true, new String[0]);
    }

    @Test
    public void systemLibDirAndAbiRoundTrip() {
        String[] abis = {"arm64-v8a", "armeabi-v7a", "x86_64", "x86"};
        for (String abi : abis) {
            String dir = MinecraftLauncher.abiToSystemLibDir(abi);
            assertEquals(abi, MinecraftLauncher.systemLibDirToAbi(dir));
        }
        assertNull(MinecraftLauncher.systemLibDirToAbi(null));
        assertNull(MinecraftLauncher.systemLibDirToAbi("mips64"));
    }
}
