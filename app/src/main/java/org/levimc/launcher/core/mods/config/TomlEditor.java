package org.levimc.launcher.core.mods.config;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import org.levimc.launcher.core.mods.config.TomlScanner.Stmt;
import org.levimc.launcher.core.packages.engine.TextFormats;
import org.levimc.launcher.core.packages.engine.TomlWriter;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Gives the text of a TOML file that holds a new value, from the text of the file that holds the old one. It
 * changes the text only where the value differs: a key whose value changed holds the new value, written inline,
 * in place of the old one; a key or a table that is gone is removed with its lines; a new key goes after the last
 * key of its table, and a new table after the tables it belongs with. Every other character, comments included,
 * stays. When the change cannot be made so, the file is written whole, and holds no comments.
 */
public final class TomlEditor {
    /** The change cannot be made in the text of a file; the caller writes the whole file then. */
    static final class Unsupported extends Exception {
        Unsupported() {
            super("the change cannot be made in place", null, false, false);
        }
    }

    private static final class Edit {
        final int start, end, seq;
        final String text;

        Edit(int start, int end, String text, int seq) {
            this.start = start;
            this.end = end;
            this.text = text;
            this.seq = seq;
        }
    }

    private final String src;
    private final String nl;
    private final List<Stmt> stmts;
    private final Map<String, Stmt> leaves = new HashMap<>();
    private final Map<String, Stmt> headers = new HashMap<>();
    private final Set<String> containers = new HashSet<>();
    private final Map<String, Integer> elems = new HashMap<>();
    private final List<Edit> edits = new ArrayList<>();
    private final List<int[]> removed = new ArrayList<>();

    private TomlEditor(String src, List<Stmt> stmts) {
        this.src = src;
        this.stmts = stmts;
        this.nl = src.contains("\r\n") ? "\r\n" : "\n";
    }

    /**
     * Renders the new value of a TOML file. The edit is checked by reading the text back: it must say what it
     * was asked to say, or the file is written whole.
     */
    public static String render(String text, JsonObject old, JsonObject next) throws ConfigException {
        try {
            String edited = edit(text, old, next);
            JsonElement v = TextFormats.parseToml(edited.getBytes(StandardCharsets.UTF_8));
            if (JsonValues.equal(v, next)) return edited;
        } catch (Unsupported | TomlScanner.ScanException | IllegalArgumentException | StackOverflowError ignored) {
            // Written whole below.
        }
        try {
            return TomlWriter.document(next);
        } catch (IllegalArgumentException e) {
            throw new ConfigException(ConfigException.VALUE, e.getMessage(), e);
        }
    }

    /** The in-place edit alone; fails when it cannot be made. */
    static String edit(String text, JsonObject old, JsonObject next) throws Unsupported, TomlScanner.ScanException {
        List<Stmt> stmts = TomlScanner.scan(text);
        TomlEditor e = new TomlEditor(text, stmts);
        for (Stmt s : stmts) {
            switch (s.kind) {
                case TomlScanner.KV:
                    e.leaves.put(TomlScanner.pathKey(s.path), s);
                    break;
                case TomlScanner.TABLE:
                    e.headers.put(TomlScanner.pathKey(s.path), s);
                    break;
                default:
                    e.headers.put(TomlScanner.pathKey(s.path), s);
                    e.elems.merge(TomlScanner.pathKey(s.path.subList(0, s.path.size() - 1)), 1, Integer::sum);
            }
            for (int i = 1; i < s.path.size(); i++) e.containers.add(TomlScanner.pathKey(s.path.subList(0, i)));
            if (s.kind != TomlScanner.KV) e.containers.add(TomlScanner.pathKey(s.path));
        }
        e.object(new ArrayList<>(), old, next);
        return e.apply();
    }

    private String apply() {
        // Removals first, merged; then the other edits, in the order of the text.
        removed.sort((a, b) -> Integer.compare(a[0], b[0]));
        List<int[]> merged = new ArrayList<>();
        for (int[] r : removed) {
            int n = merged.size();
            if (n > 0 && r[0] <= merged.get(n - 1)[1]) {
                if (r[1] > merged.get(n - 1)[1]) merged.get(n - 1)[1] = r[1];
                continue;
            }
            merged.add(new int[]{r[0], r[1]});
        }
        List<Edit> all = new ArrayList<>(edits);
        for (int[] r : merged) all.add(new Edit(r[0], r[1], "", -1));
        Collections.sort(all, (a, b) -> a.start != b.start ? Integer.compare(a.start, b.start) : Integer.compare(a.seq, b.seq));
        StringBuilder b = new StringBuilder();
        int pos = 0;
        for (Edit ed : all) {
            if (ed.start < pos) continue;
            b.append(src, pos, ed.start).append(ed.text);
            pos = ed.end;
        }
        return b.append(src, pos, src.length()).toString();
    }

