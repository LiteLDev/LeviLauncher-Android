package org.levimc.launcher.core.packages;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.levimc.launcher.core.packages.engine.BedrockLayout;
import org.levimc.launcher.core.packages.engine.Cancel;
import org.levimc.launcher.core.packages.engine.ClientGame;
import org.levimc.launcher.core.packages.engine.Config;
import org.levimc.launcher.core.packages.engine.Listener;
import org.levimc.launcher.core.packages.engine.PackageEngine;
import org.levimc.launcher.core.play.GameRelease;
import org.levimc.launcher.core.packages.engine.PackageException;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import okhttp3.OkHttpClient;

/** Exporting an instance as a modpack (LiteLDev/LeviLauncher#311, LiteLDev/lip#513). */
public class ModpackExportTest {
    private static final String GAME = "internal/games/com.mojang";
    private static final String LL = "github.com/LiteLDev/LeviLamina";
    private static final String MC = ClientGame.ID;
    /** The game version of the instance, as the launcher stores it (four parts). */
    private static final String GAME_VERSION = "1.21.132.01";
    private static final String PACK_UUID = "11111111-2222-4333-8444-555555555555";
    /** The game version of the exported instance of exportedModpackImportsOnItsGame. */
    private static final String MC_VERSION = "1.26.60.05";
    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private static void write(File root, String path, String content) throws Exception {
        File f = new File(root, path);
        f.getParentFile().mkdirs();
        Files.write(f.toPath(), content.getBytes(StandardCharsets.UTF_8));
    }

    private static String read(File root, String path) throws Exception {
        return new String(Files.readAllBytes(new File(root, path).toPath()), StandardCharsets.UTF_8);
    }

    /** An instance with LeviLamina, a remote mod (with config), a hand-added mod, a local package, a pack and a world. */
    private File instance(List<ModpackExport.Pkg> pkgs) throws Exception {
        File ws = tmp.newFolder("instance");
        write(ws, "mods/LeviLamina/LeviLamina.so", "ll");
        write(ws, "mods/Remote/remote.so", "r");
        write(ws, "mods/Remote/config/settings.json", "{\"a\": 1}");
        write(ws, "mods/Remote/config/sub/x.toml", "x = 1");
        write(ws, "mods/Remote/data/config.json", "not configuration");
        write(ws, "mods/Hand/hand.so", "h");
        write(ws, "mods/Hand/manifest.json", "{\"name\": \"Hand\", \"version\": \"0.3.0\"}");
        write(ws, "mods/Hand/config.toml", "y = 2");
        write(ws, "local/readme.txt", "local");
        write(ws, ".lip/state.json", "{}");
        write(ws, GAME + "/behavior_packs/mine/manifest.json", "{\"header\": {\"name\": \"My Pack\", \"uuid\": \"" + PACK_UUID
                + "\", \"version\": [1, 0, 0]}, \"modules\": [{\"type\": \"data\"}]}");
        write(ws, GAME + "/behavior_packs/mine/main.js", "js");
        write(ws, GAME + "/behavior_packs/theirs/manifest.json", "{\"header\": {\"uuid\": \"" + PACK_UUID.replace('1', '9')
                + "\", \"version\": [1, 0, 0]}, \"modules\": [{\"type\": \"data\"}]}");
        write(ws, GAME + "/minecraftWorlds/AbC=/level.dat", "level");
        write(ws, GAME + "/minecraftWorlds/AbC=/levelname.txt", "My World\n");
        write(ws, GAME + "/minecraftWorlds/AbC=/db/CURRENT", "db");
        write(ws, GAME + "/minecraftWorlds/notaworld/x.txt", "x");
        pkgs.add(new ModpackExport.Pkg(LL, "1.4.0+abc", false, true, Arrays.asList("mods/LeviLamina/LeviLamina.so"),
                Collections.emptyList()));
        pkgs.add(new ModpackExport.Pkg("github.com/a/remote", "2.0.0", true, true,
                Arrays.asList("mods/Remote/remote.so", GAME + "/behavior_packs/theirs/manifest.json"), Arrays.asList(LL)));
        pkgs.add(new ModpackExport.Pkg("github.com/a/implicit", "0.1.0", false, true, Collections.emptyList(), Collections.emptyList()));
        pkgs.add(new ModpackExport.Pkg("example.com/local", "1.0.0", true, false, Arrays.asList("local/readme.txt", "local/gone.txt"),
                Arrays.asList("github.com/a/implicit")));
        return ws;
    }

