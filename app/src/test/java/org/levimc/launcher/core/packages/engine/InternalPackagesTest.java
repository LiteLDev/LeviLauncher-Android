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
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import okhttp3.OkHttpClient;

/**
 * The packages lip and the launchers define themselves: the virtual games (github.com/LiteLDev/minecraft and
 * github.com/LiteLDev/bds), bare names in deps, content packages (levimc.internal/...) that resolve only from the
 * workspace, modpack entries with several mcmod assets, and a Bedrock layout beside the workspace (the shared
 * games/com.mojang of instances without version isolation).
 */
public class InternalPackagesTest {
    private static final String PLATFORM = "android-arm64";
    private static final String PACK_UUID = "0a1b2c3d-0000-4000-8000-00000000000a";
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

    /** An engine of an instance whose every network request fails (and is counted). */
    private PackageEngine engine(File ws, BedrockLayout layout) throws IOException {
        OkHttpClient offline = new OkHttpClient.Builder().addInterceptor(chain -> {
            requests.incrementAndGet();
            throw new IOException("no network in this test: " + chain.request().url());
        }).build();
        return new PackageEngine(ws, new Config(tmp.newFolder(), new File(tmp.getRoot(), "cache")), offline, PLATFORM, null,
                layout, "1.21.132.01");
    }

    /** A local package folder: lip.toml (id, version, entry) and files (path, content as String or byte[]). */
    private String pkg(String dir, String id, String version, String entry, Object... files) throws Exception {
        File d = new File(tmp.getRoot(), dir);
        d.mkdirs();
        Files.write(new File(d, "lip.toml").toPath(), TestHttps.toml(id, version, entry).getBytes(StandardCharsets.UTF_8));
        for (int i = 0; i < files.length; i += 2) {
            File f = new File(d, (String) files[i]);
            f.getParentFile().mkdirs();
            Object c = files[i + 1];
            Files.write(f.toPath(), c instanceof byte[] ? (byte[]) c : ((String) c).getBytes(StandardCharsets.UTF_8));
        }
        return d.getPath();
    }

    private static byte[] mod(String name, String file) throws Exception {
        return BedrockContentTest.zip("manifest.json", "{\"name\": \"" + name + "\", \"type\": \"preload-native\", \"entry\": \"lib.so\"}",
                "lib.so", file);
    }

    private static byte[] pack(String uuid) throws Exception {
        return BedrockContentTest.zip("manifest.json", "{\"header\": {\"uuid\": \"" + uuid + "\", \"version\": [1, 0, 0]},"
                + " \"modules\": [{\"type\": \"data\"}]}", "main.js", "js");
    }

    private void install(PackageEngine e, String source) throws PackageException {
        e.install(Collections.singletonList(source), false, new Cancel(), quiet);
    }

    @Test
    public void bareDependencyKeysAreRepositoriesOfLiteLDev() throws Exception {
        assertEquals("github.com/LiteLDev/LeviLamina", Source.expandBare("LeviLamina"));
        assertEquals("github.com/LiteLDev/bds#x@1.0.0", Source.expandBare("bds#x@1.0.0"));
        assertEquals("github.com/a/b", Source.expandBare("github.com/a/b"));
        assertEquals("@modpack", Source.expandBare("@modpack"));
        Manifest m = Manifest.parseToml(TestHttps.toml("example.com/p", "1.0.0",
                "deps = { \"LeviLamina#client\" = \"1.4.0\", minecraft = \"1.21.132\", \"github.com/a/b\" = \"*\" }")
                .getBytes(StandardCharsets.UTF_8));
        Manifest.Entry e = m.entry("", "client", PLATFORM);
        assertEquals(Arrays.asList("github.com/LiteLDev/LeviLamina#client", "github.com/LiteLDev/minecraft", "github.com/a/b"),
                new java.util.ArrayList<>(e.deps.keySet()));
        // The package file itself keeps what was written.
        assertTrue(m.json.toString().contains("\"LeviLamina#client\""));
    }

