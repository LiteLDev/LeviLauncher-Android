package org.levimc.launcher.util;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.google.gson.JsonObject;

import org.junit.Test;

import java.util.Arrays;
import java.util.List;

/** The .levibackup format shared with the desktop launcher (schema 2). */
public class LeviBackupFormatTest {
    private static final String RID = "android-arm64";

    @Test
    public void mapsWorldsPacksConfigsAndPlatformData() {
        LeviBackupFormat.Writer w = new LeviBackupFormat.Writer(RID, (scope, path) ->
                path.endsWith("behavior_packs/MyPack") ? "0A1B2C3D-0000-4000-8000-00000000000A" : null);
        w.packageModFolder("LeviLamina");
        String g = "internal/games/com.mojang/";
        assertEquals("worlds/abc=/level.dat", w.entryOf("profile", g + "minecraftWorlds/abc=/level.dat", false, false));
        assertEquals("packs/behavior/0a1b2c3d-0000-4000-8000-00000000000a/manifest.json",
                w.entryOf("profile", g + "behavior_packs/MyPack/manifest.json", false, false));
        assertEquals("packs/resource/RP/manifest.json", w.entryOf("shared", g + "resource_packs/RP/manifest.json", false, false));
        // The same world folder in another place stays with the platform data.
        assertEquals("platform/" + RID + "/shared/" + g + "minecraftWorlds/abc=/level.dat",
                w.entryOf("shared", g + "minecraftWorlds/abc=/level.dat", false, false));
        assertEquals("config/mcmod/LeviLamina/config/config.json", w.entryOf("profile", "mods/LeviLamina/config/config.json", true, true));
        assertNull(w.entryOf("profile", "mods/LeviLamina/libLeviLamina.so", false, true));
        assertNull(w.entryOf("profile", ".lip/state.json", false, false));
        assertNull(w.entryOf("profile", g + "behavior_packs/Owned/manifest.json", false, true));
        assertEquals("platform/" + RID + "/profile/mods/Hand/libHand.so", w.entryOf("profile", "mods/Hand/libHand.so", false, false));
        assertEquals("platform/" + RID + "/runtime_libs/libc++.so", w.entryOf("runtime_libs", "libc++.so", false, false));
        assertEquals("platform/" + RID + "/profile/data/options.txt", w.entryOf("profile", "data/options.txt", false, false));

        JsonObject instance = new JsonObject();
        instance.addProperty("directoryName", "1.21.130");
        LeviBackupFormat.Manifest m = LeviBackupFormat.Manifest.parse(w.manifest(0L, "1.21.130.3", "My", instance, true));
        assertTrue(m.isShared());
        assertEquals(2, m.schemaVersion());
        assertEquals("1970-01-01T00:00:00Z", m.json.get("createdAt").getAsString());
        assertEquals(Arrays.asList("worlds", "packs", "config", "packages", "platform"),
                Arrays.asList(new com.google.gson.Gson().fromJson(m.json.get("sections"), String[].class)));
        assertEquals("profile/" + g + "minecraftWorlds/abc=", m.origin(RID, "worlds/abc="));
        assertEquals("1.21.130", m.ownPlatform(RID).getAsJsonObject("instance").get("directoryName").getAsString());
        assertNull(m.ownPlatform("win-x64"));
    }

    @Test
    public void readsABackupOfTheDesktop() {
        LeviBackupFormat.Manifest m = LeviBackupFormat.Manifest.parse("{\"format\":\"levimc_instance_backup\",\"schemaVersion\":2,"
                + "\"createdAt\":\"2026-12-10T00:00:00Z\",\"source\":{\"app\":\"LeviLauncher\",\"rid\":\"win-x64\",\"gameVersion\":\"1.21.130\","
                + "\"instanceName\":\"x\"},\"sections\":[\"worlds\",\"platform\"],\"platform\":{\"win-x64\":{\"packageType\":\"gdk\","
                + "\"origins\":{\"worlds/w\":\"Users/1/games/com.mojang/minecraftWorlds/w\"}}},\"extra\":1}");
        assertTrue(m.isShared());
        assertNull(m.ownPlatform(RID));
        assertNull(m.origin(RID, "worlds/w"));
        assertArrayEquals(new String[] {"worlds/w", "db/CURRENT"}, LeviBackupFormat.portableEntry("worlds/w/db/CURRENT"));
        assertArrayEquals(new String[] {"packs/skin/u", "manifest.json"}, LeviBackupFormat.portableEntry("packs/skin/u/manifest.json"));
        assertNull(LeviBackupFormat.portableEntry("packs/other/u/manifest.json"));
        assertNull(LeviBackupFormat.platformEntry("platform/win-x64/gdk/gameData/x", RID));
        assertArrayEquals(new String[] {"profile", "data/x"}, LeviBackupFormat.platformEntry("platform/" + RID + "/profile/data/x", RID));
        assertArrayEquals(new String[] {"LeviLamina", "config/config.json"},
                LeviBackupFormat.configEntry("config/mcmod/LeviLamina/config/config.json"));
        assertTrue(LeviBackupFormat.Manifest.parse("{\"format\":\"levilauncher_instance_backup\",\"schemaVersion\":1}").isLegacy());
    }

    @Test
    public void packagesRoundTrip() {
        String json = LeviBackupFormat.packagesJson(Arrays.asList(new LeviBackupFormat.Pkg("github.com/LiteLDev/LeviLamina", "", "1.5.0"),
                new LeviBackupFormat.Pkg("github.com/a/b", "client", "2.0.0")));
        assertTrue(json.contains("\"packages\""));
        List<LeviBackupFormat.Pkg> back = LeviBackupFormat.parsePackages(json);
        assertEquals(2, back.size());
        assertEquals("github.com/LiteLDev/LeviLamina@1.5.0", back.get(0).source());
        assertEquals("github.com/a/b#client@2.0.0", back.get(1).source());
        assertEquals(0, LeviBackupFormat.parsePackages("nonsense").size());
    }
}