    private static ModpackExport.Item item(ModpackExport.Plan plan, String id) {
        for (ModpackExport.Item it : plan.items) if (it.id.equals(id)) return it;
        return null;
    }

    @Test
    public void plansWhatIsShared() throws Exception {
        List<ModpackExport.Pkg> pkgs = new ArrayList<>();
        File ws = instance(pkgs);
        ModpackExport.Plan plan = ModpackExport.plan(ws, pkgs, "android-arm64", new File(ws, GAME), GAME_VERSION);
        assertEquals("1.21.132", plan.game);
        assertEquals("1.4.0", plan.leviLamina);
        assertEquals("dependency:" + LL, plan.items.get(0).id);
        assertTrue(plan.items.get(0).required);
        assertEquals("1.4.0", plan.items.get(0).detail);
        assertTrue(item(plan, "dependency:github.com/a/remote") != null);
        assertTrue(item(plan, "dependency:github.com/a/implicit") != null); // a dependency of a bundled package
        assertNull(item(plan, "mod:Remote"));
        assertNull(item(plan, "mod:LeviLamina"));

        ModpackExport.Item config = item(plan, "config:Remote");
        assertEquals(Arrays.asList("mods/Remote/config/settings.json", "mods/Remote/config/sub/x.toml"), config.files);
        assertEquals("dependency:github.com/a/remote", config.owner);
        ModpackExport.Item hand = item(plan, "mod:Hand");
        assertEquals("0.3.0", hand.detail);
        assertEquals(Arrays.asList("mods/Hand/hand.so", "mods/Hand/manifest.json"), hand.files);
        assertEquals("mod:Hand", item(plan, "config:Hand").owner);
        assertEquals("content/mcmod/Hand.mcmod", hand.archivePath);
        assertEquals(Collections.singletonList("local/readme.txt"), item(plan, "localPackage:example.com/local").files);

        ModpackExport.Item pack = item(plan, "pack:" + PACK_UUID);
        assertEquals("My Pack", pack.name);
        assertEquals("content/mcpack/" + PACK_UUID + ".mcpack", pack.archivePath);
        assertEquals(1, countKind(plan, ModpackExport.Kind.PACK)); // the remote one is not shared
        ModpackExport.Item world = item(plan, "world:AbC=");
        assertEquals("My World", world.name);
        assertEquals("content/mcworld/AbC=.mcworld", world.archivePath);
        assertEquals(1, countKind(plan, ModpackExport.Kind.WORLD));

        // Leaving out a dependency leaves out its configuration; LeviLamina cannot be left out.
        Set<String> excluded = new HashSet<>(Arrays.asList("dependency:github.com/a/remote", "dependency:" + LL));
        List<ModpackExport.Item> chosen = plan.chosen(excluded);
        assertTrue(chosen.contains(plan.items.get(0)));
        assertFalse(chosen.contains(config));
    }

    private static int countKind(ModpackExport.Plan plan, ModpackExport.Kind kind) {
        int n = 0;
        for (ModpackExport.Item it : plan.items) if (it.kind == kind) n++;
        return n;
    }