    @Test
    public void theServerIsVirtualAndNeverFetched() throws Exception {
        assertTrue(GameDependency.isBds("GitHub.com/LiteLDev/BDS#x"));
        assertFalse(GameDependency.isBds("github.com/LiteLDev/minecraft"));
        assertTrue(GameDependency.isGame("github.com/LiteLDev/bds"));
        File ws = tmp.newFolder("ws");
        String p = pkg("p", "example.com/p", "1.0.0", "deps = { bds = \"1.21.0\" }");
        try {
            install(engine(ws, null), p);
            fail("installed a package that needs the server");
        } catch (PackageException e) {
            assertEquals(PackageException.Kind.UNSATISFIABLE, e.kind);
            assertTrue(e.getMessage(), e.getMessage().contains("dedicated server"));
        }
        assertEquals(0, requests.get());
    }

    @Test
    public void contentPackagesResolveFromTheWorkspaceOnly() throws Exception {
        File ws = tmp.newFolder("ws");
        BedrockLayout layout = BedrockLayout.gameData("games/com.mojang");
        String internal = "levimc.internal/mcpack/" + PACK_UUID;
        String modpack = pkg("modpack", "modpack.local/m", "1.0.0",
                "deps = { \"@modpack\" = \"*\", \"" + internal + "\" = \"1.0.0\" }\nassets = [{ type = \"self\", place = [{ src = \"a.txt\", dest = \"a.txt\" }] }]",
                "a.txt", "a");
        try {
            install(engine(ws, layout), modpack);
            fail("installed a modpack whose content is not installed");
        } catch (PackageException e) {
            assertEquals(PackageException.Kind.UNSATISFIABLE, e.kind);
            assertTrue(e.getMessage(), e.getMessage().contains("never downloaded"));
        }
        try {
            install(engine(ws, layout), internal);
            fail("installed a content package by its id");
        } catch (PackageException e) {
            assertEquals(PackageException.Kind.NO_PACKAGE_FOUND, e.kind);
        }
        assertEquals(0, requests.get());

        String content = pkg("content", internal, "1.0.0", "assets = [{ type = \"mcpack\", src = \"content.mcpack\" }]",
                "content.mcpack", pack(PACK_UUID));
        install(engine(ws, layout), content);
        install(engine(ws, layout), modpack);
        assertTrue(new File(ws, "games/com.mojang/behavior_packs/" + PACK_UUID + "/main.js").isFile());
        assertTrue(new File(ws, "a.txt").isFile());
        assertEquals(0, requests.get());
    }

    @Test
    public void aModpackEntryHasAModPerMcmodAsset() throws Exception {
        String head = "deps = { \"@modpack\" = \"*\" }\n";
        String two = "assets = [{ type = \"mcmod\", src = \"a.mcmod\" }, { type = \"mcmod\", src = \"b.mcmod\" }]";
        Manifest.parseToml(TestHttps.toml("modpack.local/m", "1.0.0", head + two).getBytes(StandardCharsets.UTF_8));
        try {
            Manifest.parseToml(TestHttps.toml("example.com/m", "1.0.0", two).getBytes(StandardCharsets.UTF_8));
            fail("accepted two mcmod assets in a package that is no modpack");
        } catch (PackageException expected) {
            // one mod per package
        }
        File ws = tmp.newFolder("ws");
        install(engine(ws, null), pkg("m", "modpack.local/m", "1.0.0", head + two, "a.mcmod", mod("A", "a"), "b.mcmod", mod("B", "b")));
        assertEquals("a", new String(Files.readAllBytes(new File(ws, "mods/A/lib.so").toPath()), StandardCharsets.UTF_8));
        assertEquals("b", new String(Files.readAllBytes(new File(ws, "mods/B/lib.so").toPath()), StandardCharsets.UTF_8));
        PackageEngine.Installed m = engine(ws, null).state().packages.get(0);
        assertEquals(Arrays.asList("A", "B"), Resolver.modNames(m.files));

        // Two mcmod assets of one mod name are refused before anything changes.
        File other = tmp.newFolder("other");
        try {
            install(engine(other, null), pkg("same", "modpack.local/same", "1.0.0", head + two, "a.mcmod", mod("A", "a"), "b.mcmod", mod("A", "b")));
            fail("installed two mods of one name");
        } catch (PackageException e) {
            assertEquals(PackageException.Kind.INVALID_PACKAGE, e.kind);
        }
        assertFalse(new File(other, "mods/A").exists());
    }

