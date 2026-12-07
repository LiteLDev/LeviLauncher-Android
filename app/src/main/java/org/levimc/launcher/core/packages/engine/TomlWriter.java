package org.levimc.launcher.core.packages.engine;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Writes a JSON value as TOML, the way LeviLauncher for Windows does: a document that reads back as the same
 * value, ending with a line break. Members that are scalars, arrays without tables or empty objects come first
 * as {@code key = value}; then each non-empty object as a {@code [table]} (without a header of its own when
 * all its members have one); then each array of objects, at least one of which holds a non-empty object or an
 * array with an object, as an {@code [[array of tables]]}. Any other object is written inline. Keys are bare
 * when they can be, otherwise basic strings. TOML holds no null: writing one is an
 * {@link IllegalArgumentException}.
 */
public final class TomlWriter {
    private TomlWriter() {
    }

    /** Writes an object as a whole TOML document. */
    public static String document(JsonObject o) {
        StringBuilder b = new StringBuilder();
        table(b, o, new ArrayList<>());
        return b.toString();
    }

    /** A key as TOML writes it: bare when it can be, otherwise a basic string. */
    public static String key(String k) {
        if (k.isEmpty()) return quote(k);
        for (int i = 0; i < k.length(); i++) {
            if (!isBare(k.charAt(i))) return quote(k);
        }
        return k;
    }

    /** A dotted key of the given parts. */
    public static String path(List<String> path) {
        StringBuilder b = new StringBuilder();
        for (String k : path) {
            if (b.length() > 0) b.append('.');
            b.append(key(k));
        }
        return b.toString();
    }

    private static boolean isBare(char c) {
        return c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z' || c >= '0' && c <= '9' || c == '_' || c == '-';
    }

    /** Whether {@link #document} writes the value as a {@code [table]}: a non-empty object. */
    public static boolean isTable(JsonElement v) {
        return v != null && v.isJsonObject() && v.getAsJsonObject().size() > 0;
    }

    /** Whether {@link #document} writes the value as an {@code [[array of tables]]}. */
    public static boolean isTableArray(JsonElement v) {
        if (v == null || !v.isJsonArray() || v.getAsJsonArray().size() == 0) return false;
        for (JsonElement item : v.getAsJsonArray()) {
            if (!item.isJsonObject()) return false;
        }
        for (JsonElement item : v.getAsJsonArray()) {
            for (Map.Entry<String, JsonElement> m : item.getAsJsonObject().entrySet()) {
                if (isTable(m.getValue())) return true;
                if (m.getValue().isJsonArray()) {
                    for (JsonElement e : m.getValue().getAsJsonArray()) {
                        if (e.isJsonObject()) return true;
                    }
                }
            }
        }
        return false;
    }

    private static boolean isHeaded(JsonElement v) {
        return isTable(v) || isTableArray(v);
    }

    private static void separate(StringBuilder b) {
        if (b.length() > 0) b.append('\n');
    }

    private static void table(StringBuilder b, JsonObject table, List<String> path) {
        List<String> tables = new ArrayList<>();
        List<String> tableArrays = new ArrayList<>();
        for (Map.Entry<String, JsonElement> e : table.entrySet()) {
            if (isTable(e.getValue())) {
                tables.add(e.getKey());
            } else if (isTableArray(e.getValue())) {
                tableArrays.add(e.getKey());
            } else {
                b.append(key(e.getKey())).append(" = ");
                inline(b, e.getValue());
                b.append('\n');
            }
        }
        for (String k : tables) {
            JsonObject sub = table.get(k).getAsJsonObject();
            List<String> subPath = new ArrayList<>(path);
            subPath.add(k);
            boolean headed = true;
            for (Map.Entry<String, JsonElement> m : sub.entrySet()) {
                if (!isHeaded(m.getValue())) {
                    headed = false;
                    break;
                }
            }
            if (!headed) {
                separate(b);
                b.append('[').append(path(subPath)).append("]\n");
            }
            table(b, sub, subPath);
        }
        for (String k : tableArrays) {
            List<String> subPath = new ArrayList<>(path);
            subPath.add(k);
            for (JsonElement item : table.get(k).getAsJsonArray()) {
                separate(b);
                b.append("[[").append(path(subPath)).append("]]\n");
                table(b, item.getAsJsonObject(), subPath);
            }
        }
    }

