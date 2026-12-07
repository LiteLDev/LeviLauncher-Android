package org.levimc.launcher.core.mods.config;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;

public class ConfigParserTest {
    @Test
    public void jsonAcceptsCommentsAndTrailingCommas() throws Exception {
        JsonElement v = ConfigParser.parse("json", "{\n // c\n \"a\": 1, /* x */ \"b\": [1, 2,],\n}\n");
        JsonObject o = v.getAsJsonObject();
        assertEquals(Arrays.asList("a", "b"), new ArrayList<>(o.keySet()));
        assertEquals(2, o.getAsJsonArray("b").size());
    }

    @Test
    public void commentMarkersInStringsAreText() throws Exception {
        JsonObject o = ConfigParser.parse("json", "{\"url\": \"http://x/*y*/,]\", \"b\": \"a,\\\"}\"}").getAsJsonObject();
        assertEquals("http://x/*y*/,]", o.get("url").getAsString());
        assertEquals("a,\"}", o.get("b").getAsString());
    }

    @Test
    public void commaBeforeACommentBeforeTheEndIsTrailing() throws Exception {
        JsonObject o = ConfigParser.parse("json", "{\"a\": 1, // last\n}").getAsJsonObject();
        assertEquals(1, o.size());
    }

    @Test
    public void badJsonIsAParseError() {
        for (String text : new String[]{"{", "{\"a\": 1} x", "{\"a\": 1, \"a\": 2}", "{'a': 1}", "{\"a\": /* open }"}) {
            try {
                ConfigParser.parse("json", text);
                fail(text);
            } catch (ConfigException e) {
                assertEquals(ConfigException.PARSE, e.getCode());
            }
        }
    }

    @Test
    public void tomlIsParsedAndHoldsNoNull() throws Exception {
        JsonObject o = ConfigParser.parse("toml", "a = 1\n[t]\nb = \"x\"\n").getAsJsonObject();
        assertEquals(1, o.get("a").getAsInt());
        assertEquals("x", o.getAsJsonObject("t").get("b").getAsString());
        try {
            ConfigParser.parse("toml", "a = null\n");
            fail();
        } catch (ConfigException e) {
            assertEquals(ConfigException.PARSE, e.getCode());
        }
    }

    @Test
    public void jsonFileIsWrittenIndentedInOrder() {
        JsonElement v = JsonParser.parseString("{\"b\":1,\"a\":[1,2],\"e\":{},\"l\":[],\"s\":\"x\\ty\",\"n\":null,\"f\":1.50}");
        String want = "{\n  \"b\": 1,\n  \"a\": [\n    1,\n    2\n  ],\n  \"e\": {},\n  \"l\": [],\n  \"s\": \"x\\ty\",\n  \"n\": null,\n  \"f\": 1.50\n}\n";
        assertEquals(want, ConfigParser.writeJson(v));
    }

    @Test
    public void jsonEscapingFollowsTheRelaxedRules() {
        String s = "<>&'+ \u00e9 \u4e2d \u0001 \u007f \ud83d\ude00 \u2028";
        String out = ConfigParser.writeJson(new com.google.gson.JsonPrimitive(s));
        assertEquals("\"<>&'+ \u00e9 \u4e2d \\u0001 \\u007F \\uD83D\\uDE00 \\u2028\"\n", out);
    }

    @Test
    public void marshalTomlIsATable() throws Exception {
        JsonObject o = JsonParser.parseString("{\"a\":1,\"t\":{\"x\":\"y\"},\"arr\":[1,2],\"s\":[{\"n\":1,\"c\":{\"d\":1}},{\"n\":2}]}").getAsJsonObject();
        String text = ConfigParser.marshal("toml", o);
        assertEquals("a = 1\narr = [1, 2]\n\n[t]\nx = \"y\"\n\n[[s]]\nn = 1\n\n[s.c]\nd = 1\n\n[[s]]\nn = 2\n", text);
        assertTrue(JsonValues.equal(o, ConfigParser.parse("toml", text)));
        try {
            ConfigParser.marshal("toml", JsonParser.parseString("{\"a\":null}"));
            fail();
        } catch (ConfigException e) {
            assertEquals(ConfigException.VALUE, e.getCode());
        }
        try {
            ConfigParser.marshal("toml", JsonParser.parseString("[1]"));
            fail();
        } catch (ConfigException e) {
            assertEquals(ConfigException.VALUE, e.getCode());
        }
    }

    @Test
    public void tomlKeysAndNumbers() throws Exception {
        JsonObject o = JsonParser.parseString("{\"a b\":1,\"\":2,\"x\":2.5,\"big\":12345678901234567890,\"e\":1e3}").getAsJsonObject();
        String text = ConfigParser.marshal("toml", o);
        assertTrue(text, text.startsWith("\"a b\" = 1\n\"\" = 2\nx = 2.5\nbig = 1.2345678901234567E+19\ne = 1e3\n"));
        ConfigParser.parse("toml", text);
    }
}
