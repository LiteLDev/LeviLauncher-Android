package org.levimc.launcher.core.packages;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import com.google.gson.JsonArray;

import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.levimc.lip.Cancel;
import org.levimc.lip.ErrorCodes;
import org.levimc.lip.LipException;
import org.levimc.lip.engine.Engine;
import org.levimc.lip.engine.EngineFactory;
import org.levimc.lip.engine.EngineOptions;
import org.levimc.lip.engine.InstalledPackage;
import org.levimc.lip.engine.OperationOptions;
import org.levimc.lip.host.Confirmer;
import org.levimc.lip.host.Host;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import okhttp3.OkHttpClient;

/** Bedrock content assets (lip-workspace(7), "Bedrock content") via AndroidAssetHandler and lip-sdk Engine. */
public class BedrockContentTest {
    private static final String GAME = "internal/games/com.mojang";
    private static final String BP_UUID = "0a1b2c3d-0000-4000-8000-00000000000a", RP_UUID = "0A1B2C3D-0000-4000-8000-00000000000B";
    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();
    private File ws;
    private Engine engine;

    @Before
    public void setUp() throws Exception {
        ws = tmp.newFolder("ws");
        engine = engine(BedrockLayout.gameData(GAME));
    }

    private Engine engine(BedrockLayout layout) throws Exception {
        Host host = AndroidLipHost.create(
                "android-arm64",
                new File(tmp.getRoot(), "config"),
                new File(tmp.getRoot(), "cache"),
                new File(tmp.getRoot(), "data"),
                new OkHttpClient(),
                layout,
                null,
                Listener.NONE,
                Confirmer.UNATTENDED);
        EngineOptions opts = new EngineOptions("client", "android-arm64", null, true, Collections.singletonList("mods"));
        return EngineFactory.open(ws, opts, host);
    }

    private static String toml(String id, String version, String entry) {
        return "format = 4\nid = \"" + id + "\"\nversion = \"" + version + "\"\n"
                + "[[variants.\"\"]]\nside = \"client\"\nplatform = \"android-arm64\"\n" + entry + "\n";
    }

    /** A ZIP of (name, content) pairs; content is a String or a byte[]. */
    static byte[] zip(Object... nameContent) throws Exception {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        try (ZipOutputStream z = new ZipOutputStream(b)) {
            for (int i = 0; i < nameContent.length; i += 2) {
                z.putNextEntry(new ZipEntry((String) nameContent[i]));
                Object c = nameContent[i + 1];
                z.write(c instanceof byte[] ? (byte[]) c : ((String) c).getBytes(StandardCharsets.UTF_8));
            }
        }
        return b.toByteArray();
    }

    private static String manifest(String uuid, String... moduleTypes) {
        StringBuilder m = new StringBuilder("{\n  // a comment\n  \"format_version\": 2,\n  \"header\": { \"name\": \"P\", \"uuid\": \"" + uuid
                + "\", \"version\": [1, 2, 3], },\n  \"modules\": [");
        for (String t : moduleTypes) m.append("{ \"type\": \"").append(t).append("\", \"uuid\": \"").append(uuid).append("\" },");
        return m.append("]\n}").toString();
    }

    /** A ZIP package file with lip.toml (one client entry with {@code entry}) and files; returns its path. */
    private String pkg(String name, String entry, Object... files) throws Exception {
        Object[] all = new Object[files.length + 2];
        all[0] = "lip.toml";
        all[1] = toml("modpack.local/" + name, "1.0.0", entry);
        System.arraycopy(files, 0, all, 2, files.length);
        File f = new File(tmp.getRoot(), name + ".zip");
        Files.write(f.toPath(), zip(all));
        return f.getPath();
    }

    private void write(String path, String content) throws Exception {
        File f = new File(ws, path);
        f.getParentFile().mkdirs();
        Files.write(f.toPath(), content.getBytes(StandardCharsets.UTF_8));
    }