    private void insert(int at, String text) {
        edits.add(new Edit(at, at, text, edits.size()));
    }

    private void replace(int start, int end, String text) {
        edits.add(new Edit(start, end, text, edits.size()));
    }

    private static List<String> child(List<String> path, String k) {
        List<String> c = new ArrayList<>(path);
        c.add(k);
        return c;
    }

    private static String inline(JsonElement v) throws Unsupported {
        try {
            return TomlWriter.inline(v);
        } catch (IllegalArgumentException e) {
            throw new Unsupported();
        }
    }

    /** Edits the members of the table at path. */
    private void object(List<String> path, JsonObject old, JsonObject next) throws Unsupported {
        for (String k : old.keySet()) {
            if (!next.has(k)) remove(child(path, k));
        }
        for (String k : old.keySet()) {
            if (!next.has(k)) continue;
            value(child(path, k), old.get(k), next.get(k));
        }
        for (String k : next.keySet()) {
            if (old.has(k)) continue;
            add(path, k, next.get(k));
        }
    }

    /** Edits the value at path, which is in the text as a key with a value, a table or an array of tables. */
    private void value(List<String> path, JsonElement old, JsonElement next) throws Unsupported {
        if (JsonValues.equal(old, next)) return;
        String key = TomlScanner.pathKey(path);
        Stmt leaf = leaves.get(key);
        if (leaf != null) {
            replace(leaf.vs, leaf.ve, inline(next));
            return;
        }
        if (old.isJsonObject()) {
            if (!next.isJsonObject() || !containers.contains(key)) throw new Unsupported();
            object(path, old.getAsJsonObject(), next.getAsJsonObject());
            return;
        }
        if (old.isJsonArray()) {
            JsonArray o = old.getAsJsonArray();
            if (!next.isJsonArray() || elems.getOrDefault(key, 0) != o.size() || o.size() == 0) throw new Unsupported();
            JsonArray n = next.getAsJsonArray();
            for (JsonElement item : n) {
                if (!item.isJsonObject()) throw new Unsupported();
            }
            for (int i = 0; i < o.size() && i < n.size(); i++) {
                value(child(path, TomlScanner.elemToken(i)), o.get(i), n.get(i));
            }
            for (int i = n.size(); i < o.size(); i++) remove(child(path, TomlScanner.elemToken(i)));
            for (int i = o.size(); i < n.size(); i++) addElement(path, n.get(i).getAsJsonObject());
            return;
        }
        throw new Unsupported();
    }

    private static boolean hasPrefix(List<String> path, List<String> prefix) {
        if (path.size() < prefix.size()) return false;
        for (int i = 0; i < prefix.size(); i++) {
            if (!path.get(i).equals(prefix.get(i))) return false;
        }
        return true;
    }

    /** Takes the key or table at path out of the text, with its lines. */
    private void remove(List<String> path) {
        for (Stmt s : stmts) {
            if (!hasPrefix(s.path, path)) continue;
            if (s.kind == TomlScanner.KV) removed.add(new int[]{s.start, s.end});
            else removed.add(new int[]{s.start, sectionEnd(s)});
        }
    }

    /** The end of the lines of a header and the keys under it. */
    private int sectionEnd(Stmt h) {
        int end = h.end;
        boolean started = false;
        for (Stmt s : stmts) {
            if (s == h) {
                started = true;
                continue;
            }
            if (!started) continue;
            if (s.kind != TomlScanner.KV) break;
            end = s.end;
        }
        return end;
    }

    /** Puts a new key into the table at path. */
    private void add(List<String> path, String k, JsonElement v) throws Unsupported {
        if (TomlWriter.isTable(v) || TomlWriter.isTableArray(v)) {
            addTable(path, k, v);
            return;
        }
        String text = inline(v);
        List<String> dotted = new ArrayList<>();
        int at = keyPosition(path, dotted);
        dotted.add(k);
        insertLines(at, TomlWriter.path(dotted) + " = " + text);
    }