    @Test
    public void writesThePackageFile() throws Exception {
        List<ModpackExport.Pkg> pkgs = new ArrayList<>();
        File ws = instance(pkgs);
        ModpackExport.Plan plan = ModpackExport.plan(ws, pkgs, "android-arm64", new File(ws, GAME), GAME_VERSION);
        String toml = new String(ModpackExport.manifest(plan, Collections.emptySet(),
                new ModpackExport.Meta("modpack.local/my-pack", "1.0.0", "My {{Pack}}")), StandardCharsets.UTF_8);
        assertTrue(toml, toml.contains("side = \"client\"\nplatform = \"android-arm64\""));
        assertTrue(toml, toml.contains("\"@modpack\" = \"*\"\n\"" + MC + "\" = \"1.21.132\"\n\"" + LL + "\" = \"1.4.0\""));
        assertTrue(toml, toml.contains("\"github.com/a/remote\" = \"2.0.0\""));
        assertTrue(toml, toml.contains("type = \"mcpack\"\nsrc = \"content/mcpack/" + PACK_UUID + ".mcpack\""));
        assertTrue(toml, toml.contains("type = \"mcworld\"\nsrc = \"content/mcworld/AbC=.mcworld\""));
        assertTrue(toml, toml.contains("place = [{ src = \"files/\", dest = \"\" }, { src = \"config/mcmod/\", dest = \"mods/\" }]"));
        assertTrue(toml, toml.contains("type = \"mcmod\"\nsrc = \"content/mcmod/Hand.mcmod\""));
        assertTrue(toml, toml.contains("\"mods/Hand/config.toml\","));
        assertTrue(toml, toml.contains("name = \"My {{\\\"{{\\\"}}Pack}}\""));
        assertEquals("[*]a[?][[]b]", ModpackExport.literalGlob("*a?[b]"));
        assertEquals("my-pack-2", ModpackExport.slug(" My Pack 2! "));
        assertEquals("modpack", ModpackExport.slug("我的"));

        // Without LeviLamina it is a modpack still, of the game version only.
        List<ModpackExport.Pkg> none = new ArrayList<>();
        ModpackExport.Plan content = ModpackExport.plan(ws, none, "android-arm64", new File(ws, GAME), GAME_VERSION);
        assertNull(content.leviLamina);
        String plain = new String(ModpackExport.manifest(content, Collections.emptySet(), ModpackExport.Meta.defaults("x")),
                StandardCharsets.UTF_8);
        assertTrue(plain, plain.contains("[variants.\"\".deps]\n\"@modpack\" = \"*\"\n\"" + MC + "\" = \"1.21.132\"\n"));
        assertFalse(plain, plain.contains("\"" + LL + "\""));
        try {
            ModpackExport.manifest(content, Collections.emptySet(), new ModpackExport.Meta("not a module path", "1.0.0", "x"));
            fail("accepted a bad id");
        } catch (IllegalArgumentException expected) {
            // lip's words
        }
    }

    @Test
    public void refusesAnInstanceWithoutAGameVersion() throws Exception {
        List<ModpackExport.Pkg> pkgs = new ArrayList<>();
        File ws = instance(pkgs);
        for (String unknown : new String[] {null, "", "1.21", "custom", "1.21.x.1"}) {
            ModpackExport.Plan plan = ModpackExport.plan(ws, pkgs, "android-arm64", new File(ws, GAME), unknown);
            assertNull(unknown, plan.game);
            try {
                ModpackExport.manifest(plan, Collections.emptySet(), ModpackExport.Meta.defaults("x"));
                fail("exported an instance of game version " + unknown);
            } catch (IllegalStateException expected) {
                // the dialog says pkg_modpack_export_no_game_version
            }
            try (OutputStream out = new FileOutputStream(new File(tmp.getRoot(), "refused.mcmodpack"))) {
                ModpackExport.write(plan, Collections.emptySet(), ModpackExport.Meta.defaults("x"), out, tmp.getRoot(), null, null);
                fail("wrote an instance of game version " + unknown);
            } catch (IllegalStateException expected) {
                // nothing is written
            }
        }
        assertEquals("1.21.132", ModpackExport.plan(ws, pkgs, "android-arm64", null, "v1.21.132").game);
        assertEquals("1.26.0", ModpackExport.plan(ws, pkgs, "android-arm64", null, "1.26.00.5").game);
    }

    /** An engine for the workspace target of an instance of gameVersion that fails any network request. */
    private PackageEngine offlineEngine(File target, String gameVersion) throws Exception {
        OkHttpClient offline = new OkHttpClient.Builder().addInterceptor(chain -> {
            throw new java.io.IOException("no network in this test: " + chain.request().url());
        }).build();
        return new PackageEngine(target, new Config(tmp.newFolder(), new File(tmp.getRoot(), "cache")),
                offline, "android-arm64", null, BedrockLayout.gameData(GAME), gameVersion);
    }

    private static final Listener QUIET = new Listener() {
        @Override
        public void log(Level level, String message) {
        }

        @Override
        public void progress(String id, Stage stage, String pkg, long current, long total, boolean bytes) {
        }
    };