    private String read(String path) throws Exception {
        return new String(Files.readAllBytes(new File(ws, path).toPath()), StandardCharsets.UTF_8);
    }

    private JsonArray packList(String world, String file) throws Exception {
        return Bedrock.lenientArray(Files.readAllBytes(new File(ws, GAME + "/minecraftWorlds/" + world + "/" + file).toPath()));
    }

    private void install(String s) throws LipException {
        engine.install(Collections.singletonList(s), new OperationOptions(false, false, false), new Cancel());
    }

    private static LipException failure(String code, ThrowingCall call) throws Exception {
        try {
            call.run();
        } catch (LipException e) {
            if (code != null) assertEquals(e.getMessage(), code, e.code());
            return e;
        }
        fail("expected LipException " + code);
        return null;
    }

    private interface ThrowingCall {
        void run() throws Exception;
    }

    @Test
    public void installsEmbeddedPacksAndWorldsAndActivatesPacks() throws Exception {
        write(GAME + "/minecraftWorlds/old/level.dat", "old");
        write(GAME + "/minecraftWorlds/old/world_behavior_packs.json", "[ // kept\n { \"pack_id\": \"other\", \"version\": [1, 0, 0] },\n]");
        byte[] pack = zip("manifest.json", manifest(BP_UUID, "data", "resources"), "texts/en_US.lang", "x");
        byte[] world = zip("level.dat", "new", "db/CURRENT", "c");
        String p = pkg("mp", "assets = [{ type = \"mcpack\", src = \"content/packs/p.mcpack\" },"
                        + " { type = \"mcworld\", src = \"content/worlds/My World.mcworld\" }]",
                "content/packs/p.mcpack", pack, "content/worlds/My World.mcworld", world);
        install(p);

        String bp = GAME + "/behavior_packs/" + BP_UUID + "/", rp = GAME + "/resource_packs/" + BP_UUID + "/";
        assertEquals("x", read(bp + "texts/en_US.lang"));
        assertEquals("x", read(rp + "texts/en_US.lang"));
        assertEquals("new", read(GAME + "/minecraftWorlds/My World/level.dat"));
        // World files are not owned; pack files are.
        List<InstalledPackage> pkgs = engine.packages(new Cancel());
        assertEquals(1, pkgs.size());
        assertTrue(pkgs.get(0).files().contains(bp + "manifest.json"));
        for (String f : pkgs.get(0).files()) assertFalse(f, f.contains("minecraftWorlds"));
        assertFalse(new File(ws, "content").exists());

        JsonArray old = packList("old", "world_behavior_packs.json");
        assertEquals(2, old.size());
        assertEquals("other", old.get(0).getAsJsonObject().get("pack_id").getAsString());
        assertEquals(BP_UUID, old.get(1).getAsJsonObject().get("pack_id").getAsString());
        assertEquals("[1,2,3]", old.get(1).getAsJsonObject().get("version").toString());
        assertEquals(1, packList("My World", "world_resource_packs.json").size());

        engine.uninstall(Collections.singletonList("modpack.local/mp"), new OperationOptions(false, false, false), new Cancel());
        assertFalse(new File(ws, bp).exists());
        assertTrue(new File(ws, GAME + "/minecraftWorlds/My World/level.dat").exists());
        assertEquals(1, packList("old", "world_behavior_packs.json").size());
        assertEquals(0, packList("My World", "world_resource_packs.json").size());
    }

    @Test
    public void namesWorldsByLevelNameAndKeepsExistingOnes() throws Exception {
        write(GAME + "/minecraftWorlds/Taken/level.dat", "mine");
        byte[] taken = zip("w/level.dat", "theirs", "w/levelname.txt", "\uFEFFTaken\nsecond line");
        byte[] named = zip("level.dat", "n", "levelname.txt", "  a/b?  ");
        String p = pkg("w", "assets = [{ type = \"mcworld\", src = \"t.mcworld\" }, { type = \"mcworld\", src = \"n.mcworld\" }]",
                "t.mcworld", taken, "n.mcworld", named);
        install(p);
        assertEquals("mine", read(GAME + "/minecraftWorlds/Taken/level.dat"));
        assertEquals("n", read(GAME + "/minecraftWorlds/a_b_/level.dat"));
        assertEquals("My World", Bedrock.worldName("", "content/worlds/My World.mcworld"));
        assertEquals("w", Bedrock.worldName(" ", "https://example.com/d/w.mcworld?x=1"));
        assertEquals("world", Bedrock.worldName(null, ""));
    }

