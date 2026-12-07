package org.levimc.launcher.core.mods.config;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;

public class ModConfigServiceTest {
    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private ModDirFixture withSchema(String rel, String text) throws Exception {
        ModDirFixture f = new ModDirFixture(tmp.newFolder());
        f.write(rel, text);
        f.write("config/demo.schema.json", ModDirFixture.SAMPLE_SCHEMA);
        return f;
    }

    @Test
    public void readWithSchemaNextToTheFile() throws Exception {
        ModDirFixture f = withSchema("config/demo.json", "{\"port\": 70000, \"name\": \"x\", \"tags\": [\"a\"]}");
        ModConfigService.ReadResult res = f.service().read("config/demo.json");
        assertEquals("demo.schema.json", res.schemaRef);
        assertNull(res.schemaError);
        assertEquals("Port", res.report.titles.get("/port"));
        assertEquals("The port.", res.report.descriptions.get("/port"));
        assertEquals("Name", res.report.titles.get("/name"));
        assertEquals("Tag", res.report.titles.get("/tags/0"));
        assertEquals("Demo", res.report.titles.get(""));
        assertFalse(res.report.at("/port").isEmpty());
        assertFalse(res.report.at("/name").isEmpty());
        assertTrue(res.report.at("/tags/0").isEmpty());
    }

    @Test
    public void aFileThatCannotBeParsedIsReturnedAsTextAndNotWritten() throws Exception {
        ModDirFixture f = new ModDirFixture(tmp.newFolder());
        f.write("config/bad.json", "{\"a\": ");
        ModConfigService service = f.service();
        ModConfigService.ReadResult res = service.read("config/bad.json");
        assertNull(res.value);
        assertNotNull(res.parseError);
        assertEquals("{\"a\": ", res.text);
        try {
            service.save("config/bad.json", new JsonObject());
            fail();
        } catch (ConfigException e) {
            assertEquals(ConfigException.PARSE, e.getCode());
        }
        assertEquals("{\"a\": ", f.read("config/bad.json"));
    }

    @Test
    public void aFileOutsideTheConfigFilesIsRefused() throws Exception {
        ModDirFixture f = new ModDirFixture(tmp.newFolder());
        f.write("manifest.json", "{}");
        try {
            f.service().read("manifest.json");
            fail();
        } catch (ConfigException e) {
            assertEquals(ConfigException.PATH, e.getCode());
        }
        try {
            f.service().save("../x.json", new JsonObject());
            fail();
        } catch (ConfigException e) {
            assertEquals(ConfigException.PATH, e.getCode());
        }
    }

    private static JsonElement set(JsonElement obj, String key, JsonElement v) {
        obj.getAsJsonObject().add(key, v);
        return obj;
    }

    @Test
    public void checkRejectsNewErrorsOnly() throws Exception {
        ModDirFixture f = withSchema("config/demo.json", "{\"port\": 80, \"name\": \"a\"}");
        ModConfigService service = f.service();
        JsonElement before = service.read("config/demo.json").value;

        // "name" is too short already: another short name is not a new error.
        JsonElement after = set(before.deepCopy(), "name", new JsonPrimitive("b"));
        assertNull(service.check("config/demo.json", before, after, "/name").reason);

        // An invalid port is new.
        after = set(before.deepCopy(), "port", JsonValues.number("70000"));
        assertNotNull(service.check("config/demo.json", before, after, "/port").reason);
        // The same change, judged at another place, adds nothing there.
        assertNull(service.check("config/demo.json", before, after, "/name").reason);

        // A valid change is taken, and the report says what is still wrong.
        after = set(before.deepCopy(), "port", JsonValues.number("8080"));
        ModConfigService.CheckResult ok = service.check("config/demo.json", before, after, "/port");
        assertNull(ok.reason);
        assertFalse(ok.report.at("/name").isEmpty());
    }

    @Test
    public void aMemberAddedOrRemovedIsJudgedAtItsContainer() throws Exception {
        ModDirFixture f = withSchema("config/demo.json", "{\"port\": 80}");
        ModConfigService service = f.service();
        JsonElement before = service.read("config/demo.json").value;
        // Removing a required member adds an error at the object.
        JsonElement after = before.deepCopy();
        after.getAsJsonObject().remove("port");
        assertNotNull(service.check("config/demo.json", before, after, "").reason);
        // The error is not at /port, where the member was.
        assertNull(service.check("config/demo.json", before, after, "/port").reason);
        // An element added to an array is judged at the array.
        JsonElement tags = new com.google.gson.JsonArray();
        before = set(before.deepCopy(), "tags", tags);
        after = before.deepCopy();
        after.getAsJsonObject().getAsJsonArray("tags").add(1);
        assertNotNull(service.check("config/demo.json", before, after, "/tags").reason);
        assertNull(service.check("config/demo.json", before, after, "/port").reason);
    }

