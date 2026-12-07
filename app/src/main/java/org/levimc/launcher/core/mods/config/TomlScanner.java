package org.levimc.launcher.core.mods.config;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Finds the statements of a TOML text: a key and its value, a {@code [table]} header or an
 * {@code [[array of tables]]} header, and where each lies in the text. It does not read the values
 * (the TOML parser does).
 */
final class TomlScanner {
    static final int KV = 0;
    static final int TABLE = 1;
    static final int ARRAY_TABLE = 2;

    /** A statement. */
    static final class Stmt {
        int kind;
        /**
         * The full path of the key, or of the table, as the keys of the value that the file represents, an
         * element of an array of tables being a token that begins with {@link #ELEM_MARK}.
         */
        List<String> path;
        /** The offsets of its lines, the line break included. */
        int start, end;
        /** The offsets of the value of a key. */
        int vs, ve;
        /** Whether it lies in a section: at or after a header. */
        boolean sec;
        /** The number of keys of a dotted key as written. */
        int keyLen;
    }

    /** The text cannot be scanned; the file is then written whole. */
    static final class ScanException extends Exception {
        ScanException() {
            super("cannot locate the TOML statements", null, false, false);
        }
    }

    static final String ELEM_MARK = "\u0001";

    static String elemToken(int i) {
        return ELEM_MARK + i;
    }

    static boolean isElemToken(String t) {
        return t.startsWith(ELEM_MARK);
    }

    static String pathKey(List<String> path) {
        return String.join("\u0000", path);
    }

    private final String src;
    private int pos;

    private TomlScanner(String src) {
        this.src = src;
    }

    /** Scans the statements of a TOML text. */
    static List<Stmt> scan(String text) throws ScanException {
        String body = text.startsWith("﻿") ? text.substring(1) : text;
        int bom = text.length() - body.length();
        TomlScanner s = new TomlScanner(body);
        List<Stmt> out = new ArrayList<>();
        List<String> table = null;
        Map<String, Integer> counts = new HashMap<>();
        while (s.pos < s.src.length()) {
            int line = s.pos;
            s.skipSpaces();
            if (s.pos >= s.src.length()) break;
            char c = s.src.charAt(s.pos);
            if (c == '\n' || c == '\r' || c == '#') {
                s.pos = s.lineEnd(s.pos);
            } else if (c == '[') {
                boolean array = s.src.startsWith("[[", s.pos);
                s.pos += array ? 2 : 1;
                List<String> keys = s.key();
                if (!s.src.startsWith("]", s.pos)) throw new ScanException();
                s.pos++;
                if (array) {
                    if (!s.src.startsWith("]", s.pos)) throw new ScanException();
                    s.pos++;
                }
                s.endOfLine();
                table = canonical(keys, array, counts);
                Stmt st = new Stmt();
                st.kind = array ? ARRAY_TABLE : TABLE;
                st.path = table;
                st.start = line + bom;
                st.end = s.pos + bom;
                st.sec = true;
                out.add(st);
            } else {
                List<String> keys = s.key();
                s.skipSpaces();
                if (s.pos >= s.src.length() || s.src.charAt(s.pos) != '=') throw new ScanException();
                s.pos++;
                s.skipSpaces();
                int vs = s.pos;
                s.value();
                int ve = s.pos;
                s.endOfLine();
                List<String> path = new ArrayList<>();
                if (table != null) path.addAll(table);
                path.addAll(keys);
                Stmt st = new Stmt();
                st.kind = KV;
                st.path = path;
                st.start = line + bom;
                st.end = s.pos + bom;
                st.vs = vs + bom;
                st.ve = ve + bom;
                st.sec = table != null;
                st.keyLen = keys.size();
                out.add(st);
            }
        }
        return out;
    }

    /** The path of a header: an array of tables that a header passes through stands for its last element. */
    private static List<String> canonical(List<String> keys, boolean array, Map<String, Integer> counts) {
        List<String> cur = new ArrayList<>();
        for (int i = 0; i < keys.size(); i++) {
            cur.add(keys.get(i));
            String key = pathKey(cur);
            boolean last = i == keys.size() - 1;
            int n = counts.getOrDefault(key, 0);
            if (last && array) {
                counts.put(key, n + 1);
                cur.add(elemToken(n));
            } else if (!last && n > 0) {
                cur.add(elemToken(n - 1));
            }
        }
        return cur;
    }

    private void skipSpaces() {
        while (pos < src.length() && (src.charAt(pos) == ' ' || src.charAt(pos) == '\t')) pos++;
    }

    /** The offset after the line break of the line that holds p. */
    private int lineEnd(int p) {
        int i = src.indexOf('\n', p);
        return i >= 0 ? i + 1 : src.length();
    }

    /** Takes the spaces and the comment after a statement and its line break. */
    private void endOfLine() throws ScanException {
        skipSpaces();
        if (pos >= src.length()) return;
        char c = src.charAt(pos);
        if (c == '#') {
            pos = lineEnd(pos);
        } else if (c == '\n') {
            pos++;
        } else if (c == '\r' && src.startsWith("\r\n", pos)) {
            pos += 2;
        } else {
            throw new ScanException();
        }
    }

