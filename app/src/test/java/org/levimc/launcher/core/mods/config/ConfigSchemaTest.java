package org.levimc.launcher.core.mods.config;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.google.gson.JsonElement;
import com.google.gson.JsonParser;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;

/** The validation and the annotation of values by JSON Schemas. */
public class ConfigSchemaTest {
    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private ConfigReport evaluate(String schema, String value) throws Exception {
        ModDirFixture f = new ModDirFixture(tmp.newFolder());
        File file = f.write("config/demo.json", value);
        f.write("config/demo.schema.json", schema);
        JsonElement v = ConfigParser.parse("json", value);
        ConfigSchema s = ConfigSchema.load(new SchemaSource(f.mod, null, null), file, "json", value, v);
        return s.evaluate(v);
    }

    private void ok(String schema, String value) throws Exception {
        ConfigReport r = evaluate(schema, value);
        assertTrue(schema + " <- " + value + ": " + describe(r), r.errors.isEmpty());
    }

    private void bad(String schema, String value, String... at) throws Exception {
        ConfigReport r = evaluate(schema, value);
        assertFalse(schema + " <- " + value + " is valid", r.errors.isEmpty());
        for (String a : at) assertFalse(a + " has no error: " + describe(r), r.at(a).isEmpty());
    }

    private static String describe(ConfigReport r) {
        StringBuilder b = new StringBuilder();
        r.errors.forEach((k, v) -> v.forEach(i -> b.append(k).append(' ').append(i.key).append(": ").append(i.message).append("; ")));
        return b.toString();
    }

    @Test
    public void types() throws Exception {
        ok("{\"type\":\"integer\"}", "3");
        ok("{\"type\":\"integer\"}", "3.0");
        ok("{\"type\":\"number\"}", "3");
        ok("{\"type\":[\"string\",\"null\"]}", "null");
        bad("{\"type\":\"integer\"}", "3.5", "");
        bad("{\"type\":\"string\"}", "1", "");
        bad("{\"type\":\"boolean\"}", "\"x\"", "");
        bad("{\"type\":[\"string\",\"null\"]}", "1", "");
        bad("{\"type\":\"object\"}", "[]", "");
    }

    @Test
    public void enumAndConst() throws Exception {
        ok("{\"enum\":[1,\"a\",null,{\"x\":[1]}]}", "{\"x\":[1.0]}");
        bad("{\"enum\":[1,\"a\"]}", "2", "");
        ok("{\"const\":{\"a\":1,\"b\":2}}", "{\"b\":2,\"a\":1}");
        bad("{\"const\":\"x\"}", "\"y\"", "");
    }

    @Test
    public void numbers() throws Exception {
        String s = "{\"minimum\":1,\"maximum\":10,\"multipleOf\":0.5}";
        ok(s, "1");
        ok(s, "10");
        ok(s, "2.5");
        bad(s, "0", "");
        bad(s, "11", "");
        bad(s, "2.25", "");
        bad("{\"exclusiveMinimum\":1}", "1", "");
        ok("{\"exclusiveMinimum\":1}", "1.5");
        bad("{\"exclusiveMaximum\":1}", "1", "");
        bad("{\"$schema\":\"http://json-schema.org/draft-04/schema#\",\"minimum\":1,\"exclusiveMinimum\":true}", "1", "");
    }

    @Test
    public void strings() throws Exception {
        String s = "{\"minLength\":2,\"maxLength\":3,\"pattern\":\"^[a-z]+$\"}";
        ok(s, "\"abc\"");
        bad(s, "\"a\"", "");
        bad(s, "\"abcd\"", "");
        bad(s, "\"AB\"", "");
        // Length counts code points.
        ok("{\"maxLength\":1}", "\"😀\"");
    }

    @Test
    public void objectsRequiredAndAdditional() throws Exception {
        String s = "{\"required\":[\"a\"],\"properties\":{\"a\":{\"type\":\"integer\"}},"
                + "\"patternProperties\":{\"^x-\":{\"type\":\"string\"}},\"additionalProperties\":false}";
        ok(s, "{\"a\":1,\"x-b\":\"s\"}");
        bad(s, "{}", "");
        bad(s, "{\"a\":\"no\"}", "/a");
        bad(s, "{\"a\":1,\"x-b\":2}", "/x-b");
        bad(s, "{\"a\":1,\"other\":2}", "");
        ok("{\"additionalProperties\":{\"type\":\"integer\"}}", "{\"a\":1}");
        bad("{\"additionalProperties\":{\"type\":\"integer\"}}", "{\"a\":\"x\"}", "/a");
        bad("{\"minProperties\":1}", "{}", "");
        bad("{\"maxProperties\":1}", "{\"a\":1,\"b\":2}", "");
        bad("{\"propertyNames\":{\"maxLength\":2}}", "{\"abc\":1}", "/abc");
        bad("{\"dependentRequired\":{\"a\":[\"b\"]}}", "{\"a\":1}", "");
        ok("{\"dependentRequired\":{\"a\":[\"b\"]}}", "{\"b\":1}");
        bad("{\"dependencies\":{\"a\":[\"b\"]}}", "{\"a\":1}", "");
        bad("{\"dependentSchemas\":{\"a\":{\"required\":[\"c\"]}}}", "{\"a\":1}", "");
    }

