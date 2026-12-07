package org.levimc.launcher.core.mods.config;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

public class ConfigEditorTest {
    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private ConfigEditor open(String rel, String text, String schema) throws Exception {
        ModDirFixture f = new ModDirFixture(tmp.newFolder());
        f.write(rel, text);
        if (schema != null) f.write("config/demo.schema.json", schema);
        ModConfigService service = f.service();
        return new ConfigEditor(service, rel, service.read(rel));
    }

    private static List<String> path(String... tokens) {
        return Arrays.asList(tokens);
    }

    @Test
    public void aValidEditIsTakenAndMakesTheFileDirty() throws Exception {
        ConfigEditor e = open("config/demo.json", "{\"port\": 80, \"name\": \"ab\"}", ModDirFixture.SAMPLE_SCHEMA);
        assertFalse(e.isDirty());
        ConfigEditor.Outcome o = e.set(path("port"), JsonValues.number("8080"));
        assertTrue(o.taken);
        assertTrue(e.isDirty());
        assertEquals(8080, e.get(path("port")).getAsInt());
    }

    @Test
    public void anEditThatAddsAnErrorIsRefusedWithItsReason() throws Exception {
        ConfigEditor e = open("config/demo.json", "{\"port\": 80, \"name\": \"ab\"}", ModDirFixture.SAMPLE_SCHEMA);
        ConfigEditor.Outcome o = e.set(path("port"), JsonValues.number("70000"));
        assertFalse(o.taken);
        assertEquals(ConfigEditor.Problem.SCHEMA, o.problem);
        assertTrue(o.reason, o.reason.contains("70000"));
        assertEquals(80, e.get(path("port")).getAsInt());
        assertFalse(e.isDirty());
    }

    @Test
    public void existingErrorsDoNotStopEdits() throws Exception {
        ConfigEditor e = open("config/demo.json", "{\"port\": 0, \"name\": \"a\"}", ModDirFixture.SAMPLE_SCHEMA);
        assertFalse(e.report().at("/port").isEmpty());
        assertTrue(e.set(path("port"), JsonValues.number("-5")).taken);
        assertTrue(e.set(path("name"), new JsonPrimitive("b")).taken);
        // Fixing it clears the error.
        assertTrue(e.set(path("port"), JsonValues.number("80")).taken);
        assertTrue(e.report().at("/port").isEmpty());
    }

    @Test
    public void addingAndRemovingMembersAndElements() throws Exception {
        ConfigEditor e = open("config/demo.json", "{\"port\": 80, \"tags\": [\"a\"]}", ModDirFixture.SAMPLE_SCHEMA);
        assertTrue(e.addElement(path("tags"), new JsonPrimitive("b")).taken);
        assertEquals(2, e.get(path("tags")).getAsJsonArray().size());
        // A number is not a tag: a new error at the array, which is where the change is judged.
        ConfigEditor.Outcome o = e.addElement(path("tags"), JsonValues.number("1"));
        assertFalse(o.taken);
        assertTrue(e.remove(path("tags", "0")).taken);
        assertEquals("b", e.get(path("tags", "0")).getAsString());
        // "port" is required.
        o = e.remove(path("port"));
        assertFalse(o.taken);
        assertEquals(ConfigEditor.Problem.SCHEMA, o.problem);
        assertTrue(e.addMember(path(), "extra", new JsonPrimitive(true)).taken);
        assertEquals(ConfigEditor.Problem.EXISTS, e.addMember(path(), "extra", new JsonPrimitive(false)).problem);
        assertEquals(ConfigEditor.Problem.EMPTY_NAME, e.addMember(path(), "", new JsonPrimitive(false)).problem);
        assertTrue(e.remove(path("extra")).taken);
    }

    @Test
    public void tomlTakesNoNull() throws Exception {
        ConfigEditor e = open("config/demo.toml", "a = 1\n", null);
        ConfigEditor.Outcome o = e.set(path("a"), JsonNull.INSTANCE);
        assertFalse(o.taken);
        assertEquals(ConfigEditor.Problem.TOML_NULL, o.problem);
        assertTrue(e.isToml());
        assertTrue(e.addMember(path(), "b", new JsonPrimitive("x")).taken);
        assertFalse(e.addMember(path(), "c", JsonNull.INSTANCE).taken);
    }

