package org.levimc.launcher.core.packages.engine;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import okhttp3.OkHttpClient;

/** The game dependency github.com/LiteLDev/minecraft: virtual, never fetched, satisfied by the instance's game version. */
public class GameDependencyTest {
    private static final String PLATFORM = "android-arm64";
    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();
    private final AtomicInteger requests = new AtomicInteger();
    private final Listener quiet = new Listener() {
        @Override
        public void log(Level level, String message) {
        }

        @Override
        public void progress(String id, Stage stage, String pkg, long current, long total, boolean bytes) {
        }
    };

    /** A local package directory with lip.toml and a file; returns its path. */
    private String pkg(String dir, String toml) throws IOException {
        File d = tmp.newFolder(dir);
        Files.write(new File(d, "lip.toml").toPath(), toml.getBytes(StandardCharsets.UTF_8));
        Files.write(new File(d, "readme.txt").toPath(), dir.getBytes(StandardCharsets.UTF_8));
        return d.getPath();
    }

    /** An engine of an instance of gameVersion whose every network request fails (and is counted). */
    private PackageEngine engine(File ws, String gameVersion) throws IOException {
        OkHttpClient offline = new OkHttpClient.Builder().addInterceptor(chain -> {
            requests.incrementAndGet();
            throw new IOException("no network in this test: " + chain.request().url());
        }).build();
        return new PackageEngine(ws, new Config(tmp.newFolder(), new File(tmp.getRoot(), "cache")), offline, PLATFORM, null,
                null, gameVersion);
    }

    private static String modpack(String id, String clientDeps) {
        return "format = 4\nid = \"" + id + "\"\nversion = \"1.0.0\"\n"
                + "\n[[variants.\"\"]]\nside = \"client\"\nplatform = \"" + PLATFORM + "\"\n"
                + "assets = [{ type = \"self\", place = [{ src = \"readme.txt\", dest = \"" + id.replace('/', '_') + ".txt\" }] }]\n"
                + "\n[variants.\"\".deps]\n\"@modpack\" = \"*\"\n" + clientDeps;
    }

    @Test
    public void gameVersionsAsSemVer() {
        // The game dependency is the client game (ClientGame): its version a.b.c is the first of ClientGame.versions.
        assertEquals("1.21.132", ClientGame.versions("1.21.132.01").get(0));
        assertEquals("1.21.132", ClientGame.versions("1.21.132").get(0));
        assertEquals("1.26.0", ClientGame.versions("v1.26.00.5").get(0));
        assertEquals("26.10.2", ClientGame.versions(" 26.10.2.1 ").get(0));
        assertTrue(ClientGame.versions("1.21").isEmpty());
        assertTrue(ClientGame.versions("").isEmpty());
        assertTrue(ClientGame.versions(null).isEmpty());
        assertTrue(ClientGame.versions("1.21.x").isEmpty());
        assertTrue(ClientGame.versions("1.21.132-beta").isEmpty());
        assertTrue(ClientGame.satisfies("1.21.132.01", "1.21.132"));
        assertTrue(ClientGame.satisfies("1.21.132.1", ">=1.21.130 <1.22.0"));
        assertFalse(ClientGame.satisfies("1.21.131.1", "1.21.132"));
        assertFalse(ClientGame.satisfies(null, "1.21.132"));
        assertFalse(ClientGame.satisfies("1.21.132.1", "not a range"));
        assertTrue(ClientGame.isDependency("GitHub.com/liteldev/MINECRAFT"));
        assertTrue(ClientGame.isDependency("github.com/LiteLDev/minecraft#x"));
        assertFalse(ClientGame.isDependency("github.com/LiteLDev/bds"));
        assertFalse(ClientGame.isDependency("github.com/LiteLDev/minecraft-x"));
    }

    @Test
    public void satisfiedByTheGameVersionWithoutFetching() throws Exception {
        String pack = pkg("pack", modpack("example.com/pack", "\"github.com/LiteLDev/minecraft\" = \">=1.21.130\"\n"));
        File ws = tmp.newFolder("ws");
        engine(ws, "1.21.132.01").install(Collections.singletonList(pack), false, new Cancel(), quiet);
        assertTrue(new File(ws, "example.com_pack.txt").isFile());
        List<PackageEngine.Installed> installed = engine(ws, "1.21.132.01").state().packages;
        assertEquals(1, installed.size()); // the game dependency is no package of the state
        assertEquals(0, requests.get());

        // Uninstalling re-solves the workspace with the game dependency again, offline.
        engine(ws, "1.21.132.01").uninstall(Collections.singletonList("example.com/pack"), false, new Cancel(), quiet);
        assertFalse(new File(ws, "example.com_pack.txt").exists());
        assertEquals(0, requests.get());
    }

