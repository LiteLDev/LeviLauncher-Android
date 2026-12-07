package org.levimc.launcher.core.mods.config;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.google.gson.JsonElement;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

public class SchemaSourceTest {
    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private static JsonElement parse(String format, String text) throws Exception {
        return ConfigParser.parse(format, text);
    }

    @Test
    public void jsonWritesTheReferenceInItsSchemaMember() throws Exception {
        String text = "{\"$schema\": \"s.json\", \"a\": 1}";
        SchemaSource.Reference ref = SchemaSource.writtenReference("json", text, parse("json", text));
        assertEquals("s.json", ref.value);
        assertTrue(ref.member);
        text = "{\"$schema\": 5}";
        assertNull(SchemaSource.writtenReference("json", text, parse("json", text)));
        text = "[1]";
        assertNull(SchemaSource.writtenReference("json", text, parse("json", text)));
    }

    @Test
    public void tomlReadsTheFirstDirectiveOfTheStartingCommentsThenTheKey() throws Exception {
        String text = "\n# hello\n#:schema  https://x/y.json \nkey = 1\n";
        SchemaSource.Reference ref = SchemaSource.writtenReference("toml", text, parse("toml", text));
        assertEquals("https://x/y.json", ref.value);
        assertFalse(ref.member);

        text = "key = 1\n#:schema late.json\n";
        assertNull("a directive after a key was read", SchemaSource.writtenReference("toml", text, parse("toml", text)));

        text = "# a\n#:schema first.json\n#:schema second.json\n";
        assertEquals("first.json", SchemaSource.writtenReference("toml", text, parse("toml", text)).value);

        text = "#:schemas nope.json\nk = 1\n";
        assertNull(SchemaSource.writtenReference("toml", text, parse("toml", text)));

        text = "\"$schema\" = \"k.json\"\n";
        ref = SchemaSource.writtenReference("toml", text, parse("toml", text));
        assertEquals("k.json", ref.value);
        assertTrue(ref.member);

        // The directive wins over the key.
        text = "#:schema d.json\n\"$schema\" = \"k.json\"\n";
        assertEquals("d.json", SchemaSource.writtenReference("toml", text, parse("toml", text)).value);

        text = "\uFEFF#:schema bom.json\nk = 1\n";
        assertEquals("bom.json", SchemaSource.writtenReference("toml", text, parse("toml", text.substring(1))).value);

        text = "#:schema\r\nk = 1\r\n";
        assertNull(SchemaSource.writtenReference("toml", text, parse("toml", text)));
    }

    @Test
    public void defaultReferenceIsTheStemWithSchemaJson() {
        assertEquals("money.schema.json", SchemaSource.defaultReference("money.json"));
        assertEquals("money.schema.json", SchemaSource.defaultReference("money.toml"));
    }

    @Test
    public void writtenReferenceBeatsTheFileNextToTheConfig() throws Exception {
        ModDirFixture f = new ModDirFixture(tmp.getRoot());
        f.write("config/demo.json", "{\"$schema\": \"other.schema.json\", \"port\": \"x\"}");
        f.write("config/demo.schema.json", "{\"type\":\"object\",\"properties\":{\"port\":{\"type\":\"string\"}}}");
        f.write("config/other.schema.json", "{\"type\":\"object\",\"properties\":{\"port\":{\"type\":\"integer\"}}}");
        ModConfigService.ReadResult res = f.service().read("config/demo.json");
        assertEquals("other.schema.json", res.schemaRef);
        assertTrue(res.schemaMember);
        assertFalse(res.report.at("/port").isEmpty());
    }

    @Test
    public void tomlDirectiveBeatsTheKeyAndTheFileNextToIt() throws Exception {
        ModDirFixture f = new ModDirFixture(tmp.getRoot());
        f.write("config/demo.toml", "#:schema dir.schema.json\n\"$schema\" = \"key.schema.json\"\nport = \"x\"\n");
        f.write("config/dir.schema.json", "{\"properties\":{\"port\":{\"type\":\"integer\"}}}");
        f.write("config/key.schema.json", "{\"properties\":{\"port\":{\"type\":\"string\"}}}");
        f.write("config/demo.schema.json", "{\"properties\":{\"port\":{\"type\":\"string\"}}}");
        ModConfigService.ReadResult res = f.service().read("config/demo.toml");
        assertEquals("dir.schema.json", res.schemaRef);
        assertFalse(res.schemaMember);
        assertFalse(res.report.at("/port").isEmpty());
    }

    @Test
    public void theFileNextToTheConfigIsUsedWhenNothingIsWritten() throws Exception {
        ModDirFixture f = new ModDirFixture(tmp.getRoot());
        f.write("config/demo.toml", "port = 1\n");
        f.write("config/demo.schema.json", "{\"properties\":{\"port\":{\"type\":\"string\"}}}");
        ModConfigService.ReadResult res = f.service().read("config/demo.toml");
        assertEquals("demo.schema.json", res.schemaRef);
        assertFalse(res.report.at("/port").isEmpty());
        f.write("config/other.toml", "port = 1\n");
        res = f.service().read("config/other.toml");
        assertNull(res.schemaRef);
        assertNull(res.schemaError);
    }

    @Test
    public void aSchemaOutsideTheModOrOfAnotherKindIsNotUsed() throws Exception {
        ModDirFixture f = new ModDirFixture(tmp.getRoot());
        ModDirFixture.write(tmp.getRoot(), "outside.schema.json", "{\"type\":\"string\"}");
        f.write("config/demo.json", "{\"$schema\": \"../../outside.schema.json\", \"port\": 1}");
        ModConfigService.ReadResult res = f.service().read("config/demo.json");
        assertNotNull(res.schemaError);
        assertTrue(res.report.errors.isEmpty());
        for (String ref : new String[]{"/etc/x.json", "file:///etc/x.json", "http://x/y.json", "C:\\\\x.json", "\\\\\\\\host\\\\x.json"}) {
            f.write("config/demo.json", "{\"$schema\": \"" + ref + "\"}");
            res = f.service().read("config/demo.json");
            assertNotNull(ref, res.schemaError);
        }
    }

