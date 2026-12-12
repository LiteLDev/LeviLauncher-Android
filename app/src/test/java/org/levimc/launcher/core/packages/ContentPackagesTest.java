package org.levimc.launcher.core.packages;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import com.google.gson.JsonPrimitive;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.levimc.launcher.core.packages.engine.BedrockLayout;
import org.levimc.launcher.core.packages.engine.Cancel;
import org.levimc.launcher.core.packages.engine.Config;
import org.levimc.launcher.core.packages.engine.Listener;
import org.levimc.launcher.core.packages.engine.PackageEngine;
import org.levimc.launcher.core.packages.engine.PackageException;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

import okhttp3.OkHttpClient;

/** Content packages (levimc.internal/...): the classifier, landing, imports, adoption, export and display. */
public class ContentPackagesTest {
    private static final String PLATFORM = "android-arm64";
    private static final String GAME = "games/com.mojang";
    private static final String UUID_A = "AAAAAAAA-0000-4000-8000-000000000001", UUID_B = "bbbbbbbb-0000-4000-8000-000000000002";
    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private static final Listener QUIET = new Listener() {
        @Override
        public void log(Level level, String message) {
        }

        @Override
        public void progress(String id, Stage stage, String pkg, long current, long total, boolean bytes) {
        }
    };