    @Test
    public void arrays() throws Exception {
        bad("{\"items\":{\"type\":\"integer\"}}", "[1,\"x\"]", "/1");
        ok("{\"items\":{\"type\":\"integer\"}}", "[1,2]");
        String tuple = "{\"prefixItems\":[{\"type\":\"integer\"},{\"type\":\"string\"}],\"items\":false}";
        ok(tuple, "[1,\"a\"]");
        bad(tuple, "[1,\"a\",3]", "/2");
        bad(tuple, "[\"a\"]", "/0");
        String legacy = "{\"$schema\":\"http://json-schema.org/draft-07/schema#\",\"items\":[{\"type\":\"integer\"}],\"additionalItems\":{\"type\":\"string\"}}";
        ok(legacy, "[1,\"a\"]");
        bad(legacy, "[1,2]", "/1");
        bad("{\"minItems\":2}", "[1]", "");
        bad("{\"maxItems\":1}", "[1,2]", "");
        bad("{\"uniqueItems\":true}", "[1,2,1.0]", "");
        ok("{\"uniqueItems\":true}", "[1,2,{\"a\":1},{\"a\":2}]");
        ok("{\"contains\":{\"const\":2}}", "[1,2]");
        bad("{\"contains\":{\"const\":3}}", "[1,2]", "");
        bad("{\"contains\":{\"type\":\"integer\"},\"minContains\":2}", "[1,\"a\"]", "");
        bad("{\"contains\":{\"type\":\"integer\"},\"maxContains\":1}", "[1,2]", "");
    }

    @Test
    public void combinators() throws Exception {
        ok("{\"allOf\":[{\"type\":\"integer\"},{\"minimum\":2}]}", "3");
        bad("{\"allOf\":[{\"type\":\"integer\"},{\"minimum\":2}]}", "1", "");
        ok("{\"anyOf\":[{\"type\":\"string\"},{\"type\":\"integer\"}]}", "1");
        bad("{\"anyOf\":[{\"type\":\"string\"},{\"type\":\"integer\"}]}", "true", "");
        ok("{\"oneOf\":[{\"type\":\"string\"},{\"type\":\"integer\"}]}", "1");
        bad("{\"oneOf\":[{\"type\":\"number\"},{\"type\":\"integer\"}]}", "1", "");
        bad("{\"oneOf\":[{\"type\":\"string\"},{\"type\":\"integer\"}]}", "true", "");
        ok("{\"not\":{\"type\":\"string\"}}", "1");
        bad("{\"not\":{\"type\":\"string\"}}", "\"x\"", "");
        String cond = "{\"if\":{\"properties\":{\"kind\":{\"const\":\"a\"}},\"required\":[\"kind\"]},\"then\":{\"required\":[\"x\"]},\"else\":{\"required\":[\"y\"]}}";
        ok(cond, "{\"kind\":\"a\",\"x\":1}");
        bad(cond, "{\"kind\":\"a\"}", "");
        ok(cond, "{\"kind\":\"b\",\"y\":1}");
        bad(cond, "{\"kind\":\"b\"}", "");
    }

    @Test
    public void references() throws Exception {
        String s = "{\"$defs\":{\"port\":{\"type\":\"integer\",\"minimum\":1}},\"properties\":{\"a\":{\"$ref\":\"#/$defs/port\"},"
                + "\"b\":{\"$ref\":\"#/definitions/name\"},\"c\":{\"$ref\":\"#tree\"}},\"definitions\":{\"name\":{\"type\":\"string\"}},"
                + "\"$anchor\":\"tree\"}";
        ok(s, "{\"a\":2,\"b\":\"x\"}");
        bad(s, "{\"a\":0}", "/a");
        bad(s, "{\"b\":1}", "/b");
        // A recursive schema.
        String tree = "{\"type\":\"object\",\"properties\":{\"children\":{\"type\":\"array\",\"items\":{\"$ref\":\"#\"}},\"n\":{\"type\":\"integer\"}}}";
        ok(tree, "{\"children\":[{\"n\":1,\"children\":[{\"n\":2}]}]}");
        bad(tree, "{\"children\":[{\"n\":1,\"children\":[{\"n\":\"x\"}]}]}", "/children/0/children/0/n");
        // An $id in the schema is a base for refs.
        String ids = "{\"$id\":\"https://example.test/root.json\",\"properties\":{\"a\":{\"$ref\":\"#/$defs/x\"}},\"$defs\":{\"x\":{\"$id\":\"x.json\",\"type\":\"integer\"}}}";
        bad(ids, "{\"a\":\"s\"}", "/a");
        ok("{\"$ref\":\"#/$defs/a\",\"$defs\":{\"a\":{\"type\":\"integer\"}}}", "1");
    }

