package org.levimc.launcher.core.mods;

import static org.junit.Assert.assertEquals;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;

/** The mods_config.json of earlier versions, read once to disable mods by renaming their manifest. */
public class LegacyModsConfigTest {
    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    @Test
    public void readsTheDisabledModsOnly() throws Exception {
        File f = tmp.newFile("mods_config.json");
        Files.write(f.toPath(), ("[{\"name\":\"A\",\"enabled\":true,\"order\":0},{\"name\":\"B\",\"enabled\":false,\"order\":1},"
                + "{\"name\":\"../x\",\"enabled\":false},{\"name\":\"C\",\"enabled\":\"false\"},{\"name\":\"D\",\"enabled\":false}]")
                .getBytes(StandardCharsets.UTF_8));
        assertEquals(Arrays.asList("B", "D"), ModManager.disabledInLegacyConfig(f));
    }

    @Test
    public void keepsTheOrderFromAnAlreadyMigratedProfile() throws Exception {
        File f = tmp.newFile("mods_config.json.migrated");
        Files.write(f.toPath(), """
                [{"name":"BedrockTools","enabled":true,"order":2},
                 {"name":"Catalyst","enabled":false,"order":0},
                 {"name":"LeviRec","order":1},
                 {"name":"Ignore","order":"invalid"}]
                """.getBytes(StandardCharsets.UTF_8));
        assertEquals(Arrays.asList("Catalyst", "LeviRec", "BedrockTools"), ModManager.legacyLoadOrder(f));
    }
}