    @Test
    public void jsonTakesNull() throws Exception {
        ConfigEditor e = open("config/demo.json", "{\"a\": 1}", null);
        assertTrue(e.set(path("a"), JsonNull.INSTANCE).taken);
    }

    @Test
    public void theSchemaMemberIsReadOnly() throws Exception {
        ConfigEditor e = open("config/demo.json", "{\"$schema\": \"demo.schema.json\", \"port\": 80}", ModDirFixture.SAMPLE_SCHEMA);
        assertTrue(e.isReadOnly(path("$schema")));
        assertEquals(ConfigEditor.Problem.READ_ONLY, e.set(path("$schema"), new JsonPrimitive("x")).problem);
        assertEquals(ConfigEditor.Problem.READ_ONLY, e.remove(path("$schema")).problem);
        assertFalse(e.isReadOnly(path("port")));
        // A file whose schema is only next to it has no such member.
        e = open("config/demo.json", "{\"port\": 80}", ModDirFixture.SAMPLE_SCHEMA);
        assertFalse(e.isReadOnly(path("$schema")));
    }

    @Test
    public void theTomlSchemaKeyIsReadOnlyButTheDirectiveIsNoMember() throws Exception {
        ConfigEditor e = open("config/demo.toml", "\"$schema\" = \"x.json\"\na = 1\n", null);
        assertTrue(e.isReadOnly(path("$schema")));
        e = open("config/demo.toml", "#:schema x.json\na = 1\n", null);
        assertFalse(e.isReadOnly(path("$schema")));
    }

    @Test
    public void saveWritesWhatWasEditedAndClearsDirty() throws Exception {
        ModDirFixture f = new ModDirFixture(tmp.newFolder());
        f.write("config/demo.toml", "# c\na = 1 # one\n[t]\nb = [1]\n");
        ModConfigService service = f.service();
        ConfigEditor e = new ConfigEditor(service, "config/demo.toml", service.read("config/demo.toml"));
        assertTrue(e.set(path("a"), JsonValues.number("2")).taken);
        assertTrue(e.addElement(path("t", "b"), JsonValues.number("2")).taken);
        e.save();
        assertFalse(e.isDirty());
        assertEquals("# c\na = 2 # one\n[t]\nb = [1, 2]\n", f.read("config/demo.toml"));
    }

    @Test
    public void theRootCanBeReplacedAndScalarsEdited() throws Exception {
        ConfigEditor e = open("config/demo.json", "5", null);
        assertTrue(e.set(Collections.emptyList(), new JsonPrimitive("s")).taken);
        assertEquals("s", e.root().getAsString());
        e = open("config/demo.json", "[1, [2]]", null);
        assertTrue(e.set(path("1", "0"), JsonValues.number("9")).taken);
        assertEquals(9, e.get(path("1", "0")).getAsInt());
        assertNotNull(ConfigEditor.pointer(path("a/b", "c~d")));
        assertEquals("/a~1b/c~0d", ConfigEditor.pointer(path("a/b", "c~d")));
    }

    @Test
    public void newValuesByType() {
        assertTrue(ConfigEditor.newValue("object", "").isJsonObject());
        assertTrue(ConfigEditor.newValue("array", "").isJsonArray());
        assertTrue(ConfigEditor.newValue("boolean", "true").getAsBoolean());
        assertEquals(1.5, ConfigEditor.newValue("number", "1.5").getAsDouble(), 0);
        assertEquals(null, ConfigEditor.newValue("number", "abc"));
        assertTrue(ConfigEditor.newValue("null", "").isJsonNull());
        assertEquals("x", ConfigEditor.newValue("string", "x").getAsString());
        assertEquals("object", ConfigEditor.typeOf(new JsonObject()));
    }
}
