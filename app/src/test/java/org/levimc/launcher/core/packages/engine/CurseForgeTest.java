package org.levimc.launcher.core.packages.engine;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Packages of CurseForge projects (lip-package(7), "CurseForge"), as the desktop's engine/curseforge_test.go. */
public class CurseForgeTest {
    private static final String GAME = "internal/games/com.mojang";
    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();
    private TestHttps server;
    private File ws;
    /** API responses by URL. */
    private final Map<String, String> api = new HashMap<>();
    private final List<String> asked = new ArrayList<>();
    private final Listener listener = new Listener() {
        @Override
        public void log(Level level, String message) {
        }

        @Override
        public void progress(String id, Stage stage, String pkg, long current, long total, boolean bytes) {
        }
    };

    @Before
    public void setUp() throws Exception {
        server = new TestHttps(tmp.newFolder("server"));
        ws = tmp.newFolder("ws");
    }

    @After
    public void tearDown() throws Exception {
        server.close();
    }

    private PackageEngine engine(String game) {
        return new PackageEngine(ws, new Config(new File(tmp.getRoot(), "config"), new File(tmp.getRoot(), "cache")),
                server.client, "android-arm64", null, BedrockLayout.gameData(GAME), game).curseForge(url -> {
            asked.add(url);
            String body = api.get(url);
            if (body == null) throw new IOException("HTTP 404 from " + url);
            return body.getBytes(StandardCharsets.UTF_8);
        });
    }

    private static String pack(String uuid) {
        return "{ \"format_version\": 2, \"header\": { \"name\": \"P\", \"uuid\": \"" + uuid + "\", \"version\": [1, 0, 0] },"
                + " \"modules\": [{ \"type\": \"data\", \"uuid\": \"" + uuid + "\" }] }";
    }

    private void project(long id, String name, String... files) {
        api.put(CurseForge.API + "/mods/" + id, "{\"data\":{\"id\":" + id + ",\"gameId\":78022,\"name\":\"" + name
                + "\",\"summary\":\"About " + name + "\"}}");
        api.put(CurseForge.API + "/mods/" + id + "/files?index=0&pageSize=50", "{\"data\":[" + String.join(",", files) + "]}");
    }

    private static String file(long id, String name, int releaseType, String games, String date, long... deps) {
        StringBuilder d = new StringBuilder();
        for (long m : deps) d.append(d.length() == 0 ? "" : ",").append("{\"modId\":").append(m).append(",\"relationType\":3}");
        return "{\"id\":" + id + ",\"isAvailable\":true,\"fileName\":\"" + name + "\",\"downloadUrl\":\"https://other.test/" + id
                + "/" + name.replace(" ", "%20") + "\",\"releaseType\":" + releaseType + ",\"gameVersions\":[" + games + "],"
                + "\"fileDate\":\"" + date + "\",\"dependencies\":[" + d + "]}";
    }

    private void serve(long id, String name, String uuid) throws Exception {
        server.files.put("other.test/" + id + "/" + name.replace(" ", "%20"), TestHttps.zip("manifest.json", pack(uuid)));
    }

    private static final String U1 = "00000000-0000-4000-8000-000000000001", U2 = "00000000-0000-4000-8000-000000000002",
            U3 = "00000000-0000-4000-8000-000000000003";

    @Test
    public void installsTheNewestFileForTheGameAndItsDependencies() throws Exception {
        project(100, "Addon",
                file(12, "addon-new.mcpack", 1, "\"1.21.100\"", "2026-01-03T00:00:00Z"),
                file(11, "addon.mcpack", 1, "\"1.21.130\"", "2026-01-02T00:00:00Z", 200),
                file(10, "addon-old.mcpack", 1, "\"1.21.130\"", "2026-01-01T00:00:00Z"),
                file(9, "readme.txt", 1, "\"1.21.130\"", "2026-01-01T00:00:00Z"));
        project(200, "Library", file(21, "lib.mcpack", 1, "\"21.131\"", "2026-01-01T00:00:00Z"));
        serve(11, "addon.mcpack", U1);
        serve(21, "lib.mcpack", U2);

        PackageEngine e = engine("1.21.132.1");
        PackageEngine.Plan plan = e.install(Collections.singletonList("curseforge.com/100"), false, new Cancel(), listener);
        Map<String, String> versions = new HashMap<>();
        for (PackageEngine.Installed p : plan.install) versions.put(p.identity, p.version);
        assertEquals("11.0.0", versions.get("curseforge.com/100"));
        assertEquals("21.0.0", versions.get("curseforge.com/200"));
        assertTrue(new File(ws, GAME + "/behavior_packs/" + U1 + "/manifest.json").isFile());

        PackageEngine.State state = e.state();
        for (PackageEngine.Installed p : state.packages) {
            assertTrue(p.remote);
            assertNull(p.commit);
            if (p.identity.equals("curseforge.com/100")) {
                assertTrue(p.explicit);
                assertEquals(Collections.singletonMap("curseforge.com/200", "*"), p.deps());
            }
        }

        // A version of the project is chosen by version (here: back to an older file), and uninstalled like any package.
        serve(10, "addon-old.mcpack", U3);
        e.update(Collections.singletonList("curseforge.com/100@10.0.0"), false, new Cancel(), listener);
        e.uninstall(Collections.singletonList("curseforge.com/100"), false, new Cancel(), listener);
        for (PackageEngine.Installed p : e.state().packages) assertTrue(p.identity, !p.identity.equals("curseforge.com/100"));
    }