    @Test
    public void installsAddonsAndEmbeddedMods() throws Exception {
        byte[] nested = zip("sub/manifest.json", manifest(RP_UUID, "resources"), "sub/a.png", "a");
        byte[] addon = zip("one.mcpack", nested, "dir/manifest.json", manifest(BP_UUID, "script"), "dir/main.js", "js",
                "dir/inner/manifest.json", manifest(RP_UUID, "resources"));
        byte[] mod = zip("manifest.json", "{\"name\": \"Embedded\", \"entry\": \"e.so\"}", "e.so", "so");
        String p = pkg("a", "assets = [{ type = \"mcaddon\", src = \"a.mcaddon\" }, { type = \"mcmod\", src = \"m.zip\" }]",
                "a.mcaddon", addon, "m.zip", mod);
        install(p);
        String rp = RP_UUID.toLowerCase(Locale.ROOT);
        assertEquals("a", read(GAME + "/resource_packs/" + rp + "/a.png"));
        assertEquals("js", read(GAME + "/behavior_packs/" + BP_UUID + "/main.js"));
        assertTrue(new File(ws, GAME + "/behavior_packs/" + BP_UUID + "/inner/manifest.json").exists());
        assertEquals("so", read("mods/Embedded/e.so"));
    }

    @Test
    public void failsWithoutChangesOnABadSrc() throws Exception {
        String missing = pkg("m", "assets = [{ type = \"mcpack\", src = \"content/packs/none.mcpack\" }]");
        assertTrue(failure(ErrorCodes.ERR_PKG_INVALID_PACKAGE, () -> install(missing)).getMessage().contains("none.mcpack"));
        String notZip = pkg("n", "assets = [{ type = \"mcworld\", src = \"w.mcworld\" }]", "w.mcworld", "plain text");
        failure(ErrorCodes.ERR_PKG_INVALID_PACKAGE, () -> install(notZip));
        String noPack = pkg("q", "assets = [{ type = \"mcpack\", src = \"p.mcpack\" }]", "p.mcpack", zip("a.txt", "a"));
        failure(ErrorCodes.ERR_PKG_INVALID_PACKAGE, () -> install(noPack));
        String[] left = ws.list();
        assertTrue(left == null || left.length == 0 || !new File(ws, GAME).exists());
    }

    @Test
    public void refusesBedrockContentWithoutALayout() throws Exception {
        engine = engine(BedrockLayout.unavailable("this instance cannot hold; turn on version isolation"));
        String p = pkg("u", "assets = [{ type = \"mcpack\", src = \"p.mcpack\" }]", "p.mcpack",
                zip("manifest.json", manifest(BP_UUID, "data")));
        assertTrue(failure(ErrorCodes.ERR_PKG_OPERATION_FAILED, () -> install(p)).getMessage().contains("version isolation"));
    }

    @Test
    public void installsEmbeddedAssetsOfADirectoryPackage() throws Exception {
        File dir = tmp.newFolder("dirpkg");
        Files.write(new File(dir, "lip.toml").toPath(), toml("modpack.local/d", "1.0.0",
                "assets = [{ type = \"mcpack\", src = \"p.mcpack\" }]").getBytes(StandardCharsets.UTF_8));
        Files.write(new File(dir, "p.mcpack").toPath(), zip("manifest.json", manifest(BP_UUID, "data")));
        install(dir.getPath());
        assertTrue(new File(ws, GAME + "/behavior_packs/" + BP_UUID + "/manifest.json").exists());
    }
}