    @Test
    public void checkWithoutASchemaTakesEverythingButNullInToml() throws Exception {
        ModDirFixture f = new ModDirFixture(tmp.newFolder());
        f.write("config/demo.toml", "a = 1\n");
        f.write("config/demo.json", "{\"a\": 1}");
        ModConfigService service = f.service();
        JsonElement toml = service.read("config/demo.toml").value;
        JsonElement withNull = set(toml.deepCopy(), "a", JsonNull.INSTANCE);
        ModConfigService.CheckResult got = service.check("config/demo.toml", toml, withNull, "/a");
        assertTrue(got.nullRejected);
        assertNotNull(got.reason);
        JsonElement json = service.read("config/demo.json").value;
        got = service.check("config/demo.json", json, set(json.deepCopy(), "a", JsonNull.INSTANCE), "/a");
        assertFalse(got.nullRejected);
        assertNull(got.reason);
    }

    @Test
    public void saveJsonWritesTheWholeFileInOrderWithoutComments() throws Exception {
        ModDirFixture f = new ModDirFixture(tmp.newFolder());
        f.write("config/demo.json", "{\n // note\n \"b\": 1, \"a\": [1,],\n}\n");
        ModConfigService service = f.service();
        ModConfigService.ReadResult res = service.read("config/demo.json");
        set(res.value, "c", new JsonPrimitive("x"));
        service.save("config/demo.json", res.value);
        assertEquals("{\n  \"b\": 1,\n  \"a\": [\n    1\n  ],\n  \"c\": \"x\"\n}\n", f.read("config/demo.json"));
        // The file as it was is kept.
        assertEquals("{\n // note\n \"b\": 1, \"a\": [1,],\n}\n", f.read("config/demo.json.backup"));
        assertFalse(new File(f.mod, "config/demo.json.tmp").exists());
        // The backup is not a configuration file.
        assertEquals(java.util.Arrays.asList("config/demo.json"), ConfigFiles.list(f.mod));
    }

    @Test
    public void saveTomlKeepsTheComments() throws Exception {
        String text = "# top\nname = \"x\" # trailing\nport = 80\n\n[server]\nhost = \"a\"\n# keep me\ndebug = false\n";
        ModDirFixture f = new ModDirFixture(tmp.newFolder());
        f.write("config/demo.toml", text);
        ModConfigService service = f.service();
        ModConfigService.ReadResult res = service.read("config/demo.toml");
        set(res.value, "port", JsonValues.number("81"));
        set(res.value.getAsJsonObject().get("server"), "debug", new JsonPrimitive(true));
        service.save("config/demo.toml", res.value);
        assertEquals("# top\nname = \"x\" # trailing\nport = 81\n\n[server]\nhost = \"a\"\n# keep me\ndebug = true\n", f.read("config/demo.toml"));
        assertEquals(text, f.read("config/demo.toml.backup"));
    }

    @Test
    public void saveTomlWithNullIsRefused() throws Exception {
        ModDirFixture f = new ModDirFixture(tmp.newFolder());
        f.write("config/demo.toml", "a = 1\n");
        ModConfigService service = f.service();
        JsonElement v = set(service.read("config/demo.toml").value, "a", JsonNull.INSTANCE);
        try {
            service.save("config/demo.toml", v);
            fail();
        } catch (ConfigException e) {
            assertEquals(ConfigException.VALUE, e.getCode());
        }
        assertEquals("a = 1\n", f.read("config/demo.toml"));
    }

    @Test
    public void aFileThatIsAlreadyInvalidIsSavedAsItIs() throws Exception {
        ModDirFixture f = withSchema("config/demo.json", "{\"port\": 0, \"name\": \"x\"}");
        ModConfigService service = f.service();
        JsonElement v = service.read("config/demo.json").value;
        service.save("config/demo.json", v);
        assertTrue(f.read("config/demo.json").contains("\"port\": 0"));
    }

    @Test
    public void rootCanBeAnArrayInJson() throws Exception {
        ModDirFixture f = new ModDirFixture(tmp.newFolder());
        f.write("config/list.json", "[1, 2]");
        ModConfigService service = f.service();
        JsonElement v = service.read("config/list.json").value;
        v.getAsJsonArray().add(3);
        service.save("config/list.json", v);
        assertEquals("[\n  1,\n  2,\n  3\n]\n", f.read("config/list.json"));
    }
}