    @Test
    public void aSchemaLinkToOutsideTheModIsNotUsed() throws Exception {
        ModDirFixture f = new ModDirFixture(tmp.getRoot());
        File outside = ModDirFixture.write(tmp.getRoot(), "outside.schema.json", "{\"type\":\"string\"}");
        f.write("config/demo.json", "{\"$schema\": \"link.schema.json\"}");
        java.nio.file.Files.createSymbolicLink(new File(f.mod, "config/link.schema.json").toPath(), outside.toPath());
        assertNotNull(f.service().read("config/demo.json").schemaError);
    }

    @Test
    public void aMissingOrBrokenSchemaIsReportedAndTheFileIsStillEdited() throws Exception {
        ModDirFixture f = new ModDirFixture(tmp.getRoot());
        f.write("config/demo.json", "{\"$schema\": \"missing.json\", \"port\": 1}");
        ModConfigService.ReadResult res = f.service().read("config/demo.json");
        assertNotNull(res.schemaError);
        assertNotNull(res.value);
        f.write("config/demo.json", "{\"$schema\": \"broken.json\", \"port\": 1}");
        f.write("config/broken.json", "{not json");
        res = f.service().read("config/demo.json");
        assertTrue(res.schemaError, res.schemaError.contains("broken.json"));
    }

    @Test
    public void relativeRefsMustStayInTheMod() throws Exception {
        ModDirFixture f = new ModDirFixture(tmp.getRoot());
        ModDirFixture.write(tmp.getRoot(), "outside.json", "{\"type\":\"string\"}");
        f.write("config/demo.json", "{\"$schema\": \"s.json\"}");
        f.write("config/s.json", "{\"properties\":{\"a\":{\"$ref\":\"../../outside.json\"}}}");
        assertNotNull(f.service().read("config/demo.json").schemaError);
        f.write("config/demo.json", "{\"$schema\": \"s.json\", \"a\": 1}");
        f.write("config/s.json", "{\"properties\":{\"a\":{\"$ref\":\"defs/a.json\"}}}");
        f.write("config/defs/a.json", "{\"type\":\"integer\",\"title\":\"A\"}");
        ModConfigService.ReadResult res = f.service().read("config/demo.json");
        assertNull(res.schemaError);
        assertEquals("A", res.report.titles.get("/a"));
    }

    @Test
    public void httpsSchemaIsFetchedEveryTimeAndCachedForWhenTheRequestFails() throws Exception {
        ModDirFixture f = new ModDirFixture(tmp.getRoot());
        f.write("config/demo.json", "{\"$schema\": \"https://example.test/s.json\", \"port\": \"x\"}");
        File cache = new File(tmp.getRoot(), "cache");
        List<String> calls = new ArrayList<>();
        SchemaSource online = new SchemaSource(f.mod, url -> {
            calls.add(url);
            return "{\"type\":\"object\",\"properties\":{\"port\":{\"type\":\"integer\"}}}".getBytes(StandardCharsets.UTF_8);
        }, cache);
        ModConfigService.ReadResult res = new ModConfigService(online).read("config/demo.json");
        assertNull(res.schemaError);
        assertFalse(res.report.at("/port").isEmpty());
        new ModConfigService(online).read("config/demo.json");
        assertEquals("fetched on every open", 2, calls.size());
        assertEquals("https://example.test/s.json", calls.get(0));
        File entry = new File(cache, SchemaSource.cacheEntryName("https://example.test/s.json"));
        assertTrue(entry.isFile());
        assertTrue(entry.getName().matches("http-[0-9a-f]{16}"));

        SchemaSource offline = new SchemaSource(f.mod, url -> {
            throw new IOException("offline");
        }, cache);
        res = new ModConfigService(offline).read("config/demo.json");
        assertNull("the cache serves when the request fails", res.schemaError);
        assertFalse(res.report.at("/port").isEmpty());

        SchemaSource noCache = new SchemaSource(f.mod, url -> {
            throw new IOException("offline");
        }, null);
        res = new ModConfigService(noCache).read("config/demo.json");
        assertNotNull(res.schemaError);
        assertTrue(res.report.errors.isEmpty());
        assertNotNull(res.value);

        res = new ModConfigService(new SchemaSource(f.mod, null, null)).read("config/demo.json");
        assertNotNull("without a fetch no URL is used", res.schemaError);
    }

    @Test
    public void httpsRefsOfAFileSchemaAreFetchedToo() throws Exception {
        ModDirFixture f = new ModDirFixture(tmp.getRoot());
        f.write("config/demo.json", "{\"$schema\": \"s.json\", \"port\": \"x\"}");
        f.write("config/s.json", "{\"properties\":{\"port\":{\"$ref\":\"https://example.test/port.json#/$defs/p\"}}}");
        List<String> calls = new ArrayList<>();
        SchemaSource src = new SchemaSource(f.mod, url -> {
            calls.add(url);
            return "{\"$defs\":{\"p\":{\"type\":\"integer\"}}}".getBytes(StandardCharsets.UTF_8);
        }, null);
        ModConfigService.ReadResult res = new ModConfigService(src).read("config/demo.json");
        assertNull(res.schemaError);
        assertEquals(1, calls.size());
        assertEquals("https://example.test/port.json", calls.get(0));
        assertFalse(res.report.at("/port").isEmpty());
    }
}
