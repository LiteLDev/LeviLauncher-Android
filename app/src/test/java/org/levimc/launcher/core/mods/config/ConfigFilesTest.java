package org.levimc.launcher.core.mods.config;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.nio.file.Files;
import java.util.Arrays;

public class ConfigFilesTest {
    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    @Test
    public void listsJsonAndTomlBelowConfigAtAnyDepthAndTheRootConfigFiles() throws Exception {
        ModDirFixture f = new ModDirFixture(tmp.getRoot());
        f.write("config/a.json", "{}");
        f.write("config/sub/deep/b.toml", "");
        f.write("config/c.txt", "");
        f.write("config.toml", "");
        f.write("money.json", "{}");
        f.write("data/config.json", "{}");
        assertEquals(Arrays.asList("config.toml", "config/a.json", "config/sub/deep/b.toml"), ConfigFiles.list(f.mod));
    }

    @Test
    public void linksAreLeftOut() throws Exception {
        ModDirFixture f = new ModDirFixture(tmp.getRoot());
        f.write("config/a.json", "{}");
        File outside = ModDirFixture.write(tmp.getRoot(), "outside.json", "{}");
        File outsideDir = new File(tmp.getRoot(), "outsideDir");
        ModDirFixture.write(outsideDir, "x.json", "{}");
        Files.createSymbolicLink(new File(f.mod, "config/link.json").toPath(), outside.toPath());
        Files.createSymbolicLink(new File(f.mod, "config/linkdir").toPath(), outsideDir.toPath());
        Files.createSymbolicLink(new File(f.mod, "config.json").toPath(), outside.toPath());
        assertEquals(Arrays.asList("config/a.json"), ConfigFiles.list(f.mod));
    }

    @Test
    public void missingConfigDirectoryIsEmpty() {
        assertTrue(ConfigFiles.list(new File(tmp.getRoot(), "nothing")).isEmpty());
    }

    @Test
    public void resolveAcceptsConfigFilesOnly() throws Exception {
        ModDirFixture f = new ModDirFixture(tmp.getRoot());
        f.write("config/a.json", "{}");
        ModDirFixture.write(tmp.getRoot(), "outside.json", "{}");
        assertNotNull(ConfigFiles.resolve(f.mod, "config/a.json"));
        String[] bad = {"../outside.json", "config/../../outside.json", "manifest.json", "data/config.json",
                "config\\a.json", "/config/a.json", "config/missing.json", "config/", "config/./a.json", "config//a.json"};
        for (String rel : bad) {
            try {
                ConfigFiles.resolve(f.mod, rel);
                fail("resolved " + rel);
            } catch (ConfigException expected) {
                assertEquals(ConfigException.PATH, expected.getCode());
            }
        }
    }

    @Test
    public void resolveRejectsLinks() throws Exception {
        ModDirFixture f = new ModDirFixture(tmp.getRoot());
        f.write("config/a.json", "{}");
        File outside = ModDirFixture.write(tmp.getRoot(), "outside.json", "{}");
        File outsideDir = new File(tmp.getRoot(), "outsideDir");
        ModDirFixture.write(outsideDir, "x.json", "{}");
        Files.createSymbolicLink(new File(f.mod, "config/link.json").toPath(), outside.toPath());
        Files.createSymbolicLink(new File(f.mod, "config/linkdir").toPath(), outsideDir.toPath());
        // A link that stays inside the mod directory is a link too.
        Files.createSymbolicLink(new File(f.mod, "config/inner.json").toPath(), new File(f.mod, "config/a.json").toPath());
        for (String rel : new String[]{"config/link.json", "config/linkdir/x.json", "config/inner.json"}) {
            try {
                ConfigFiles.resolve(f.mod, rel);
                fail("resolved " + rel);
            } catch (ConfigException expected) {
                assertEquals(ConfigException.PATH, expected.getCode());
            }
        }
    }

    @Test
    public void formatByName() {
        assertEquals("json", ConfigFiles.formatOf("a.json"));
        assertEquals("toml", ConfigFiles.formatOf("a.toml"));
        assertEquals(null, ConfigFiles.formatOf("a.txt"));
    }
}
