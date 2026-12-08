package org.levimc.launcher.core.packages;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import org.junit.Test;

public class LegacyVariantsTest {
    @Test
    public void names() {
        assertEquals("", LegacyVariants.base("client"));
        assertEquals("lua", LegacyVariants.base("client_lua"));
        assertNull(LegacyVariants.base("client_"));
        assertNull(LegacyVariants.base("lua"));
        assertEquals("lua", LegacyVariants.foldName("client_lua"));
        assertEquals("zeta", LegacyVariants.foldName("zeta"));
        assertEquals("client_lua", LegacyVariants.legacy("lua"));
        assertEquals("client", LegacyVariants.legacy(""));
        assertTrue(LegacyVariants.same("client_lua", "lua"));
        assertTrue(LegacyVariants.same("client", ""));
        assertFalse(LegacyVariants.same("client", "lua"));
        assertEquals("github.com/a/b", LegacyVariants.displayIdentity("github.com/a/b#client"));
        assertEquals("github.com/a/b#lua", LegacyVariants.displayIdentity("github.com/a/b#client_lua"));
        assertEquals("github.com/a/b#lua", LegacyVariants.displayIdentity("github.com/a/b#lua"));
        assertEquals("github.com/a/b", LegacyVariants.displayIdentity("github.com/a/b"));
    }

    private static List<String> sides(List<CatalogModels.Detail.Entry> entries) {
        List<String> out = new ArrayList<>();
        for (CatalogModels.Detail.Entry e : entries) out.add(e.side + ":" + e.platform);
        return out;
    }

    @Test
    public void foldsAToothJsonVersion() {
        CatalogModels.Detail d = CatalogModels.Detail.parse("{\"id\":\"github.com/a/b\",\"versions\":["
                + "{\"version\":\"2.0.0\",\"format\":4,\"variants\":{\"client\":[{\"side\":\"client\",\"platform\":\"android-arm64\"}]}},"
                + "{\"version\":\"1.0.0\",\"variants\":{"
                + "\"\":[{\"side\":\"server\",\"platform\":\"win-x64\"},{\"side\":\"client\",\"platform\":\"android-arm64\"}],"
                + "\"client\":[{\"side\":\"server\",\"platform\":\"win-x64\"},{\"side\":\"client\",\"platform\":\"android-arm64\",\"deps\":{\"y\":\"1\"}}],"
                + "\"lua\":[{\"side\":\"server\",\"platform\":\"win-x64\"}],"
                + "\"client_lua\":[{\"side\":\"client\",\"platform\":\"android-arm64\"}],"
                + "\"client_other\":[{\"side\":\"server\",\"platform\":\"win-x64\"}]}}]}");
        assertEquals("a lip.toml version is as published", Arrays.asList("client"),
                new ArrayList<>(d.versions.get(0).variants.keySet()));
        Map<String, List<CatalogModels.Detail.Entry>> v = d.versions.get(1).variants;
        assertEquals(Arrays.asList("", "lua", "client_other"), new ArrayList<>(v.keySet()));
        assertEquals(Arrays.asList("server:win-x64", "client:android-arm64"), sides(v.get("")));
        assertEquals("1", v.get("").get(1).deps.get("y"));
        assertEquals(Arrays.asList("server:win-x64", "client:android-arm64"), sides(v.get("lua")));
        Map<String, List<CatalogModels.Detail.Entry>> again = LegacyVariants.fold(null, v);
        assertEquals("folding again changes nothing", v.keySet(), again.keySet());
        assertEquals(sides(v.get("")), sides(again.get("")));
    }

    @Test
    public void bothVersionsOfTheCatalogueReadTheSame() {
        CatalogModels.Detail v4 = Fixtures.siteDetail("LiteLDev/LegacyScriptEngine");
        CatalogModels.Detail v5 = CatalogModels.Detail.parse(Fixtures.siteText("v5/github.com/LiteLDev/LegacyScriptEngine/index.json"));
        assertEquals(v4.versions.size(), v5.versions.size());
        for (int i = 0; i < v4.versions.size(); i++) {
            Map<String, List<CatalogModels.Detail.Entry>> a = v4.versions.get(i).variants, b = v5.versions.get(i).variants;
            assertEquals(v4.versions.get(i).version, a.keySet(), b.keySet());
            for (String k : a.keySet()) assertEquals(v4.versions.get(i).version + " " + k, sides(a.get(k)), sides(b.get(k)));
        }
        String rid = "win-x64";
        List<String> ka = new ArrayList<>(), kb = new ArrayList<>();
        for (CatalogModels.Variant x : Catalog.Index.parsePackage(v4, rid).variants) ka.add(x.key);
        for (CatalogModels.Variant x : Catalog.Index.parsePackage(v5, rid).variants) kb.add(x.key);
        assertEquals(ka, kb);
    }
}