    private static boolean isBare(char c) {
        return c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z' || c >= '0' && c <= '9' || c == '_' || c == '-';
    }

    /** Reads a dotted key. */
    private List<String> key() throws ScanException {
        List<String> keys = new ArrayList<>();
        while (true) {
            skipSpaces();
            if (pos >= src.length()) throw new ScanException();
            char c = src.charAt(pos);
            if (c == '"') {
                keys.add(basicString());
            } else if (c == '\'') {
                int end = src.indexOf('\'', pos + 1);
                int nl = src.indexOf('\n', pos + 1);
                if (end < 0 || nl >= 0 && nl < end) throw new ScanException();
                keys.add(src.substring(pos + 1, end));
                pos = end + 1;
            } else if (isBare(c)) {
                int start = pos;
                while (pos < src.length() && isBare(src.charAt(pos))) pos++;
                keys.add(src.substring(start, pos));
            } else {
                throw new ScanException();
            }
            skipSpaces();
            if (pos < src.length() && src.charAt(pos) == '.') {
                pos++;
                continue;
            }
            return keys;
        }
    }

    /** Reads a "string" on one line and returns what it says. */
    private String basicString() throws ScanException {
        StringBuilder b = new StringBuilder();
        int i = pos + 1;
        while (i < src.length()) {
            char c = src.charAt(i);
            if (c == '"') {
                pos = i + 1;
                return b.toString();
            }
            if (c == '\n') throw new ScanException();
            if (c == '\\') {
                i++;
                if (i >= src.length()) throw new ScanException();
                char e = src.charAt(i);
                switch (e) {
                    case 'b': b.append('\b'); break;
                    case 't': b.append('\t'); break;
                    case 'n': b.append('\n'); break;
                    case 'f': b.append('\f'); break;
                    case 'r': b.append('\r'); break;
                    case 'e': b.append((char) 0x1b); break;
                    case '"': case '\\': b.append(e); break;
                    case 'x': case 'u': case 'U': {
                        int n = e == 'x' ? 2 : e == 'u' ? 4 : 8;
                        if (i + n >= src.length()) throw new ScanException();
                        try {
                            long cp = Long.parseLong(src.substring(i + 1, i + 1 + n), 16);
                            if (cp > 0x10FFFF) throw new ScanException();
                            b.appendCodePoint((int) cp);
                        } catch (IllegalArgumentException ex) {
                            throw new ScanException();
                        }
                        i += n;
                        break;
                    }
                    default:
                        throw new ScanException();
                }
                i++;
            } else {
                b.append(c);
                i++;
            }
        }
        throw new ScanException();
    }

    /** Moves over a value. */
    private void value() throws ScanException {
        if (pos >= src.length()) throw new ScanException();
        char c = src.charAt(pos);
        if (c == '[' || c == '{') {
            nested();
            return;
        }
        if (c == '"' || c == '\'') {
            stringValue();
            return;
        }
        int start = pos;
        while (pos < src.length()) {
            char d = src.charAt(pos);
            if (d == ' ' || d == '\t' || d == '\r' || d == '\n' || d == '#' || d == ',' || d == ']' || d == '}') {
                if (pos == start) throw new ScanException();
                return;
            }
            pos++;
        }
        if (pos == start) throw new ScanException();
    }

    /** Moves over a string of any of the four kinds. */
    private void stringValue() throws ScanException {
        char q = src.charAt(pos);
        char[] three = new char[3];
        Arrays.fill(three, q);
        String triple = new String(three);
        if (src.startsWith(triple, pos)) {
            int i = pos + 3;
            while (i < src.length()) {
                if (q == '"' && src.charAt(i) == '\\') {
                    i += 2;
                    continue;
                }
                if (src.startsWith(triple, i)) {
                    i += 3;
                    for (int n = 0; n < 2 && i < src.length() && src.charAt(i) == q; n++) i++;
                    pos = i;
                    return;
                }
                i++;
            }
            throw new ScanException();
        }
        int i = pos + 1;
        while (i < src.length()) {
            char c = src.charAt(i);
            if (c == '\n') throw new ScanException();
            if (q == '"' && c == '\\') {
                i += 2;
                continue;
            }
            if (c == q) {
                pos = i + 1;
                return;
            }
            i++;
        }
        throw new ScanException();
    }

    /** Moves over an array or an inline table, which may span lines and hold comments. */
    private void nested() throws ScanException {
        int depth = 0;
        while (pos < src.length()) {
            char c = src.charAt(pos);
            switch (c) {
                case '[': case '{':
                    depth++;
                    pos++;
                    break;
                case ']': case '}':
                    depth--;
                    pos++;
                    if (depth == 0) return;
                    break;
                case '"': case '\'':
                    stringValue();
                    break;
                case '#':
                    pos = lineEnd(pos);
                    break;
                default:
                    pos++;
            }
        }
        throw new ScanException();
    }
}
