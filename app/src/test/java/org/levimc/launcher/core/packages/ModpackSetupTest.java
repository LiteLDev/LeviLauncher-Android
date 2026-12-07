// Tests of the new instance a modpack version runs on (InstallPlanner.setupTarget, ModpackSetup.dirName), as lip
// sets up the game and the loader of a pack (lip-install(1), "Setting up").
package org.levimc.launcher.core.packages;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;
import org.levimc.launcher.core.play.GameRelease;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

public class ModpackSetupTest {
    private static final String LL = "github.com/LiteLDev/LeviLamina#client";

    private static LeviLamina.Db db() {
        Map<String, List<String>> raw = new LinkedHashMap<>();
        raw.put("1.26.51.01", Arrays.asList("26.51.0", "26.51.1"));
        raw.put("1.26.60.05", Arrays.asList("26.60.0", "26.60.4", "26.60.5-rc.1"));
        raw.put("1.26.61.02", Arrays.asList("26.60.4"));
        return LeviLamina.Db.normalize(raw);
    }

    private static Map<String, String> deps(String... kv) {
        Map<String, String> m = new LinkedHashMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2) m.put(kv[i], kv[i + 1]);
        return m;
    }

    private static final List<GameRelease> RELEASES = Arrays.asList(
            new GameRelease(961, "1.26.61.2", 0, 0),
            new GameRelease(960, "1.26.60.5", 0, 0),
            new GameRelease(951, "1.26.51.1", 0, 0),
            new GameRelease(970, "1.26.70.20", 0, 0));

    @Test
    public void modpackKeyMarksTheFileAndIsNoDependency() {
        CatalogModels.PackageFile f = CatalogModels.PackageFile.of("1.0.0",
                deps("@modpack", "*", LL, "26.60.*", "github.com/a/b", "^1.0.0"));
        assertTrue(f.modpack);
        assertFalse(f.dependencies.containsKey("@modpack"));
        assertEquals(Collections.singletonMap("github.com/a/b", "^1.0.0"), f.otherDependencies);
        assertFalse(CatalogModels.PackageFile.of("1.0.0", deps(LL, "26.60.*")).modpack);
        assertFalse(CatalogModels.PackageFile.of("1.0.0", deps("@modpack", "^1", LL, "26.60.*")).modpack);
    }

    @Test
    public void setsUpAnImportedModpackByItsExactLoaderVersion() {
        // An exported modpack pins LeviLamina exactly (ModpackExport); the game is the newest release it runs on.
        InstallPlanner.SetupTarget t = InstallPlanner.setupTarget(Arrays.asList("26.51.0"), db(), RELEASES);
        assertEquals("26.51.0", t.loaderVersion);
        assertEquals(951, t.game.versionCode);
        assertNull(InstallPlanner.setupTarget(Arrays.asList("9.9.9"), db(), RELEASES));
        assertNull(InstallPlanner.setupTarget(Collections.<String>emptyList(), db(), RELEASES));
    }

    @Test
    public void picksTheStableLoaderNewestFirstAndItsNewestReleasedGame() {
        CatalogModels.PackageFile f = CatalogModels.PackageFile.of("1.0.0", deps("@modpack", "*", LL, "26.60.*"));
        InstallPlanner.SetupTarget t = InstallPlanner.setupTarget(f, db(), RELEASES);
        // 26.60.5-rc.1 is newer but not stable; 26.60.4 runs on 1.26.61.02 too, the newest game listing it.
        assertEquals("26.60.4", t.loaderVersion);
        assertEquals("1.26.61.02", t.gameKey);
        assertEquals(961, t.game.versionCode);
    }

    @Test
    public void skipsGamesWithoutARelease() {
        CatalogModels.PackageFile f = CatalogModels.PackageFile.of("1.0.0", deps("@modpack", "*", LL, "26.60.*"));
        InstallPlanner.SetupTarget t = InstallPlanner.setupTarget(f, db(), Arrays.asList(RELEASES.get(1)));
        assertEquals("26.60.4", t.loaderVersion);
        assertEquals("1.26.60.05", t.gameKey);
        assertNull(InstallPlanner.setupTarget(f, db(), Arrays.asList(RELEASES.get(2))));
    }

    @Test
    public void onlyAModpackGetsATarget() {
        CatalogModels.PackageFile mod = CatalogModels.PackageFile.of("1.0.0", deps(LL, "26.60.*"));
        assertNull(InstallPlanner.setupTarget(mod, db(), RELEASES));
        CatalogModels.PackageFile none = CatalogModels.PackageFile.of("1.0.0", deps("@modpack", "*", LL, "27.*"));
        assertNull(InstallPlanner.setupTarget(none, db(), RELEASES));
    }

    @Test
    public void dirNames() {
        Set<String> taken = new HashSet<>();
        assertEquals("My_Pack_1.26.60.5", ModpackSetup.dirName("My Pack!", "1.26.60.5", taken::contains));
        taken.add("My_Pack_1.26.60.5");
        assertEquals("My_Pack_1.26.60.5_2", ModpackSetup.dirName("My Pack!", "1.26.60.5", taken::contains));
        assertEquals("modpack_1.26.60.5", ModpackSetup.dirName("整合包", "1.26.60.5", taken::contains));
        String longName = ModpackSetup.dirName("A very long modpack name that goes on and on", "1.26.60.5", n -> false);
        assertTrue(longName.length() <= 40);
        assertTrue(longName.endsWith("_1.26.60.5"));
        assertTrue(longName.matches("[a-zA-Z0-9._]+"));
    }
}
