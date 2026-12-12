// The catalogue's games (levimc.org/api/v5/mods: games.client per mod and per version), which take the place of a
// version's own game ranges when present, with the LeviLamina database as the fallback; the version-db mirrors; and
// how long a fetched catalogue is fresh.
package org.levimc.launcher.core.packages;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.levimc.launcher.core.packages.Fixtures.RID;

import org.junit.Test;
import org.levimc.launcher.core.play.GameRelease;

import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

public class CatalogGamesTest {
    private static final String LL = "github.com/LiteLDev/LeviLamina#client";
    private static final String MC = "github.com/LiteLDev/minecraft";
    private static final List<String> G60 = Collections.singletonList("1.26.60");

    private static LeviLamina.Db db() {
        Map<String, List<String>> raw = new LinkedHashMap<>();
        raw.put("1.26.51.01", Arrays.asList("26.51.0", "26.51.1"));
        raw.put("1.26.60.05", Arrays.asList("26.60.0", "26.60.4"));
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
            new GameRelease(951, "1.26.51.1", 0, 0));

    @Test
    public void readsTheGamesOfTheClient() {
        String entry = "{\"side\":\"client\",\"platform\":\"" + RID + "\",\"deps\":{\"LeviLamina#client\":\"26.60.*\"}}";
        CatalogModels.Detail d = CatalogModels.Detail.parse("{\"id\":\"github.com/o/r\",\"gameVersions\":[\"1.21.130\"],"
                + "\"games\":{\"server\":[\"1.26.60\",\"1.26.51\"],\"client\":[\" 1.26.61 \",\"1.26.60\",\"\"]},\"versions\":["
                + "{\"version\":\"1.0.0\",\"games\":{\"client\":[\"1.26.60\"]},\"variants\":{\"\":[" + entry + "]}},"
                + "{\"version\":\"0.9.0\",\"games\":{\"server\":[\"1.26.51\"]},\"variants\":{\"\":[" + entry + "]}},"
                + "{\"version\":\"0.8.0\",\"games\":{\"client\":[]},\"variants\":{\"\":[" + entry + "]}}]}");
        CatalogModels.Pkg p = Catalog.Index.parsePackage(d, RID);
        assertEquals(Arrays.asList("1.26.61", "1.26.60"), p.gameVersions);
        List<CatalogModels.PackageFile> files = p.defaultVariant().files;
        assertEquals("1.0.0", files.get(0).version);
        assertEquals(G60, files.get(0).catalogGames);
        assertNull("no games of the client", files.get(1).catalogGames);
        assertNull("an empty list says nothing", files.get(2).catalogGames);

        // Without games of the client, the older gameVersions.
        CatalogModels.Detail old = CatalogModels.Detail.parse("{\"id\":\"github.com/o/r\",\"gameVersions\":[\"1.21.130\"],"
                + "\"games\":{\"server\":[\"1.26.60\"]},\"versions\":[{\"version\":\"1.0.0\",\"variants\":{\"\":[" + entry + "]}}]}");
        assertEquals(Collections.singletonList("1.21.130"), Catalog.Index.parsePackage(old, RID).gameVersions);
    }

    @Test
    public void windowsGameRequirementsDoNotBlockArkeOnAndroid() {
        CatalogModels.Detail d = CatalogModels.Detail.parse("""
                {"id":"github.com/LiteLDev/Arke","games":{"client":["1.26.60"]},"versions":[
                  {"version":"0.2.0","format":4,"games":{"client":["1.26.60"]},"variants":{"":[
                    {"side":"client","platform":"win-x64","deps":{"LeviLamina":">26.60.8 <26.61.0"}},
                    {"side":"client","platform":"android-arm64","deps":{}}
                  ]}}
                ]}
                """);
        CatalogModels.Pkg android = Catalog.Index.parsePackage(d, RID);
        CatalogModels.PackageFile arke = android.defaultVariant().findFile("0.2.0");
        assertTrue(arke.lipManifest);
        assertNull(arke.catalogGames);
        assertTrue(InstallPlanner.fitsLoader(arke, "", null, "1.26.70.3"));
        assertTrue(android.matchesGames(Collections.singletonList("1.26.70")));
        CatalogModels.PackageFile windows = Catalog.Index.parsePackage(d, "win-x64")
                .defaultVariant().findFile("0.2.0");
        assertFalse(InstallPlanner.fitsLoader(windows, "26.60.9", null, "1.26.70.3"));
    }

    @Test
    public void modpackGameLineChoosesTheStableAndroidBuild() {
        List<GameRelease> releases = Arrays.asList(new GameRelease(972607023, "1.26.70.23", 0, 0),
                new GameRelease(972607003, "1.26.70.3", 0, 0));
        InstallPlanner.SetupTarget target = InstallPlanner.setupTarget(Collections.emptyList(),
                Collections.singletonList("1.26.70"), null, releases);
        assertNotNull(target);
        assertEquals("1.26.70.3", target.game.versionName);
    }

    @Test
    public void gamesCompareByMajorMinorPatch() {
        for (String g : new String[]{"1.26.60", "1.26.60.5", "1.26.60.05", "v1.26.60.5", "1.26.60-patch.5", "01.26.60"}) {
            assertTrue(g, CatalogModels.Versions.inCatalogGames(g, G60));
        }
        for (String g : new String[]{"1.26.61.2", "1.26.6", "", "latest", "1.26"}) {
            assertFalse(g, CatalogModels.Versions.inCatalogGames(g, G60));
        }
        assertFalse(CatalogModels.Versions.inCatalogGames("1.26.60", null));
    }

