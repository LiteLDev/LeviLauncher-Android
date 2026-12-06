// The popularity every LeviMC client computes (lip's percentile and the heat value), against the fixture
// shared by the site, lip and both launchers: the same index must give the same k, percentile and heat.
package org.levimc.launcher.core.packages;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;

public class PopularityTest {
    @Test
    public void testSharedFixture() {
        String json = Fixtures.text("heat.json");
        // Through the index reader the launcher fetches with (a missing "downloads" is 0).
        Map<String, Popularity.Stat> ranks = Catalog.Client.popularity(Catalog.GSON.fromJson(json, Catalog.Client.IndexDoc.class));
        int n = 0;
        for (JsonElement e : JsonParser.parseString(json).getAsJsonObject().getAsJsonArray("mods")) {
            JsonObject m = e.getAsJsonObject();
            String id = m.get("id").getAsString();
            Popularity.Stat s = ranks.get(id);
            assertNotNull(id, s);
            assertEquals(id + " k", m.get("k").getAsInt(), s.k);
            assertEquals(id + " percentile", m.get("percentile").getAsDouble(), s.percentile, 0);
            assertEquals(id + " heat", m.get("heat").getAsLong(), s.heat);
            n++;
        }
        assertEquals(8, n);
    }

    @Test
    public void testEmpty() {
        assertEquals(0, Popularity.compute(Collections.emptyList()).size());
    }

    private static CatalogModels.Detail detail(String id, double stars, double downloads, String updated, String created) {
        CatalogModels.Detail d = CatalogModels.Detail.parse("{\"id\":\"" + id + "\",\"stars\":" + stars + ",\"downloads\":" + downloads
                + ",\"updated\":\"" + updated + "\",\"created\":\"" + created + "\",\"versions\":[{\"version\":\"1.0.0\","
                + "\"variants\":{\"\":[{\"side\":\"client\",\"platform\":\"android-arm64\"}]}}]}");
        return d;
    }

    private static List<String> sorted(List<CatalogModels.Detail> details, String sort) {
        Catalog.Index idx = Catalog.Index.build(details, "android-arm64");
        Catalog.Search.Query q = new Catalog.Search.Query();
        q.sort = sort;
        List<String> out = new ArrayList<>();
        for (CatalogModels.Pkg p : Catalog.Search.run(idx.packages(), q).matched) out.add(p.identifier);
        return out;
    }

    @Test
    public void testSorts() {
        // a and b tie on popularity; b was updated later. c is the least popular but the newest.
        List<CatalogModels.Detail> details = new ArrayList<>(Arrays.asList(
                detail("x/c", 1, 0, "2026-03-01T00:00:00Z", "2026-02-01T00:00:00Z"),
                detail("x/a", 10, 100, "2026-01-01T00:00:00Z", "2025-01-01T00:00:00Z"),
                detail("x/B", 10, 100, "2026-02-01T00:00:00Z", "2025-01-01T00:00:00Z")));
        assertEquals("popularity, then updated", Arrays.asList("x/B", "x/a", "x/c"), sorted(details, Catalog.Search.SORT_POPULARITY));
        assertEquals("updated", Arrays.asList("x/c", "x/B", "x/a"), sorted(details, Catalog.Search.SORT_UPDATED));
        assertEquals("newest, then popularity, then the lower-case id", Arrays.asList("x/c", "x/a", "x/B"),
                sorted(details, Catalog.Search.SORT_NEWEST));
        assertEquals("relevance without a search: the index's order", Arrays.asList("x/c", "x/a", "x/B"),
                sorted(details, Catalog.Search.SORT_RELEVANCE));
    }

    @Test
    public void testPackageFields() {
        CatalogModels.Detail d = detail("x/a", 3, 2500, "2026-01-01T00:00:00Z", "2025-01-01T00:00:00Z");
        CatalogModels.Pkg alone = Catalog.Index.parsePackage(d, "android-arm64");
        assertEquals(2500, alone.downloads);
        assertEquals("fetched on its own: unknown", -1, alone.heat);
        assertEquals(1.0, alone.percentile, 0);
        CatalogModels.Pkg listed = Catalog.Index.build(new ArrayList<>(Collections.singletonList(d)), "android-arm64").packages().get(0);
        assertEquals(0.0, listed.percentile, 0);
        assertEquals(Math.round(Math.sqrt(4.0 * 2501)) - 1, listed.heat);
    }
}