    @Test
    public void refsOtherThanVersionsAndUnknownVersionsFail() throws Exception {
        project(100, "Addon", file(11, "addon.mcpack", 1, "", "2026-01-02T00:00:00Z"));
        PackageEngine e = engine(null);
        try {
            e.install(Collections.singletonList("curseforge.com/100@branch:main"), false, new Cancel(), listener);
            fail("installed a branch");
        } catch (PackageException x) {
            assertEquals(PackageException.Kind.INVALID_ARGUMENT, x.kind);
        }
        try {
            e.install(Collections.singletonList("curseforge.com/100@99.0.0"), false, new Cancel(), listener);
            fail("installed a missing version");
        } catch (PackageException x) {
            assertEquals(PackageException.Kind.NO_PACKAGE_FOUND, x.kind);
        }
    }

    @Test
    public void installsTheHalvesOfAnAddonAsOnePackage() throws Exception {
        project(300, "Frontline",
                file(31, "Frontline_BP_v1.2.mcpack", 1, "\"1.21.130\"", "2026-01-01T00:00:00Z"),
                file(32, "Frontline_RP_v1.2.mcpack", 1, "\"1.21.130\"", "2026-01-01T00:10:00Z"));
        serve(31, "Frontline_BP_v1.2.mcpack", U1);
        serve(32, "Frontline_RP_v1.2.mcpack", U2);
        PackageEngine.Plan plan = engine("1.21.130").install(Collections.singletonList("curseforge.com/300@31.0.0"), false,
                new Cancel(), listener);
        assertEquals(1, plan.install.size());
        assertTrue(new File(ws, GAME + "/behavior_packs/" + U1 + "/manifest.json").isFile());
        assertTrue(new File(ws, GAME + "/behavior_packs/" + U2 + "/manifest.json").isFile());
    }

    @Test
    public void gameLinesAndVersions() {
        List<long[]> lines = CurseForge.gameLines(Arrays.asList("26.62", "1.21.131", "1.21.130", "Bedrock", "1.20"));
        assertEquals(3, lines.size());
        assertEquals("[26, 60]", Arrays.toString(lines.get(0)));
        assertEquals("[21, 130]", Arrays.toString(lines.get(1)));
        assertEquals("[20, 0]", Arrays.toString(lines.get(2)));
        assertEquals("[21, 130]", Arrays.toString(CurseForge.parseClientGame("1.21.13001.0")));
        assertNull(CurseForge.parseClientGame("2.0"));
        assertEquals("7.0.0", CurseForge.fileVersion(7, 1));
        assertEquals("7.0.0-beta", CurseForge.fileVersion(7, 2));
        assertEquals("7.0.0-alpha", CurseForge.fileVersion(7, 3));
        assertTrue(CurseForge.is("CurseForge.com/12"));
        assertTrue(!CurseForge.is("curseforge.com/012"));
    }

    @Test
    public void fileGroups() {
        List<CurseForge.FileInfo> files = new ArrayList<>();
        files.add(info(1, "Furniture Lite.mcpack", 0));
        files.add(info(2, "Furniture Full.mcpack", 60));
        files.add(info(3, "Cars_B.mcpack", 0));
        files.add(info(4, "Cars_R.mcpack", 600));
        files.add(info(5, "Ships BP.mcpack", 0));
        files.add(info(6, "Ships RP.mcpack", 3600));
        Map<Long, List<Long>> groups = CurseForge.fileGroups(files);
        assertEquals(Arrays.asList(3L, 4L), groups.get(3L));
        assertEquals(Arrays.asList(3L, 4L), groups.get(4L));
        assertNull(groups.get(1L));
        assertNull(groups.get(5L));
    }

    private static CurseForge.FileInfo info(long id, String name, long date) {
        CurseForge.FileInfo f = new CurseForge.FileInfo();
        f.id = id;
        f.fileName = name;
        f.releaseType = 1;
        f.date = 1_700_000_000L + date;
        return f;
    }
}
