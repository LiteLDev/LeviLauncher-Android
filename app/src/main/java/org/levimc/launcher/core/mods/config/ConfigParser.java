package org.levimc.launcher.core.mods.config;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

import org.levimc.launcher.core.packages.engine.TextFormats;
import org.levimc.launcher.core.packages.engine.TomlWriter;

import java.nio.charset.StandardCharsets;
import java.util.Map;

/** Reads and writes the text of a configuration file as the value it holds. */
public final class ConfigParser {
    private ConfigParser() {
    }

    /**
     * Reads a configuration file. A JSON file may hold comments ({@code //} to the end of the line, and
     * slash-star comments) and a comma after the last member or element; a TOML file is TOML 1.0, which holds
     * no null.
     */
    public static JsonElement parse(String format, String text) throws ConfigException {
        try {
            if (ConfigFiles.FORMAT_JSON.equals(format)) {
                return TextFormats.parseJson(relax(text).getBytes(StandardCharsets.UTF_8));
            }
            if (ConfigFiles.FORMAT_TOML.equals(format)) {
                return TextFormats.parseToml(text.getBytes(StandardCharsets.UTF_8));
            }
        } catch (IllegalArgumentException e) {
            throw new ConfigException(ConfigException.PARSE, e.getMessage(), e);
        } catch (StackOverflowError e) {
            throw new ConfigException(ConfigException.PARSE, "nested too deeply");
        }
        throw new ConfigException(ConfigException.PARSE, "unknown format " + format);
    }

    /** Removes comments and the commas before a closing bracket or brace, outside strings. */
    static String relax(String src) {
        StringBuilder out = new StringBuilder(src.length());
        int n = src.length();
        boolean inString = false, escaped = false;
        for (int i = 0; i < n; i++) {
            char c = src.charAt(i);
            if (inString) {
                out.append(c);
                if (escaped) escaped = false;
                else if (c == '\\') escaped = true;
                else if (c == '"') inString = false;
                continue;
            }
            if (c == '"') {
                inString = true;
                out.append(c);
            } else if (c == '/' && i + 1 < n && src.charAt(i + 1) == '/') {
                while (i < n && src.charAt(i) != '\n' && src.charAt(i) != '\r') i++;
                i--;
            } else if (c == '/' && i + 1 < n && src.charAt(i + 1) == '*') {
                int end = src.indexOf("*/", i + 2);
                if (end < 0) {
                    // An unterminated comment is not valid JSON either way.
                    out.append(src, i, n);
                    break;
                }
                i = end + 1;
                out.append(' ');
            } else {
                out.append(c);
            }
        }
        // A comma that only white space separates from a closing bracket goes.
        String s = out.toString();
        StringBuilder res = new StringBuilder(s.length());
        inString = false;
        escaped = false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (inString) {
                res.append(c);
                if (escaped) escaped = false;
                else if (c == '\\') escaped = true;
                else if (c == '"') inString = false;
            } else if (c == '"') {
                inString = true;
                res.append(c);
            } else if (c == ',') {
                int j = i + 1;
                while (j < s.length() && (s.charAt(j) == ' ' || s.charAt(j) == '\t' || s.charAt(j) == '\n' || s.charAt(j) == '\r')) j++;
                if (j >= s.length() || s.charAt(j) != '}' && s.charAt(j) != ']') res.append(c);
            } else {
                res.append(c);
            }
        }
        return res.toString();
    }

    /** Writes a value as a whole file: a JSON file holds no comments, a TOML file is a table. */
    public static String marshal(String format, JsonElement v) throws ConfigException {
        try {
            if (ConfigFiles.FORMAT_JSON.equals(format)) return writeJson(v);
            if (ConfigFiles.FORMAT_TOML.equals(format)) {
                if (!v.isJsonObject()) throw new ConfigException(ConfigException.VALUE, "A TOML document is a table.");
                return TomlWriter.document(v.getAsJsonObject());
            }
        } catch (IllegalArgumentException e) {
            throw new ConfigException(ConfigException.VALUE, e.getMessage(), e);
        }
        throw new ConfigException(ConfigException.VALUE, "unknown format " + format);
    }

    /**
     * Writes a JSON file as LeviLauncher for Windows does: indented by two spaces, lines ended by "\n", members in
     * order, empty containers as {@code {}} and {@code []}, numbers as their JSON text, and a line break at the end.
     */
    public static String writeJson(JsonElement v) {
        StringBuilder b = new StringBuilder();
        appendJson(b, v, 0);
        return b.append('\n').toString();
    }

    private static void indent(StringBuilder b, int level) {
        b.append('\n');
        for (int i = 0; i < level; i++) b.append("  ");
    }

    private static void appendJson(StringBuilder b, JsonElement v, int level) {
        if (v == null || v.isJsonNull()) {
            b.append("null");
        } else if (v.isJsonArray()) {
            JsonArray a = v.getAsJsonArray();
            b.append('[');
            for (int i = 0; i < a.size(); i++) {
                if (i > 0) b.append(',');
                indent(b, level + 1);
                appendJson(b, a.get(i), level + 1);
            }
            if (a.size() > 0) indent(b, level);
            b.append(']');
        } else if (v.isJsonObject()) {
            JsonObject o = v.getAsJsonObject();
            b.append('{');
            boolean first = true;
            for (Map.Entry<String, JsonElement> e : o.entrySet()) {
                if (!first) b.append(',');
                first = false;
                indent(b, level + 1);
                appendString(b, e.getKey());
                b.append(": ");
                appendJson(b, e.getValue(), level + 1);
            }
            if (o.size() > 0) indent(b, level);
            b.append('}');
        } else {
            JsonPrimitive p = v.getAsJsonPrimitive();
            if (p.isString()) appendString(b, p.getAsString());
            else if (p.isBoolean()) b.append(p.getAsBoolean());
            else b.append(JsonValues.numberText(p));
        }
    }

    /** A JSON string, escaped as .NET's relaxed JSON escaping does: no escape for markup, one for what is not text. */
    private static void appendString(StringBuilder b, String s) {
        b.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"': b.append("\\\""); break;
                case '\\': b.append("\\\\"); break;
                case '\b': b.append("\\b"); break;
                case '\f': b.append("\\f"); break;
                case '\n': b.append("\\n"); break;
                case '\r': b.append("\\r"); break;
                case '\t': b.append("\\t"); break;
                default:
                    if (escapes(c)) b.append(String.format("\\u%04X", (int) c));
                    else b.append(c);
            }
        }
        b.append('"');
    }

    private static boolean escapes(char c) {
        if (Character.isSurrogate(c)) return true;
        if (c == 0xFEFF) return true;
        if (c == ' ') return false;
        switch (Character.getType(c)) {
            case Character.CONTROL:
            case Character.SPACE_SEPARATOR:
            case Character.LINE_SEPARATOR:
            case Character.PARAGRAPH_SEPARATOR:
            case Character.PRIVATE_USE:
            case Character.UNASSIGNED:
                return true;
            default:
                return false;
        }
    }
}
