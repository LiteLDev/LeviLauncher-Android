// The Category filter (levimc.org's catalog-query.ts "category"): a mod is a
// modpack when the catalogue index marks it ("modpack": true), else when an
// entry of its latest version depends on "@modpack".
package org.levimc.launcher.core.packages;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;

public class CatalogCategoryTest {
    private static Catalog.Client.IndexDoc indexDoc(String json) {
        return Catalog.GSON.fromJson(json, Catalog.Client.IndexDoc.class);
    }

    private static CatalogModels.Pkg pkg(String json, Boolean listedModpack) {
        CatalogModels.Detail d = CatalogModels.Detail.parse(json);
        d.catalogModpack = listedModpack;
        return Catalog.Index.parsePackage(d, Fixtures.RID);
    }

    private static String detail(String latest, String olderDeps, String latestDeps) {
        return "{\"id\":\"github.com/a/p\",\"latest\":{\"version\":\"" + latest + "\"},\"versions\":["
                + "{\"version\":\"1.0.0\",\"variants\":{\"\":[{\"side\":\"client\",\"platform\":\"android-arm64\",\"deps\":" + olderDeps + "}]}},"
                + "{\"version\":\"2.0.0\",\"variants\":{\"\":[{\"side\":\"client\",\"platform\":\"android-arm64\",\"deps\":" + latestDeps + "}]}}]}";
    }

    @Test
    public void testIndexModpackFlag() {
        Catalog.Client.IndexDoc doc = indexDoc("{\"mods\":["
                + "{\"id\":\"github.com/a/pack\",\"modpack\":true,\"side\":[\"client\"],\"platform\":[\"android-arm64\"]},"
                + "{\"id\":\"github.com/a/mod\",\"side\":[\"client\"],\"platform\":[\"android-arm64\"]},"
                + "{\"id\":\"github.com/a/no\",\"modpack\":false,\"side\":[\"client\"],\"platform\":[\"android-arm64\"]},"
                + "{\"id\":\"github.com/a/str\",\"modpack\":\"true\",\"side\":[\"client\"],\"platform\":[\"android-arm64\"]},"
                + "{\"id\":\" github.com/a/trim \",\"modpack\":true,\"side\":[\"client\"],\"platform\":[\"android-arm64\"]}]}");
        assertEquals(new HashSet<>(Arrays.asList("github.com/a/pack", "github.com/a/trim")), Catalog.Client.modpacks(doc));
        assertTrue(Catalog.Client.modpacks(null).isEmpty());
        // The shared fixture has no modpack.
        assertTrue(Catalog.Client.modpacks(indexDoc(Fixtures.siteText("index.json"))).isEmpty());
    }

    @Test
    public void testModpackFromTheDetail() {
        assertTrue("the latest version depends on @modpack", Fixtures.pkg("modpack.json").modpack);
        assertFalse(Fixtures.pkg(Fixtures.MONEY).modpack);
        assertFalse(Fixtures.pkg(Fixtures.HOLO).modpack);
        String mp = "{\"@modpack\":\"*\"}", plain = "{\"github.com/a/b\":\"1.*\"}";
        assertTrue(pkg(detail("2.0.0", plain, mp), null).modpack);
        assertFalse("only an older version is a modpack", pkg(detail("2.0.0", mp, plain), null).modpack);
        assertTrue("latest names the version", pkg(detail("1.0.0", mp, plain), null).modpack);
        assertFalse("the @modpack key itself", pkg(detail("2.0.0", plain, "{\"@modpackx\":\"*\"}"), null).modpack);
        // The index's flag wins when the index listed the package.
        assertFalse(pkg(detail("2.0.0", plain, mp), false).modpack);
        assertTrue(pkg(detail("2.0.0", plain, plain), true).modpack);
        // The latest dependencies leave the virtual dependency out.
        assertFalse(Fixtures.pkg("modpack.json").deps.containsKey("@modpack"));
    }

    @Test
    public void testCategoryFilterAndCounts() {
        CatalogModels.Pkg money = Fixtures.pkg(Fixtures.MONEY), holo = Fixtures.pkg(Fixtures.HOLO),
                pack = Fixtures.pkg("modpack.json");
        List<CatalogModels.Pkg> all = Arrays.asList(money, holo, pack);
        assertEquals(Catalog.Search.CATEGORY_MOD, Catalog.Search.category(money));
        assertEquals(Catalog.Search.CATEGORY_MODPACK, Catalog.Search.category(pack));

        Catalog.Search.Query q = new Catalog.Search.Query();
        Catalog.Search.Result r = Catalog.Search.run(all, q);
        assertEquals("none selected is all", 3, r.matched.size());
        assertEquals(Arrays.asList("mod", "modpack"), r.options.categories);
        assertEquals(Integer.valueOf(2), r.categoryCounts.get("mod"));
        assertEquals(Integer.valueOf(1), r.categoryCounts.get("modpack"));

        q.categories = Collections.singletonList("modpack");
        r = Catalog.Search.run(all, q);
        assertEquals(Collections.singletonList(pack), r.matched);
        assertEquals("an OR group: each option counted as the only value", Integer.valueOf(2), r.categoryCounts.get("mod"));
        assertEquals(Integer.valueOf(1), r.categoryCounts.get("modpack"));
        assertEquals(1, Catalog.Search.filterCount(q));

        q.categories = Arrays.asList("mod", "modpack");
        assertEquals("any of them", 3, Catalog.Search.run(all, q).matched.size());

        q.categories = Collections.singletonList("mod");
        q.authors = Collections.singletonList("example");
        r = Catalog.Search.run(all, q);
        assertTrue(r.matched.isEmpty());
        assertEquals("the other groups apply to the counts", Integer.valueOf(0), r.categoryCounts.get("mod"));
        assertEquals(Integer.valueOf(1), r.categoryCounts.get("modpack"));
        assertEquals("the category applies to the other counts", Integer.valueOf(0), r.authorCounts.get("example"));

        Catalog.Search.Query cleared = Catalog.Search.clearFilters(q);
        assertTrue(cleared.categories.isEmpty());
        assertEquals(Collections.singletonList("mod"), q.copy().categories);
    }
}