    @Test
    public void anotherArchiveOfTheSameVersionIsInstalledAgain() throws Exception {
        File ws = tmp.newFolder("ws");
        String id = "levimc.internal/mcmod/Cool";
        String entry = "assets = [{ type = \"mcmod\", src = \"content.mcmod\" }]";
        String first = pkg("first", id, "0.0.0", entry, "content.mcmod", mod("Cool", "one"));
        String second = pkg("second", id, "0.0.0", entry, "content.mcmod", mod("Cool", "two"));
        install(engine(ws, null), first);
        PackageEngine e = engine(ws, null);
        e.update(Collections.singletonList(second), false, new Cancel(), quiet);
        assertEquals("two", new String(Files.readAllBytes(new File(ws, "mods/Cool/lib.so").toPath()), StandardCharsets.UTF_8));
        List<PackageEngine.Installed> state = engine(ws, null).state().packages;
        assertEquals(1, state.size());
        assertEquals(Source.fileUri(second), state.get(0).source);
    }

    @Test
    public void aPackageReplacesTheContentPackageOfItsMod() throws Exception {
        File ws = tmp.newFolder("ws");
        install(engine(ws, null), pkg("content", "levimc.internal/mcmod/Cool", "0.0.0",
                "assets = [{ type = \"mcmod\", src = \"content.mcmod\" }]", "content.mcmod", mod("Cool", "hand")));
        install(engine(ws, null), pkg("real", "example.com/cool", "1.0.0",
                "assets = [{ type = \"mcmod\", src = \"cool.mcmod\" }]", "cool.mcmod", mod("Cool", "real")));
        List<PackageEngine.Installed> state = engine(ws, null).state().packages;
        assertEquals(1, state.size());
        assertEquals("example.com/cool", state.get(0).id);
        assertEquals("real", new String(Files.readAllBytes(new File(ws, "mods/Cool/lib.so").toPath()), StandardCharsets.UTF_8));

        // The other way round, a content package does not push out a package.
        try {
            install(engine(ws, null), pkg("again", "levimc.internal/mcmod/Cool", "0.0.1",
                    "assets = [{ type = \"mcmod\", src = \"content.mcmod\" }]", "content.mcmod", mod("Cool", "hand")));
            fail("replaced a package by content");
        } catch (PackageException e) {
            assertEquals(PackageException.Kind.UNSATISFIABLE, e.kind);
        }
    }

    @Test
    public void aLayoutBesideTheWorkspace() throws Exception {
        File ws = tmp.newFolder("instances", "ws");
        BedrockLayout shared = BedrockLayout.gameData("../shared/games/com.mojang");
        String content = pkg("content", "levimc.internal/mcpack/" + PACK_UUID, "1.0.0",
                "assets = [{ type = \"mcpack\", src = \"content.mcpack\" }]", "content.mcpack", pack(PACK_UUID));
        install(engine(ws, shared), content);
        File installed = new File(tmp.getRoot(), "instances/shared/games/com.mojang/behavior_packs/" + PACK_UUID + "/main.js");
        assertTrue(installed.isFile());
        assertEquals("../shared/games/com.mojang/behavior_packs/" + PACK_UUID + "/main.js",
                engine(ws, shared).state().packages.get(0).files.get(1));
        engine(ws, shared).uninstall(Collections.singletonList("levimc.internal/mcpack/" + PACK_UUID), false, new Cancel(), quiet);
        assertFalse(installed.exists());
        assertTrue(new File(tmp.getRoot(), "instances/ws").isDirectory());
        // The directories of the layout (and those above them) are never removed.
        assertTrue(new File(tmp.getRoot(), "instances/shared/games/com.mojang/behavior_packs").isDirectory());
        assertFalse(new File(tmp.getRoot(), "instances/shared/games/com.mojang/behavior_packs/" + PACK_UUID).exists());
    }

