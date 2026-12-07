package org.levimc.launcher.core.mods.config;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

import java.math.BigDecimal;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Helpers for the JSON values a configuration file holds. A value is a Gson element: an object keeps its
 * members in order, a number is a {@link java.math.BigDecimal} or a {@code Long} (TOML integers).
 */
public final class JsonValues {
    private static final Pattern NUMBER = Pattern.compile("-?(0|[1-9][0-9]*)(\\.[0-9]+)?([eE][+-]?[0-9]+)?");

    private JsonValues() {
    }

    /** Whether text is exactly one JSON number. */
    public static boolean validNumber(String text) {
        return text != null && NUMBER.matcher(text).matches();
    }

    /** The number of a JSON number text; the caller checks {@link #validNumber} first. */
    public static JsonPrimitive number(String text) {
        return new JsonPrimitive(new BigDecimal(text));
    }

    /** The text of a number primitive. */
    public static String numberText(JsonPrimitive p) {
        return p.getAsNumber().toString();
    }

    /** The value of a number primitive. */
    public static BigDecimal decimal(JsonPrimitive p) {
        Number n = p.getAsNumber();
        if (n instanceof BigDecimal) return (BigDecimal) n;
        if (n instanceof Long || n instanceof Integer) return BigDecimal.valueOf(n.longValue());
        return new BigDecimal(n.toString());
    }

    /** Whether two values are the same JSON value: objects with equal members in any order, arrays in order. */
    public static boolean equal(JsonElement a, JsonElement b) {
        if (a == null || b == null) return a == b;
        if (a.isJsonNull() || b.isJsonNull()) return a.isJsonNull() && b.isJsonNull();
        if (a.isJsonObject()) {
            if (!b.isJsonObject()) return false;
            JsonObject x = a.getAsJsonObject(), y = b.getAsJsonObject();
            if (x.size() != y.size()) return false;
            for (Map.Entry<String, JsonElement> e : x.entrySet()) {
                if (!y.has(e.getKey()) || !equal(e.getValue(), y.get(e.getKey()))) return false;
            }
            return true;
        }
        if (a.isJsonArray()) {
            if (!b.isJsonArray()) return false;
            JsonArray x = a.getAsJsonArray(), y = b.getAsJsonArray();
            if (x.size() != y.size()) return false;
            for (int i = 0; i < x.size(); i++) {
                if (!equal(x.get(i), y.get(i))) return false;
            }
            return true;
        }
        if (!b.isJsonPrimitive()) return false;
        JsonPrimitive x = a.getAsJsonPrimitive(), y = b.getAsJsonPrimitive();
        if (x.isNumber() || y.isNumber()) {
            return x.isNumber() && y.isNumber() && decimal(x).compareTo(decimal(y)) == 0;
        }
        if (x.isBoolean() || y.isBoolean()) {
            return x.isBoolean() && y.isBoolean() && x.getAsBoolean() == y.getAsBoolean();
        }
        return x.getAsString().equals(y.getAsString());
    }

    /** Whether the value is, or holds, a null. */
    public static boolean hasNull(JsonElement v) {
        if (v == null || v.isJsonNull()) return true;
        if (v.isJsonObject()) {
            for (Map.Entry<String, JsonElement> e : v.getAsJsonObject().entrySet()) {
                if (hasNull(e.getValue())) return true;
            }
        } else if (v.isJsonArray()) {
            for (JsonElement e : v.getAsJsonArray()) {
                if (hasNull(e)) return true;
            }
        }
        return false;
    }

    /** The JSON Pointer token of a member name or an index. */
    public static String escapeToken(String t) {
        return t.replace("~", "~0").replace("/", "~1");
    }

    /** The pointer of a member of the value at a location. */
    public static String child(String location, String member) {
        return location + "/" + escapeToken(member);
    }

    /** The pointer of an element of the array at a location. */
    public static String child(String location, int index) {
        return location + "/" + index;
    }
}