    /**
     * The offset after the last key of the table at path, or where its first key goes; dotted receives the keys
     * that a new key of a table made of dotted keys starts with.
     */
    private int keyPosition(List<String> path, List<String> dotted) throws Unsupported {
        if (path.isEmpty()) {
            int last = -1;
            int first = src.length();
            for (Stmt s : stmts) {
                if (s.kind != TomlScanner.KV) {
                    first = s.start;
                    break;
                }
                last = s.end;
            }
            return last >= 0 ? last : first;
        }
        Stmt header = headers.get(TomlScanner.pathKey(path));
        if (header != null) {
            int at = header.end;
            boolean after = false;
            for (Stmt s : stmts) {
                if (s == header) {
                    after = true;
                    continue;
                }
                if (!after) continue;
                if (s.kind != TomlScanner.KV) break;
                at = s.end;
            }
            return at;
        }
        // A table made of dotted keys: after the last of them.
        int at = -1;
        for (Stmt s : stmts) {
            if (s.kind == TomlScanner.KV && s.path.size() > path.size() && hasPrefix(s.path, path)) {
                int section = s.path.size() - s.keyLen;
                if (section > path.size()) throw new Unsupported();
                at = s.end;
                dotted.clear();
                dotted.addAll(s.path.subList(section, path.size()));
            }
        }
        if (at < 0) throw new Unsupported();
        return at;
    }

    /** Inserts a line at an offset that is the start of a line or the end of the text. */
    private void insertLines(int at, String line) {
        String text = line + nl;
        if (at > 0 && src.charAt(at - 1) != '\n') text = nl + text;
        insert(at, text);
    }

    /**
     * The offset after the tables that a new table in the table at path belongs with: after the last statement of
     * the sections below it, or else after the last statement of the text.
     */
    private int tablePosition(List<String> path) {
        int at = -1;
        for (Stmt s : stmts) {
            if (!path.isEmpty() && hasPrefix(s.path, path) && s.sec && s.end > at) at = s.end;
        }
        if (at < 0) {
            for (Stmt s : stmts) {
                if (s.end > at) at = s.end;
            }
        }
        return at < 0 ? src.length() : at;
    }

    private static void noElement(List<String> path) throws Unsupported {
        for (String t : path) {
            if (TomlScanner.isElemToken(t)) throw new Unsupported();
        }
    }

    /** Puts a new table, or array of tables, into the table at path. */
    private void addTable(List<String> path, String k, JsonElement v) throws Unsupported {
        noElement(path);
        List<String> keys = child(path, k);
        insertBlock(tablePosition(path), TomlWriter.document(wrap(keys, v)));
    }

    private static JsonObject wrap(List<String> keys, JsonElement v) {
        JsonElement wrapped = v;
        for (int i = keys.size() - 1; i >= 0; i--) {
            JsonObject o = new JsonObject();
            o.add(keys.get(i), wrapped);
            wrapped = o;
        }
        return wrapped.getAsJsonObject();
    }

    /** Appends an element to the array of tables at path. */
    private void addElement(List<String> path, JsonObject el) throws Unsupported {
        noElement(path);
        String header = "[[" + TomlWriter.path(path) + "]]\n";
        String body = "";
        if (el.size() > 0) {
            body = TomlWriter.document(wrap(path, el));
            String own = "[" + TomlWriter.path(path) + "]\n";
            if (body.startsWith(own)) body = body.substring(own.length());
        }
        // The elements after this one, if any, are later in the text; the new one goes after the last statement
        // under the array.
        insertBlock(arrayEnd(path), header + body);
    }

    private int arrayEnd(List<String> path) {
        int at = -1;
        for (Stmt s : stmts) {
            if (hasPrefix(s.path, path) && s.end > at) at = s.end;
        }
        return at < 0 ? src.length() : at;
    }

    /** Inserts the text of tables at an offset, set apart by a blank line. */
    private void insertBlock(int at, String text) {
        text = text.replace("\n", nl);
        if (at > 0) {
            if (src.charAt(at - 1) != '\n') text = nl + text;
            if (!src.substring(0, at).endsWith(nl + nl)) text = nl + text;
        }
        insert(at, text);
    }
}