    @Test
    public void sharedContentUsesTheGameRootEvenThroughAStorageAlias() throws Exception {
        File ws = tmp.newFolder("instances", "ws");
        File game = tmp.newFolder("app-data", "games", "com.mojang");
        java.nio.file.Path alias = tmp.getRoot().toPath().resolve("android-user");
        Files.createSymbolicLink(alias, new File(tmp.getRoot(), "app-data").toPath());
        BedrockLayout shared = BedrockLayout.gameData("../../android-user/games/com.mojang");
        String content = pkg("content", "levimc.internal/mcpack/" + PACK_UUID, "1.0.0",
                "assets = [{ type = \"mcpack\", src = \"content.mcpack\" }]", "content.mcpack", pack(PACK_UUID));
        PackageEngine engine = engine(ws, shared);
        install(engine, content);
        assertTrue(new File(game, "behavior_packs/" + PACK_UUID + "/main.js").isFile());
        engine.uninstall(Collections.singletonList("levimc.internal/mcpack/" + PACK_UUID), false, new Cancel(), quiet);
        assertFalse(new File(game, "behavior_packs/" + PACK_UUID).exists());
    }

    @Test
    public void directImportRollsBackFilesAndOwnershipOnConflict() throws Exception {
        File ws = tmp.newFolder("ws");
        PackageEngine engine = engine(ws, null);
        String id = "levimc.internal/mcmod/Hand";
        install(engine, pkg("content", id, "1.0.0",
                "assets = [{ type = \"mcmod\", src = \"content.mcmod\" }]", "content.mcmod", mod("Hand", "hand")));
        File update = tmp.newFolder("direct-import");
        Files.write(new File(update, "lib.so").toPath(), "updated".getBytes(StandardCharsets.UTF_8));
        Files.write(new File(update, "z").toPath(), "conflict".getBytes(StandardCharsets.UTF_8));
        Files.createDirectory(new File(ws, "mods/Hand/z").toPath());
        try {
            engine.importLocalMod("Hand", update, path -> true, new Cancel(), quiet);
            fail("import should fail on the directory");
        } catch (PackageException e) {
            assertEquals(PackageException.Kind.CONFLICT, e.kind);
        }
        assertEquals(id, engine.state().packages.get(0).id);
        assertEquals("hand", new String(Files.readAllBytes(new File(ws, "mods/Hand/lib.so").toPath()), StandardCharsets.UTF_8));
        assertFalse(PackageEngine.hasJournal(ws));
    }

    @Test
    public void onlyTheDirectoriesOfTheLayoutBesideTheWorkspace() {
        List<String> roots = Journal.outsideRoots(BedrockLayout.gameData("../shared/games/com.mojang"));
        assertEquals(Arrays.asList("../shared/games/com.mojang/behavior_packs", "../shared/games/com.mojang/resource_packs",
                "../shared/games/com.mojang/skin_packs", "../shared/games/com.mojang/minecraftWorlds"), roots);
        assertTrue(Journal.outsideRoots(BedrockLayout.gameData("games/com.mojang")).isEmpty());
        assertTrue(Journal.outsideRoots(BedrockLayout.gameData("../a/../b")).isEmpty());

        assertTrue(Journal.safe("mods/a/b", roots));
        assertTrue(Journal.safe("../shared/games/com.mojang/behavior_packs/" + PACK_UUID + "/manifest.json", roots));
        assertTrue(Journal.safe("../shared/games/com.mojang/minecraftWorlds/W/level.dat", roots));
        assertFalse(Journal.safe("../../etc/x", roots));
        assertFalse(Journal.safe("../shared/games/com.mojang/behavior_packs/../../x", roots));
        assertFalse(Journal.safe("../shared/games/com.mojang/behavior_packs/x/../../../../y", roots));
        assertFalse(Journal.safe("../shared/games/com.mojang/behavior_packs", roots)); // the root itself
        assertFalse(Journal.safe("../shared/games", roots)); // above it
        assertFalse(Journal.safe("../shared/games/com.mojang/behavior_packs_x/a", roots));
        assertFalse(Journal.safe("..", roots));
        assertFalse(Journal.safe("../x", Collections.<String>emptyList()));
        assertFalse(Journal.safe("mods/../../x", roots));
        assertFalse(Journal.safe("/abs", roots));
    }