    /** A value as it stands on the right of {@code key = }. */
    public static String inline(JsonElement v) {
        StringBuilder b = new StringBuilder();
        inline(b, v);
        return b.toString();
    }

    private static void inline(StringBuilder b, JsonElement v) {
        if (v == null || v.isJsonNull()) throw new IllegalArgumentException("TOML has no null");
        if (v.isJsonObject()) {
            JsonObject o = v.getAsJsonObject();
            if (o.size() == 0) {
                b.append("{}");
                return;
            }
            b.append("{ ");
            boolean first = true;
            for (Map.Entry<String, JsonElement> e : o.entrySet()) {
                if (!first) b.append(", ");
                first = false;
                b.append(key(e.getKey())).append(" = ");
                inline(b, e.getValue());
            }
            b.append(" }");
        } else if (v.isJsonArray()) {
            JsonArray a = v.getAsJsonArray();
            b.append('[');
            for (int i = 0; i < a.size(); i++) {
                if (i > 0) b.append(", ");
                inline(b, a.get(i));
            }
            b.append(']');
        } else {
            JsonPrimitive p = v.getAsJsonPrimitive();
            if (p.isString()) b.append(quote(p.getAsString()));
            else if (p.isBoolean()) b.append(p.getAsBoolean());
            else b.append(number(p.getAsNumber().toString()));
        }
    }

    /** A JSON number as a TOML integer or float of the same value. */
    static String number(String text) {
        if (text.indexOf('.') >= 0 || text.indexOf('e') >= 0 || text.indexOf('E') >= 0) return text;
        try {
            return Long.toString(Long.parseLong(text));
        } catch (NumberFormatException tooLarge) {
            // An integer beyond 64 bits is a float.
        }
        double d = new BigInteger(text).doubleValue();
        if (Double.isInfinite(d)) throw new IllegalArgumentException("number out of range");
        String s = formatDouble(d);
        return s.indexOf('E') >= 0 || s.indexOf('.') >= 0 ? s : s + ".0";
    }

    /** The shortest text that reads back as {@code d}: fixed for decimal exponents -5 to 14, else d.dddE+XX. */
    private static String formatDouble(double d) {
        if (d == 0) return 1 / d < 0 ? "-0" : "0";
        BigDecimal bd = new BigDecimal(Double.toString(d)).stripTrailingZeros();
        int exp = bd.precision() - bd.scale() - 1;
        if (exp >= -5 && exp < 15) return bd.toPlainString();
        String digits = bd.unscaledValue().abs().toString();
        StringBuilder b = new StringBuilder();
        if (bd.signum() < 0) b.append('-');
        b.append(digits.charAt(0));
        if (digits.length() > 1) b.append('.').append(digits, 1, digits.length());
        b.append('E').append(exp < 0 ? '-' : '+');
        int abs = Math.abs(exp);
        if (abs < 10) b.append('0');
        return b.append(abs).toString();
    }

    /** A TOML basic string, with {@code "}, {@code \} and the control characters escaped. */
    public static String quote(String s) {
        StringBuilder b = new StringBuilder("\"");
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"': b.append("\\\""); break;
                case '\\': b.append("\\\\"); break;
                case '\b': b.append("\\b"); break;
                case '\t': b.append("\\t"); break;
                case '\n': b.append("\\n"); break;
                case '\f': b.append("\\f"); break;
                case '\r': b.append("\\r"); break;
                default:
                    if (c < 0x20 || c >= 0x7F && c <= 0x9F) b.append(String.format("\\u%04X", (int) c));
                    else b.append(c);
            }
        }
        return b.append('"').toString();
    }
}