    @Test
    public void anotherGameVersionFailsClearly() throws Exception {
        String pack = pkg("pack", modpack("example.com/pack", "\"github.com/LiteLDev/minecraft\" = \"1.21.132\"\n"));
        File ws = tmp.newFolder("ws");
        try {
            engine(ws, "1.21.131.1").install(Collections.singletonList(pack), false, new Cancel(), quiet);
            fail("installed on 1.21.131");
        } catch (PackageException e) {
            assertEquals(PackageException.Kind.UNSATISFIABLE, e.kind);
            assertTrue(e.getMessage(), e.getMessage().contains("github.com/LiteLDev/minecraft 1.21.132 (needed by example.com/pack)"));
            assertTrue(e.getMessage(), e.getMessage().contains("the game of the instance is Minecraft 1.21.131.1"));
        }
        assertFalse(new File(ws, "example.com_pack.txt").exists());
        assertEquals(0, requests.get());
    }

    @Test
    public void isNoPackageToInstall() throws Exception {
        File ws = tmp.newFolder("ws");
        try {
            engine(ws, "1.21.132.1").install(Collections.singletonList("github.com/LiteLDev/minecraft"), false, new Cancel(), quiet);
            fail("installed the game");
        } catch (PackageException e) {
            assertEquals(PackageException.Kind.NO_PACKAGE_FOUND, e.kind);
        }
        String variant = pkg("variant", modpack("example.com/variant", "\"github.com/LiteLDev/minecraft#x\" = \"*\"\n"));
        try {
            engine(ws, "1.21.132.1").install(Collections.singletonList(variant), false, new Cancel(), quiet);
            fail("installed a variant of the game");
        } catch (PackageException e) {
            assertEquals(PackageException.Kind.UNSATISFIABLE, e.kind);
        }
        assertEquals(0, requests.get());
    }

    @Test
    public void dualPackageUsesItsClientEntryOnly() throws Exception {
        // A server entry (bds, LeviLamina) and a client entry (minecraft): the launcher selects the client entry.
        String toml = "format = 4\nid = \"example.com/dual\"\nversion = \"1.0.0\"\n"
                + "\n[[variants.\"\"]]\nside = \"server\"\nplatform = \"" + PLATFORM + "\"\n"
                + "assets = [{ type = \"self\", place = [{ src = \"readme.txt\", dest = \"server.txt\" }] }]\n"
                + "\n[variants.\"\".deps]\n\"@modpack\" = \"*\"\n\"github.com/LiteLDev/bds\" = \"1.21.130\"\n"
                + "\"github.com/LiteLDev/LeviLamina\" = \"1.7.0\"\n"
                + "\n[[variants.\"\"]]\nside = \"client\"\nplatform = \"" + PLATFORM + "\"\n"
                + "assets = [{ type = \"self\", place = [{ src = \"readme.txt\", dest = \"client.txt\" }] }]\n"
                + "\n[variants.\"\".deps]\n\"@modpack\" = \"*\"\n\"github.com/LiteLDev/minecraft\" = \"1.21.132\"\n";
        String dual = pkg("dual", toml);
        PackageEngine.PackageInfo info = PackageEngine.readPackage(new File(dual), PLATFORM);
        assertTrue(info.hasEntry);
        assertTrue(info.modpack);
        Map<String, String> expected = new LinkedHashMap<>();
        expected.put("github.com/LiteLDev/minecraft", "1.21.132");
        assertEquals(expected, info.deps);

        File ws = tmp.newFolder("ws");
        engine(ws, "1.21.132.1").install(Collections.singletonList(dual), false, new Cancel(), quiet);
        assertTrue(new File(ws, "client.txt").isFile());
        assertFalse(new File(ws, "server.txt").exists());
        assertEquals(0, requests.get()); // neither bds nor LeviLamina of the server entry
    }
}