    @Test
    public void catalogueGamesTakeThePlaceOfTheOwnGameRanges() {
        InstallPlanner.Input in = new InstallPlanner.Input();
        in.db = db();
        // LeviLamina 26.60.4 runs on 1.26.61.02 too, but the catalogue says the mod runs on 1.26.60 only.
        CatalogModels.PackageFile withGames = CatalogModels.PackageFile.of("1.0.0", deps(LL, "26.60.*"), G60, RID);
        CatalogModels.PackageFile without = CatalogModels.PackageFile.of("1.0.0", deps(LL, "26.60.*"), RID);
        assertTrue(in.supportsGame(withGames, "1.26.60.05"));
        assertFalse(in.supportsGame(withGames, "1.26.61.02"));
        assertTrue("fallback: the database", in.supportsGame(without, "1.26.61.02"));
        assertFalse("LeviLamina ranges still count", in.supportsGame(
                CatalogModels.PackageFile.of("1.0.0", deps(LL, "26.51.*"), G60, RID), "1.26.60.05"));

        // The catalogue's games, derived along the dependencies, win over the version's own game range.
        CatalogModels.PackageFile ranged = CatalogModels.PackageFile.of("1.0.0", deps(MC, ">=1.26.70"), G60, RID);
        assertTrue(in.supportsGame(ranged, "1.26.60.05"));
        assertTrue(InstallPlanner.fitsLoader(ranged, "", db(), "1.26.60.5"));
        assertFalse(InstallPlanner.fitsLoader(withGames, "", db(), "1.26.61.2"));
        assertTrue(InstallPlanner.fitsLoader(without, "", db(), "1.26.61.2"));
        assertEquals(Collections.singletonList("1.26.60.05"), CatalogModels.Versions.supportedGameVersionsOf(withGames, db()));

        // A mod that depends on nothing but whose dependencies' games the catalogue knows.
        CatalogModels.PackageFile inherited = CatalogModels.PackageFile.of("1.0.0", deps("github.com/a/lib", "^1"), G60, RID);
        assertTrue(CatalogModels.Versions.namesGame(inherited));
        assertFalse(in.supportsGame(inherited, "1.26.61.02"));
        assertFalse(in.supportsGame(inherited, ""));
        assertTrue(in.supportsGame(inherited, "1.26.60.05"));
        in.variant = new CatalogModels.Variant("", "github.com/o/r", Collections.singletonList(inherited));
        in.gameVersion = "1.26.61.02";
        in.rid = RID;
        InstallPlanner.Plan plan = InstallPlanner.decide(in);
        assertEquals(InstallPlanner.BLOCK_GAME_UNSUPPORTED, plan.blocker);
    }

    @Test
    public void setsUpAModpackOnTheCatalogueGames() {
        CatalogModels.PackageFile byLoader = CatalogModels.PackageFile.of("1.0.0", deps("@modpack", "*", LL, "26.60.*"), RID);
        assertEquals("1.26.61.02", InstallPlanner.setupTarget(byLoader, db(), RELEASES).gameKey);
        CatalogModels.PackageFile withGames = CatalogModels.PackageFile.of("1.0.0", deps("@modpack", "*", LL, "26.60.*"), G60, RID);
        InstallPlanner.SetupTarget t = InstallPlanner.setupTarget(withGames, db(), RELEASES);
        assertNotNull(t);
        assertEquals("1.26.60.05", t.gameKey);
        assertEquals("26.60.4", t.loaderVersion);
        CatalogModels.PackageFile gameOnly = CatalogModels.PackageFile.of("1.0.0", deps("@modpack", "*", "github.com/a/b", "^1"), G60, RID);
        t = InstallPlanner.setupTarget(gameOnly, db(), RELEASES);
        assertNotNull(t);
        assertEquals("1.26.60.5", t.game.versionName);
        assertFalse(t.needsLoader());
    }

    @Test
    public void versionDbMirrors() {
        assertEquals(Arrays.asList(
                "https://gh-proxy.org/https://github.com/LiteLDev/levilamina-client-version-db/raw/refs/heads/main/v2/version-db.json",
                "https://gh.bibk.top/https://github.com/LiteLDev/levilamina-client-version-db/raw/refs/heads/main/v2/version-db.json",
                "https://raw.githubusercontent.com/LiteLDev/levilamina-client-version-db/refs/heads/main/v2/version-db.json"),
                LeviLamina.DbClient.urls(true));
        List<String> direct = LeviLamina.DbClient.urls(false);
        assertEquals(LeviLamina.DbClient.RAW_URL, direct.get(0));
        assertEquals(3, direct.size());
    }

    @Test
    public void catalogueIsFreshForTenMinutes() {
        long now = 1_000_000_000L;
        assertTrue(Catalog.fresh(now, now));
        assertTrue(Catalog.fresh(now - TimeUnit.MINUTES.toMillis(10) + 1, now));
        assertFalse(Catalog.fresh(now - TimeUnit.MINUTES.toMillis(10), now));
        assertFalse("from the future", Catalog.fresh(now + TimeUnit.MINUTES.toMillis(2), now));
    }
}