    @Test
    public void exportsAndInstallsAgain() throws Exception {
        List<ModpackExport.Pkg> pkgs = new ArrayList<>();
        File ws = instance(pkgs);
        // A content-only export (no remote packages), so that it installs offline.
        List<ModpackExport.Pkg> local = new ArrayList<>();
        local.add(pkgs.get(3));
        ModpackExport.Plan plan = ModpackExport.plan(ws, local, "android-arm64", new File(ws, GAME), GAME_VERSION);
        ModpackExport.Meta meta = ModpackExport.Meta.defaults("My Pack");
        File zip = new File(tmp.getRoot(), ModpackExport.fileName(meta));
        assertEquals("My Pack-1.0.0.mcmodpack", zip.getName());
        long[] last = {0};
        Set<String> excluded = new HashSet<>(Arrays.asList("mod:LeviLamina", "mod:Remote"));
        try (OutputStream out = new FileOutputStream(zip)) {
            ModpackExport.write(plan, excluded, meta, out, tmp.getRoot(),
                    (done, total) -> last[0] = done, () -> false);
        }
        assertEquals(plan.size(excluded), last[0]);
        try (ZipFile z = new ZipFile(zip)) {
            assertEquals("lip.toml", z.entries().nextElement().getName());
            ZipEntry world = z.getEntry("content/mcworld/AbC=.mcworld");
            assertEquals(ZipEntry.STORED, world.getMethod());
            // A mod no package installed is an embedded mcmod asset, never files/ (its configuration aside).
            assertNull(z.getEntry("files/mods/Hand/hand.so"));
            assertTrue(z.getEntry("content/mcmod/Hand.mcmod") != null);
            assertNull(z.getEntry("files/mods/Hand/config.toml"));
            assertTrue(z.getEntry("config/mcmod/Hand/config.toml") != null);
            assertNull(z.getEntry("config/mods/Hand/config.toml")); // lip's layout only, as lip and LeviLauncher write
            assertNull(z.getEntry("config/mcmod/Remote/config/settings.json")); // left out with its mod
            assertNull(z.getEntry("files/mods/Remote/remote.so"));
            assertNull(z.getEntry("files/mods/Remote/data/config.json"));
            assertTrue(z.getEntry("files/local/readme.txt") != null);
            for (java.util.Enumeration<? extends ZipEntry> e = z.entries(); e.hasMoreElements(); ) {
                String name = e.nextElement().getName();
                assertFalse(name, name.contains(".lip/") || name.contains("LeviLamina"));
            }
        }
        PackageEngine.PackageInfo info = PackageEngine.readPackage(zip, "android-arm64");
        assertEquals("modpack.local/my-pack", info.id);
        assertEquals("My Pack", info.name);
        assertTrue(info.modpack);
        assertEquals(Collections.singletonMap(MC, "1.21.132"), info.deps);
        CatalogModels.PackageFile deps = CatalogModels.PackageFile.of(info.version, info.deps);
        assertEquals(Collections.singletonList("1.21.132"), deps.gameRanges);
        assertTrue(deps.llRanges.isEmpty());
        assertTrue(deps.otherDependencies.isEmpty());

        // The game dependency is never fetched: an instance of another game version cannot install it ...
        File other = tmp.newFolder("other");
        try {
            offlineEngine(other, "1.21.131.1").install(Collections.singletonList(zip.getPath()), false, new Cancel(), QUIET);
            fail("installed on another game version");
        } catch (PackageException e) {
            assertEquals(PackageException.Kind.UNSATISFIABLE, e.kind);
            assertTrue(e.getMessage(), e.getMessage().contains("minecraft 1.21.132") && e.getMessage().contains("1.21.131.1"));
        }
        assertFalse(new File(other, "mods/Hand").exists());
        // (an instance whose game version is not known takes it to satisfy the client game, with a warning: ClientGame)

        // ... and an instance of its game version installs it offline (the game version as the launcher stores it).
        File target = tmp.newFolder("target");
        PackageEngine engine = offlineEngine(target, GAME_VERSION);
        engine.install(Collections.singletonList(zip.getPath()), false, new Cancel(), QUIET);
        assertEquals("h", read(target, "mods/Hand/hand.so"));
        assertEquals("y = 2", read(target, "mods/Hand/config.toml"));
        assertFalse(new File(target, "mods/Remote").exists());
        assertEquals("local", read(target, "local/readme.txt"));
        assertEquals("js", read(target, GAME + "/behavior_packs/" + PACK_UUID + "/main.js"));
        assertEquals("db", read(target, GAME + "/minecraftWorlds/My World/db/CURRENT"));
        assertTrue(read(target, GAME + "/minecraftWorlds/My World/world_behavior_packs.json").contains(PACK_UUID));
    }