    /** A ZIP of (name, content) pairs. */
    private static byte[] zip(String... nameContent) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        try (ZipOutputStream z = new ZipOutputStream(b)) {
            for (int i = 0; i < nameContent.length; i += 2) {
                z.putNextEntry(new ZipEntry(nameContent[i]));
                z.write(nameContent[i + 1].getBytes(StandardCharsets.UTF_8));
            }
        }
        return b.toByteArray();
    }

    private static String packManifest(String uuid, String name, String version) {
        return "{\"header\": {\"name\": \"" + name + "\", \"uuid\": \"" + uuid + "\", \"version\": " + version + "},"
                + " \"modules\": [{\"type\": \"data\"}]}";
    }

    private static final String MOD = "{\"name\": \"CoolMod\", \"type\": \"preload-native\", \"entry\": \"libcool.so\", \"version\": \"1.02.3\"}";

    private static ContentPackages.Content classify(String fileName, String... nameContent) throws IOException {
        return ContentPackages.classify(ContentPackages.zip(new ByteArrayInputStream(zip(nameContent))), fileName);
    }

    private File file(String name, byte[] data) throws IOException {
        File f = new File(tmp.getRoot(), name);
        Files.write(f.toPath(), data);
        return f;
    }

    private static void write(File root, String path, String content) throws IOException {
        File f = new File(root, path);
        f.getParentFile().mkdirs();
        Files.write(f.toPath(), content.getBytes(StandardCharsets.UTF_8));
    }

    private static String read(File root, String path) throws IOException {
        return new String(Files.readAllBytes(new File(root, path).toPath()), StandardCharsets.UTF_8);
    }

    private PackageEngine engine(File ws) throws IOException {
        OkHttpClient offline = new OkHttpClient.Builder().addInterceptor(chain -> {
            throw new IOException("no network in this test: " + chain.request().url());
        }).build();
        return new PackageEngine(ws, new Config(tmp.newFolder(), new File(tmp.getRoot(), "cache")), offline, PLATFORM, null,
                BedrockLayout.gameData(GAME), "1.21.132.01");
    }

    /** Installs a source, or updates it when it is explicitly installed (as PackageService does). */
    private void installOrUpdate(File ws, String source) throws Exception {
        try {
            engine(ws).install(Collections.singletonList(source), false, new Cancel(), QUIET);
        } catch (PackageException e) {
            if (e.kind != PackageException.Kind.ALREADY_EXPLICITLY_INSTALLED) throw e;
            engine(ws).update(Collections.singletonList(source), false, new Cancel(), QUIET);
        }
    }

    @Test
    public void classifiesInTheOrderPackageModWorldAddonPack() throws Exception {
        String pack = packManifest(UUID_A, "pack.name", "[1, 2, 3]");
        // A LeviMC package first, whatever else it holds.
        assertEquals(ContentPackages.Type.PACKAGE, classify("x.zip", "lip.toml", "", "manifest.json", MOD, "libcool.so", "").type);
        assertEquals(ContentPackages.Type.PACKAGE, classify("x.zip", "tooth.json", "{}").type);
        assertEquals(ContentPackages.Type.PACKAGE, classify("x.mcmod", "lip.toml", "").type);
        // Then a mod: the root manifest.json of a .mcmod.
        ContentPackages.Content mod = classify("cool.zip", "manifest.json", MOD, "libcool.so", "", "level.dat", "");
        assertEquals(ContentPackages.Type.MOD, mod.type);
        assertEquals("levimc.internal/mcmod/CoolMod", mod.id);
        assertEquals("1.2.3", mod.version);
        // Then a world, before the packs it holds.
        ContentPackages.Content world = classify("w.zip", "w/level.dat", "", "w/levelname.txt", "﻿My World!\n",
                "w/behavior_packs/p/manifest.json", pack);
        assertEquals(ContentPackages.Type.WORLD, world.type);
        assertEquals("levimc.internal/mcworld/my-world", world.id);
        assertEquals("My World!", world.name);
        assertEquals("0.0.0", world.version);
        // Then one pack, or an addon of several (or of .mcpack files).
        ContentPackages.Content one = classify("p.zip", "Pack/manifest.json", pack, "Pack/sub/manifest.json", "{}");
        assertEquals(ContentPackages.Type.PACK, one.type);
        assertEquals("levimc.internal/mcpack/" + UUID_A.toLowerCase(), one.id);
        assertEquals("1.2.3", one.version);
        assertEquals("p", one.name); // a localized header.name ("pack.name") is no name
        ContentPackages.Content addon = classify("My Addon.zip", "a/manifest.json", pack, "b/manifest.json", packManifest(UUID_B, "B", "[1, 0, 0]"));
        assertEquals(ContentPackages.Type.ADDON, addon.type);
        assertEquals("levimc.internal/mcaddon/my-addon", addon.id);
        assertEquals(ContentPackages.Type.ADDON, classify("x.zip", "a.mcpack", "zip").type);
        // Nothing else.
        assertNull(classify("x.zip", "readme.txt", ""));
        assertNull(classify("x.zip", "manifest.json", "{\"name\": \"NoMod\"}"));

        // An extension names its one type: a .mcpack is a pack even with a level.dat, a .mcworld a world or nothing.
        assertEquals(ContentPackages.Type.PACK, classify("x.mcpack", "manifest.json", pack, "level.dat", "").type);
        assertEquals(ContentPackages.Type.ADDON, classify("x.mcaddon", "manifest.json", pack).type);
        assertEquals(ContentPackages.Type.WORLD, classify("x.mctemplate", "level.dat", "").type);
        assertNull(classify("x.mcworld", "manifest.json", pack));
        assertNull(classify("x.mcpack", "lip.toml", ""));
        // A .mcmod is a package or a mod, never content.
        assertNull(classify("x.mcmod", "level.dat", ""));

        // A folder is read as a ZIP archive is.
        File dir = tmp.newFolder("folder");
        write(dir, "manifest.json", MOD);
        write(dir, "libcool.so", "");
        assertEquals("levimc.internal/mcmod/CoolMod", ContentPackages.classify(dir, "folder").id);
    }

    @Test
    public void versionsAndKeys() {
        assertEquals("1.2.3", ContentPackages.version(new com.google.gson.JsonParser().parse("[1, 2, 3]")));
        assertEquals("1.2.3", ContentPackages.version(new JsonPrimitive("v1.02.3")));
        assertEquals("0.0.0", ContentPackages.version(new JsonPrimitive("1.0")));
        assertEquals("0.0.0", ContentPackages.version(new com.google.gson.JsonParser().parse("[1, 2, 3, 4]")));
        assertEquals("0.0.0", ContentPackages.version(null));
        assertEquals("my-world", ContentPackages.slug(" My World! "));
        assertEquals("content", ContentPackages.slug("我的世界"));
        assertEquals("content-v2", ContentPackages.slug("V2"));
        assertEquals("Cool_Mod", ContentPackages.modName("Cool Mod"));
        assertEquals("mod", ContentPackages.modName("..."));
        assertEquals(ContentPackages.Type.PACK, ContentPackages.typeOfId("levimc.internal/mcpack/x"));
        assertEquals(ContentPackages.Type.WORLD, ContentPackages.typeOfId("LeviMC.internal/mcworld/x"));
        assertNull(ContentPackages.typeOfId("github.com/a/b"));
    }

    @Test
    public void neverShowsTheInternalDomain() {
        assertEquals("mcpack/abc", LegacyVariants.displayIdentity("levimc.internal/mcpack/abc"));
        assertEquals("mcmod/Cool", LegacyVariants.displayIdentity("LeviMC.Internal/mcmod/Cool"));
        assertEquals("Cannot satisfy mcpack/abc (needed by mcworld/w)",
                LegacyVariants.displayText("Cannot satisfy levimc.internal/mcpack/abc (needed by levimc.internal/mcworld/w)"));
        assertEquals("cannot", PackageService.message(new Exception("cannot")));
        assertEquals("x mcmod/a", PackageService.message(new Exception("x levimc.internal/mcmod/a")));
    }

    @Test
    public void bareNamesAreRepositoriesOfLiteLDev() {
        assertEquals("github.com/liteldev/levilamina", Catalog.Index.lookupKey("LeviLamina"));
        assertEquals("github.com/liteldev/levilamina", Catalog.Index.lookupKey("LeviLamina#client@1.0.0"));
        assertEquals("github.com/a/b", Catalog.Index.lookupKey("a/b"));
        Map<String, String> deps = new LinkedHashMap<>();
        deps.put("@modpack", "*");
        deps.put("LeviLamina", "1.4.0");
        deps.put("minecraft", "1.21.132");
        deps.put("bds", "1.21.130");
        deps.put("github.com/a/b", "1.0.0");
        CatalogModels.PackageFile f = CatalogModels.PackageFile.of("1.0.0", deps);
        assertTrue(f.modpack);
        assertEquals(Collections.singletonList("1.4.0"), f.llRanges);
        assertEquals(Collections.singletonList("1.21.132"), f.gameRanges);
        assertEquals(Collections.singletonMap("github.com/a/b", "1.0.0"), f.otherDependencies);
    }

    @Test
    public void importingAgainUpdatesInsteadOfDuplicating() throws Exception {
        File data = tmp.newFolder("data"), ws = tmp.newFolder("ws");
        File v1 = file("My Pack.mcpack", zip("manifest.json", packManifest(UUID_A, "Mine", "[1, 0, 0]"), "a.txt", "one"));
        ContentPackages.Landed first = ContentPackages.land(data, v1, "My Pack.mcpack", PLATFORM);
        assertEquals("levimc.internal/mcpack/" + UUID_A.toLowerCase(), first.content.id);
        assertTrue(new File(first.source, "lip.toml").isFile());
        assertTrue(new File(first.source, "content.mcpack").isFile());
        assertTrue(first.source.startsWith(new File(data, "local").getPath()));
        // The same content lands at the same path.
        assertEquals(first.source, ContentPackages.land(data, v1, "My Pack.mcpack", PLATFORM).source);
        installOrUpdate(ws, first.source);
        installOrUpdate(ws, first.source);
        String dir = GAME + "/behavior_packs/" + UUID_A.toLowerCase() + "/";
        assertEquals("one", read(ws, dir + "a.txt"));

        // Another file of the same pack (the same id) replaces it: one package, at its version.
        File v2 = file("renamed.mcpack", zip("manifest.json", packManifest(UUID_A, "Mine", "[1, 1, 0]"), "a.txt", "two"));
        ContentPackages.Landed second = ContentPackages.land(data, v2, "renamed.mcpack", PLATFORM);
        assertNotEquals(first.source, second.source);
        installOrUpdate(ws, second.source);
        List<PackageEngine.Installed> state = engine(ws).state().packages;
        assertEquals(1, state.size());
        assertEquals("1.1.0", state.get(0).version);
        assertEquals("two", read(ws, dir + "a.txt"));

        // A LeviMC package lands as it is; what is none of them is refused.
        File pkg = file("p.zip", zip("lip.toml", "format = 4"));
        assertEquals(pkg.getAbsolutePath(), ContentPackages.land(data, pkg, "p.zip", PLATFORM).source);
        try {
            ContentPackages.land(data, file("x.zip", zip("readme.txt", "")), "x.zip", PLATFORM);
            fail("landed what is no content");
        } catch (IOException expected) {
            // not a package, mod, world, addon or pack
        }
    }

    @Test
    public void installsEachKindOfContent() throws Exception {
        File data = tmp.newFolder("data"), ws = tmp.newFolder("ws");
        installOrUpdate(ws, ContentPackages.land(data, file("cool.mcmod", zip("manifest.json", MOD, "libcool.so", "so")),
                "cool.mcmod", PLATFORM).source);
        installOrUpdate(ws, ContentPackages.land(data, file("w.mctemplate", zip("db/CURRENT", "db", "level.dat", "l",
                "levelname.txt", "Big World")), "w.mctemplate", PLATFORM).source);
        installOrUpdate(ws, ContentPackages.land(data, file("a.mcaddon", zip("bp/manifest.json", packManifest(UUID_A, "A", "[1, 0, 0]"),
                "rp/manifest.json", packManifest(UUID_B, "B", "[1, 0, 0]"))), "a.mcaddon", PLATFORM).source);
        File modDir = tmp.newFolder("legacy mod");
        write(modDir, "manifest.json", "{\"name\": \"Legacy Mod\", \"entry\": \"x.so\"}");
        write(modDir, "x.so", "x");
        installOrUpdate(ws, ContentPackages.landMod(data, modDir, "Legacy Mod", PLATFORM).source);

        assertEquals("so", read(ws, "mods/CoolMod/libcool.so"));
        assertEquals("db", read(ws, GAME + "/minecraftWorlds/Big World/db/CURRENT"));
        assertTrue(new File(ws, GAME + "/behavior_packs/" + UUID_A.toLowerCase() + "/manifest.json").isFile());
        assertTrue(new File(ws, GAME + "/behavior_packs/" + UUID_B + "/manifest.json").isFile());
        assertEquals("x", read(ws, "mods/Legacy_Mod/x.so"));
        assertTrue(read(ws, "mods/Legacy_Mod/manifest.json").contains("\"Legacy_Mod\""));
        List<String> ids = new ArrayList<>();
        for (PackageEngine.Installed p : engine(ws).state().packages) ids.add(p.id);
        Collections.sort(ids);
        assertEquals(Arrays.asList("levimc.internal/mcaddon/a", "levimc.internal/mcmod/CoolMod", "levimc.internal/mcmod/Legacy_Mod",
                "levimc.internal/mcworld/big-world"), ids);
    }

    @Test
    public void reimportRestoresDeletedPackAndOnlyMissingAddonFiles() throws Exception {
        File data = tmp.newFolder("data"), ws = tmp.newFolder("ws");
        String packManifest = packManifest(UUID_A, "Pack", "[1, 0, 0]");
        File pack = file("pack.mcpack", zip("manifest.json", packManifest, "main.js", "pack"));
        File addon = file("addon.mcaddon", zip("bp/manifest.json", packManifest(UUID_B, "Addon", "[1, 0, 0]"),
                "bp/main.js", "addon", "bp/settings.json", "original"));
        String packSource = ContentPackages.land(data, pack, pack.getName(), PLATFORM).source;
        String addonSource = ContentPackages.land(data, addon, addon.getName(), PLATFORM).source;
        installOrUpdate(ws, packSource);
        installOrUpdate(ws, addonSource);
        String packs = GAME + "/behavior_packs/";
        String packDir = packs + UUID_A.toLowerCase(java.util.Locale.ROOT) + "/";
        String addonDir = packs + UUID_B + "/";
        Config.delete(new File(ws, packDir));
        Files.delete(new File(ws, addonDir + "main.js").toPath());
        write(ws, addonDir + "settings.json", "edited");

        installOrUpdate(ws, ContentPackages.land(data, pack, pack.getName(), PLATFORM).source);
        installOrUpdate(ws, ContentPackages.land(data, addon, addon.getName(), PLATFORM).source);
        assertEquals("pack", read(ws, packDir + "main.js"));
        assertEquals("addon", read(ws, addonDir + "main.js"));
        assertEquals("edited", read(ws, addonDir + "settings.json"));
        assertEquals(2, engine(ws).state().packages.size());
    }

    @Test
    public void reimportRestoresDeletedWorldAndPreservesAnExistingWorld() throws Exception {
        File data = tmp.newFolder("data"), ws = tmp.newFolder("ws");
        File world = file("world.mcworld", zip("level.dat", "original", "levelname.txt", "My World"));
        String source = ContentPackages.land(data, world, world.getName(), PLATFORM).source;
        installOrUpdate(ws, source);
        String dir = GAME + "/minecraftWorlds/My World/";
        Config.delete(new File(ws, dir));

        installOrUpdate(ws, ContentPackages.land(data, world, world.getName(), PLATFORM).source);
        assertEquals("original", read(ws, dir + "level.dat"));
        write(ws, dir + "level.dat", "played");
        installOrUpdate(ws, source);
        assertEquals("played", read(ws, dir + "level.dat"));
        assertEquals(1, engine(ws).state().packages.size());
    }

    @Test
    public void adoptsContentOnceWithoutChangingIt() throws Exception {
        File data = tmp.newFolder("data"), ws = tmp.newFolder("ws");
        write(ws, "mods/Hand/manifest.json", "{\"name\": \"Hand\", \"version\": \"0.3.0\"}");
        write(ws, "mods/Hand/hand.so", "h");
        write(ws, "mods/Unnamed/x.so", "x"); // no identity: left alone
        write(ws, "mods/Other/manifest.json", "{\"name\": \"NotOther\"}"); // its name is not its folder: left alone
        write(ws, GAME + "/behavior_packs/mine/manifest.json", packManifest(UUID_A, "Mine", "[1, 0, 0]"));
        write(ws, GAME + "/resource_packs/mine_rp/manifest.json", packManifest(UUID_A, "Mine", "[1, 0, 0]"));
        write(ws, GAME + "/minecraftWorlds/AbC=/level.dat", "l");
        write(ws, GAME + "/minecraftWorlds/AbC=/levelname.txt", "My World");
        PackageEngine engine = engine(ws);
        List<PackageEngine.Adoption> found = ContentAdoption.scan(data, ws, BedrockLayout.gameData(GAME), engine.state(), PLATFORM, QUIET);
        List<String> adopted = engine.adopt(found, new Cancel(), QUIET);
        assertEquals(Arrays.asList("levimc.internal/mcmod/Hand", "levimc.internal/mcpack/" + UUID_A.toLowerCase(),
                "levimc.internal/mcworld/my-world"), adopted);
        Map<String, PackageEngine.Installed> byId = new LinkedHashMap<>();
        for (PackageEngine.Installed p : engine(ws).state().packages) byId.put(p.id, p);
        assertEquals("0.3.0", byId.get("levimc.internal/mcmod/Hand").version);
        assertEquals(Arrays.asList("mods/Hand/hand.so", "mods/Hand/manifest.json"), byId.get("levimc.internal/mcmod/Hand").files);
        assertEquals(new HashSet<>(Arrays.asList(GAME + "/behavior_packs/mine/manifest.json", GAME + "/resource_packs/mine_rp/manifest.json")),
                new HashSet<>(byId.get("levimc.internal/mcpack/" + UUID_A.toLowerCase()).files));
        assertTrue(byId.get("levimc.internal/mcworld/my-world").files.isEmpty());
        assertEquals("h", read(ws, "mods/Hand/hand.so"));
        assertTrue(byId.get("levimc.internal/mcmod/Hand").source.contains("/local/"));

        // Again: nothing is left to adopt, and nothing is recorded twice.
        List<PackageEngine.Adoption> again = ContentAdoption.scan(data, ws, BedrockLayout.gameData(GAME), engine(ws).state(), PLATFORM, QUIET);
        assertEquals(Collections.emptyList(), engine(ws).adopt(again, new Cancel(), QUIET));
        assertEquals(3, engine(ws).state().packages.size());
        // An operation installs nothing again for them.
        assertTrue(engine(ws).update(Collections.<String>emptyList(), false, new Cancel(), QUIET).install.isEmpty());
    }

    @Test
    public void exportsContentAsEmbeddedAssetsAndInstallsBack() throws Exception {
        File data = tmp.newFolder("data"), ws = tmp.newFolder("ws");
        installOrUpdate(ws, ContentPackages.land(data, file("cool.mcmod", zip("manifest.json", MOD, "libcool.so", "so")),
                "cool.mcmod", PLATFORM).source);
        installOrUpdate(ws, ContentPackages.land(data, file("a.mcaddon", zip("bp/manifest.json", packManifest(UUID_A, "A", "[1, 0, 0]"),
                "rp/manifest.json", packManifest(UUID_B, "B", "[1, 0, 0]"))), "a.mcaddon", PLATFORM).source);
        installOrUpdate(ws, ContentPackages.land(data, file("w.mcworld", zip("level.dat", "l", "levelname.txt", "W")),
                "w.mcworld", PLATFORM).source);
        write(ws, "mods/Hand/manifest.json", "{\"name\": \"Hand\"}");
        write(ws, "mods/Hand/hand.so", "h");
        write(ws, "mods/Hand/config.json", "{}");
        // A world a remote package wrote is its package's, never exported.
        write(ws, GAME + "/minecraftWorlds/Remote/level.dat", "l");
        List<ModpackExport.Pkg> pkgs = new ArrayList<>(ModpackExport.Pkg.of(engine(ws).state().packages));
        pkgs.add(new ModpackExport.Pkg("github.com/a/remote", "1.0.0", false, true, Collections.<String>emptyList(),
                Collections.<String>emptyList(), Collections.singletonList("https://example.com/Remote.mcworld")));

        ModpackExport.Plan plan = ModpackExport.plan(ws, pkgs, PLATFORM, new File(ws, GAME), "1.21.132.01");
        List<String> ids = new ArrayList<>();
        for (ModpackExport.Item it : plan.items) ids.add(it.id);
        assertTrue(ids.toString(), ids.containsAll(Arrays.asList("mod:CoolMod", "mod:Hand", "config:Hand", "world:W")));
        assertFalse(ids.toString(), ids.contains("world:Remote"));
        assertFalse(ids.toString(), ids.contains("dependency:github.com/a/remote")); // not explicit, needed by nothing
        int addons = 0, packs = 0, worlds = 0;
        for (ModpackExport.Item it : plan.items) {
            if (it.kind == ModpackExport.Kind.ADDON) addons++;
            if (it.kind == ModpackExport.Kind.PACK) packs++;
            if (it.kind == ModpackExport.Kind.WORLD) worlds++;
            assertFalse(it.name, it.name.contains("levimc.internal"));
        }
        assertEquals(1, addons);
        assertEquals(0, packs); // the addon's packs go in the addon
        assertEquals(1, worlds);

        ModpackExport.Meta meta = ModpackExport.Meta.defaults("Content");
        File out = new File(tmp.getRoot(), ModpackExport.fileName(meta));
        assertEquals("Content-1.0.0.mcmodpack", out.getName());
        try (OutputStream o = new FileOutputStream(out)) {
            ModpackExport.write(plan, Collections.<String>emptySet(), meta, o, tmp.getRoot(), null, null);
        }
        try (ZipFile z = new ZipFile(out)) {
            String toml = new String(readAll(z, "lip.toml"), StandardCharsets.UTF_8);
            assertFalse(toml, toml.contains("levimc.internal"));
            assertFalse(toml, toml.contains("files/"));
            assertTrue(toml, toml.contains("type = \"mcaddon\"\nsrc = \"content/mcaddon/a.mcaddon\""));
            assertTrue(z.getEntry("content/mcmod/CoolMod.mcmod") != null);
            assertTrue(z.getEntry("content/mcmod/Hand.mcmod") != null);
            assertTrue(z.getEntry("config/mcmod/Hand/config.json") != null);
        }

        File target = tmp.newFolder("target");
        engine(target).install(Collections.singletonList(out.getPath()), false, new Cancel(), QUIET);
        assertEquals("so", read(target, "mods/CoolMod/libcool.so"));
        assertEquals("h", read(target, "mods/Hand/hand.so"));
        assertEquals("{}", read(target, "mods/Hand/config.json"));
        assertTrue(new File(target, GAME + "/behavior_packs/" + UUID_A.toLowerCase() + "/manifest.json").isFile());
        assertTrue(new File(target, GAME + "/behavior_packs/" + UUID_B + "/manifest.json").isFile());
        assertTrue(new File(target, GAME + "/minecraftWorlds/W/level.dat").isFile());
        assertEquals(1, engine(target).state().packages.size());
    }

    private static byte[] readAll(ZipFile z, String name) throws IOException {
        try (java.io.InputStream in = z.getInputStream(z.getEntry(name))) {
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            for (int n; (n = in.read(buf)) > 0; ) b.write(buf, 0, n);
            return b.toByteArray();
        }
    }
}