    @Test
    public void refHidesItsSiblingsBeforeDraft2019() throws Exception {
        String old = "{\"$schema\":\"http://json-schema.org/draft-07/schema#\",\"$ref\":\"#/definitions/a\",\"minimum\":10,\"definitions\":{\"a\":{\"type\":\"integer\"}}}";
        ok(old, "5");
        String next = "{\"$schema\":\"https://json-schema.org/draft/2020-12/schema\",\"$ref\":\"#/$defs/a\",\"minimum\":10,\"$defs\":{\"a\":{\"type\":\"integer\"}}}";
        bad(next, "5", "");
    }

    @Test
    public void booleanSchemas() throws Exception {
        ok("true", "1");
        bad("false", "1", "");
        bad("{\"properties\":{\"a\":false}}", "{\"a\":1}", "/a");
    }

    @Test
    public void titlesAndDescriptionsFollowTheValue() throws Exception {
        ConfigReport r = evaluate(ModDirFixture.SAMPLE_SCHEMA, "{\"port\":80,\"name\":\"ab\",\"tags\":[\"a\",\"b\"]}");
        assertEquals("Demo", r.titles.get(""));
        assertEquals("Port", r.titles.get("/port"));
        assertEquals("The port.", r.descriptions.get("/port"));
        assertEquals("Name", r.titles.get("/name"));
        assertEquals("Tag", r.titles.get("/tags/0"));
        assertEquals("Tag", r.titles.get("/tags/1"));
        assertTrue(r.errors.isEmpty());
    }

    @Test
    public void annotationsFollowTheMatchingBranches() throws Exception {
        String s = "{\"oneOf\":[{\"title\":\"As text\",\"type\":\"string\"},{\"title\":\"As number\",\"type\":\"number\"}],"
                + "\"if\":{\"type\":\"number\"},\"then\":{\"description\":\"numeric\"},\"else\":{\"description\":\"other\"}}";
        assertEquals("As number", evaluate(s, "1").titles.get(""));
        assertEquals("numeric", evaluate(s, "1").descriptions.get(""));
        assertEquals("As text", evaluate(s, "\"x\"").titles.get(""));
        assertEquals("other", evaluate(s, "\"x\"").descriptions.get(""));
    }

    @Test
    public void errorKeysNameTheSchemaPlaceAndTheKeyword() throws Exception {
        ConfigReport r = evaluate(ModDirFixture.SAMPLE_SCHEMA, "{\"port\":70000,\"name\":\"x\"}");
        assertEquals(1, r.at("/port").size());
        assertTrue(r.at("/port").get(0).key, r.at("/port").get(0).key.endsWith("#/properties/port/maximum"));
        assertTrue(r.at("/name").get(0).key, r.at("/name").get(0).key.endsWith("#/$defs/name/minLength"));
        assertTrue(r.at("/port").get(0).message, r.at("/port").get(0).message.contains("70000"));
    }

    @Test
    public void aCyclicReferenceDoesNotLoopForever() throws Exception {
        ok("{\"$ref\":\"#/$defs/a\",\"$defs\":{\"a\":{\"$ref\":\"#/$defs/b\"},\"b\":{\"$ref\":\"#/$defs/a\"}}}", "1");
    }

    @Test
    public void schemaDocumentsMayHoldCommentsAndTrailingCommas() throws Exception {
        bad("{\n // the port\n \"type\": \"integer\",\n}", "\"x\"", "");
    }

    @Test
    public void unusableSchemasAreSchemaErrors() throws Exception {
        ModDirFixture f = new ModDirFixture(tmp.newFolder());
        f.write("config/demo.json", "{\"$schema\":\"s.json\"}");
        f.write("config/s.json", "{\"$ref\":\"#/nowhere\"}");
        assertTrue(f.service().read("config/demo.json").schemaError.contains("nowhere"));
        f.write("config/s.json", "[1]");
        assertTrue(f.service().read("config/demo.json").schemaError != null);
        f.write("config/s.json", JsonParser.parseString("{\"type\":\"string\"}").toString());
        assertEquals(null, f.service().read("config/demo.json").schemaError);
    }
}