    /**
     * A modpack export reads back as a modpack whose game dependency and LeviLamina dependency set up the game of the
     * exported instance, as ModpackImport reads it; one without LeviLamina sets up by its game dependency alone.
     */
    @Test
    public void exportedModpackImportsOnItsGame() throws Exception {
        List<ModpackExport.Pkg> pkgs = new ArrayList<>();
        File ws = instance(pkgs);
        ModpackExport.Plan plan = ModpackExport.plan(ws, pkgs, "android-arm64", new File(ws, GAME), MC_VERSION);
        File zip = new File(tmp.getRoot(), "modpack.zip");
        try (OutputStream out = new FileOutputStream(zip)) {
            ModpackExport.write(plan, Collections.emptySet(), ModpackExport.Meta.defaults("My Pack"), out, tmp.getRoot(),
                    (done, total) -> { }, () -> false);
        }
        PackageEngine.PackageInfo info = PackageEngine.readPackage(zip, "android-arm64");
        assertTrue(info.hasEntry);
        assertTrue(info.modpack);
        List<String> llRanges = new ArrayList<>(), gameRanges = new ArrayList<>();
        for (Map.Entry<String, String> d : info.deps.entrySet()) {
            String id = d.getKey();
            if (ClientGame.isGameDependency(id)) gameRanges.add(d.getValue());
            int hash = id.indexOf('#');
            if (hash >= 0) id = id.substring(0, hash);
            if (id.toLowerCase(Locale.ROOT).equals(LL.toLowerCase(Locale.ROOT))) llRanges.add(d.getValue());
        }
        assertEquals(Collections.singletonList("1.4.0"), llRanges);
        assertEquals(Collections.singletonList("1.26.60"), gameRanges);
        assertTrue(ClientGame.satisfies(MC_VERSION, gameRanges.get(0)));

        Map<String, List<String>> raw = new LinkedHashMap<>();
        raw.put("1.26.61.02", Arrays.asList("1.4.0"));
        raw.put("1.26.60.05", Arrays.asList("1.4.0"));
        List<GameRelease> releases = Arrays.asList(new GameRelease(961, "1.26.61.2", 0, 0), new GameRelease(960, "1.26.60.5", 0, 0));
        // LeviLamina 1.4.0 also runs on 1.26.61, but the game dependency keeps the pack on the instance's game.
        InstallPlanner.SetupTarget t = InstallPlanner.setupTarget(llRanges, gameRanges, LeviLamina.Db.normalize(raw), releases);
        assertEquals(960, t.game.versionCode);
        assertEquals("1.4.0", t.loaderVersion);
        // The game dependency alone (as a pack that depends on the client game only) sets up the same game, without LeviLamina.
        InstallPlanner.SetupTarget game = InstallPlanner.setupTarget(Collections.emptyList(), gameRanges, null, releases);
        assertEquals(960, game.game.versionCode);
        assertEquals("", game.loaderVersion);
    }

    @Test
    public void namesTheFileAsAModpack() {
        assertEquals("My Pack-1.2.0.mcmodpack", ModpackExport.fileName(new ModpackExport.Meta("modpack.local/my-pack", "1.2.0", " My Pack ")));
        assertEquals("modpack-local-x-1.0.0.mcmodpack", ModpackExport.fileName(new ModpackExport.Meta("modpack.local/x", "1.0.0", "")));
        assertEquals("a_b_c-1.0.0.mcmodpack", ModpackExport.fileName(new ModpackExport.Meta("x", "1.0.0", "a/b:c")));
        assertTrue(ModpackExport.isModpackFile("pack.MCMODPACK"));
        assertFalse(ModpackExport.isModpackFile("pack.mcmod"));
        assertFalse(ModpackExport.isModpackFile("pack.mcmodpack.zip"));
        assertFalse(ModpackExport.isModpackFile(null));
    }

    @Test
    public void readsModConfigurationAsLipDoes() throws Exception {
        File mod = tmp.newFolder("m");
        write(mod, "config/a.json", "");
        write(mod, "config/b/c.TOML", "");
        write(mod, "config/readme.md", "");
        write(mod, "config.toml", "");
        write(mod, "data/config.json", "");
        assertEquals(Arrays.asList("config/a.json", "config/b/c.TOML", "config.toml"), ModpackExport.modConfigFiles(mod));
        assertTrue(ModpackExport.isConfigPath("mods/m/config/x/y.json"));
        assertTrue(ModpackExport.isConfigPath("mods/m/config.json"));
        assertFalse(ModpackExport.isConfigPath("mods/m/data/config.json"));
        assertFalse(ModpackExport.isConfigPath("mods/m/config/readme.md"));
    }
}