    @Test
    public void recoveryIgnoresRecordsOutsideTheLayout() throws Exception {
        File ws = tmp.newFolder("instances", "ws");
        File shared = new File(tmp.getRoot(), "instances/shared/games/com.mojang/behavior_packs/x");
        shared.mkdirs();
        File inRoot = new File(shared, "manifest.json"), victim = new File(tmp.getRoot(), "instances/victim.txt");
        File escaped = new File(tmp.getRoot(), "escaped.txt");
        for (File f : new File[] {inRoot, victim, escaped}) Files.write(f.toPath(), "x".getBytes(StandardCharsets.UTF_8));
        File lip = new File(ws, ".lip");
        lip.mkdirs();
        // An operation interrupted before its commit is undone: its created files are deleted, but only where it may write.
        String journal = "{\"op\":\"Begin\",\"path\":\"\"}\n"
                + "{\"op\":\"CreateFile\",\"path\":\"../victim.txt\"}\n"
                + "{\"op\":\"CreateFile\",\"path\":\"../shared/games/com.mojang/behavior_packs/../../../../../escaped.txt\"}\n"
                + "{\"op\":\"CreateDirectory\",\"path\":\"../shared/games/com.mojang/behavior_packs\"}\n"
                + "{\"op\":\"CreateFile\",\"path\":\"../shared/games/com.mojang/behavior_packs/x/manifest.json\"}\n";
        Files.write(new File(lip, "journal").toPath(), journal.getBytes(StandardCharsets.UTF_8));
        PackageEngine e = new PackageEngine(ws, new Config(new File(tmp.getRoot(), "config"), new File(tmp.getRoot(), "cache")),
                new OkHttpClient(), PLATFORM, null, BedrockLayout.gameData("../shared/games/com.mojang"));
        assertTrue(e.recover(new Cancel(), quiet));
        assertTrue(victim.isFile());
        assertTrue(escaped.isFile());
        assertFalse(inRoot.exists()); // the record inside the layout was undone
        assertTrue(shared.getParentFile().isDirectory()); // and the layout's directory stays
        assertFalse(PackageEngine.hasJournal(ws));
    }

    @Test
    public void adoptionRecordsContentWithoutChangingFiles() throws Exception {
        File ws = tmp.newFolder("ws");
        File hand = new File(ws, "mods/Hand/lib.so");
        hand.getParentFile().mkdirs();
        Files.write(hand.toPath(), "hand".getBytes(StandardCharsets.UTF_8));
        String content = pkg("content", "levimc.internal/mcmod/Hand", "0.0.0",
                "assets = [{ type = \"mcmod\", src = \"content.mcmod\" }]", "content.mcmod", mod("Hand", "hand"));
        List<PackageEngine.Adoption> found = Collections.singletonList(
                new PackageEngine.Adoption(Source.fileUri(content), Collections.singletonList("mods/Hand/lib.so")));
        assertEquals(Collections.singletonList("levimc.internal/mcmod/Hand"), engine(ws, null).adopt(found, new Cancel(), quiet));
        assertEquals(Collections.emptyList(), engine(ws, null).adopt(found, new Cancel(), quiet)); // idempotent
        PackageEngine.Installed p = engine(ws, null).state().packages.get(0);
        assertTrue(p.explicit);
        assertEquals(Collections.singletonList("mods/Hand/lib.so"), p.files);
        assertEquals("hand", new String(Files.readAllBytes(hand.toPath()), StandardCharsets.UTF_8));
        // An operation keeps it, offline, and its uninstall removes the files it adopted.
        engine(ws, null).uninstall(Collections.singletonList("levimc.internal/mcmod/Hand"), false, new Cancel(), quiet);
        assertFalse(hand.exists());
        assertEquals(0, requests.get());
    }

    @Test
    public void directImportReleasesLocalOwnershipWithoutDeletingFiles() throws Exception {
        File ws = tmp.newFolder("ws");
        PackageEngine e = engine(ws, null);
        String content = pkg("content", "levimc.internal/mcmod/Hand", "1.0.0",
                "assets = [{ type = \"mcmod\", src = \"content.mcmod\" }]", "content.mcmod", mod("Hand", "hand"));
        install(e, content);
        File manifest = new File(ws, "mods/Hand/manifest.json");
        File disabled = new File(ws, "mods/Hand/manifest.json.close");
        Files.move(manifest.toPath(), disabled.toPath());
        File config = new File(ws, "mods/Hand/settings.json");
        Files.write(config.toPath(), "user".getBytes(StandardCharsets.UTF_8));
        File update = tmp.newFolder("direct-import");
        Files.write(new File(update, "lib.so").toPath(), "updated".getBytes(StandardCharsets.UTF_8));
        Files.write(new File(update, "manifest.json").toPath(), "{}".getBytes(StandardCharsets.UTF_8));
        Files.write(new File(update, "settings.json").toPath(), "default".getBytes(StandardCharsets.UTF_8));
        assertTrue(e.importLocalMod("Hand", update, path -> !path.equals("settings.json"), new Cancel(), quiet));
        assertTrue(e.state().packages.isEmpty());
        assertTrue(disabled.isFile());
        assertFalse(manifest.exists());
        assertEquals("{}", new String(Files.readAllBytes(disabled.toPath()), StandardCharsets.UTF_8));
        assertEquals("updated", new String(Files.readAllBytes(new File(ws, "mods/Hand/lib.so").toPath()), StandardCharsets.UTF_8));
        assertEquals("user", new String(Files.readAllBytes(config.toPath()), StandardCharsets.UTF_8));
        for (String name : Arrays.asList("Name With Spaces", "Sodium+")) {
            File library = new File(ws, "mods/" + name + "/lib.so");
            Files.createDirectories(library.getParentFile().toPath());
            Files.write(library.toPath(), "old".getBytes(StandardCharsets.UTF_8));
            assertTrue(e.importLocalMod(name, update, path -> true, new Cancel(), quiet));
            assertEquals("updated", new String(Files.readAllBytes(library.toPath()), StandardCharsets.UTF_8));
        }
    }

    @Test
    public void directImportCannotReleaseRealOrRequiredPackages() throws Exception {
        File ws = tmp.newFolder("ws");
        PackageEngine e = engine(ws, null);
        String entry = "assets = [{ type = \"mcmod\", src = \"content.mcmod\" }]";
        install(e, pkg("real", "example.com/real", "1.0.0", entry, "content.mcmod", mod("Real", "real")));
        File update = tmp.newFolder("direct-import");
        Files.write(new File(update, "lib.so").toPath(), "updated".getBytes(StandardCharsets.UTF_8));
        assertFalse(e.importLocalMod("Real", update, path -> true, new Cancel(), quiet));
        String internal = "levimc.internal/mcmod/Hand";
        install(e, pkg("content", internal, "1.0.0", entry, "content.mcmod", mod("Hand", "hand")));
        install(e, pkg("dependent", "example.com/dependent", "1.0.0", "deps = { \"" + internal + "\" = \"1.0.0\" }"));
        assertFalse(e.importLocalMod("Hand", update, path -> true, new Cancel(), quiet));
        assertEquals(3, e.state().packages.size());
        assertTrue(new File(ws, "mods/Real/lib.so").isFile());
        assertTrue(new File(ws, "mods/Hand/lib.so").isFile());
    }

    @Test
    public void uninstallRemovesDisabledManifestButKeepsUserFiles() throws Exception {
        File ws = tmp.newFolder("ws");
        PackageEngine e = engine(ws, null);
        String id = "example.com/real";
        install(e, pkg("real", id, "1.0.0", "assets = [{ type = \"mcmod\", src = \"content.mcmod\" }]",
                "content.mcmod", mod("Real", "real")));
        File manifest = new File(ws, "mods/Real/manifest.json");
        File disabled = new File(ws, "mods/Real/manifest.json.close");
        Files.move(manifest.toPath(), disabled.toPath());
        File config = new File(ws, "mods/Real/settings.json");
        Files.write(config.toPath(), "user".getBytes(StandardCharsets.UTF_8));
        e.uninstall(Collections.singletonList(id), false, new Cancel(), quiet);
        assertFalse(disabled.exists());
        assertFalse(new File(ws, "mods/Real/lib.so").exists());
        assertTrue(config.isFile());
        assertTrue(e.state().packages.isEmpty());
    }

}
