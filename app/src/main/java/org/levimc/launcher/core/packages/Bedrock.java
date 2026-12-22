package org.levimc.launcher.core.packages;

import org.levimc.launcher.core.mods.config.TextFormats;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/** Bedrock content (lip-workspace(7), "Bedrock content"): packs and worlds in archives. */
public final class Bedrock {
    static final String MANIFEST = "manifest.json", LEVEL_DAT = "level.dat", LEVEL_NAME = "levelname.txt";
    static final String WORLD_BEHAVIOR_PACKS = "world_behavior_packs.json", WORLD_RESOURCE_PACKS = "world_resource_packs.json";
    private static final Pattern UUID = Pattern.compile("[0-9A-Fa-f]{8}-[0-9A-Fa-f]{4}-[0-9A-Fa-f]{4}-[0-9A-Fa-f]{4}-[0-9A-Fa-f]{12}");

    private Bedrock() {
    }

    /** A pack: the directory of its manifest.json in an archive ("" for the root), its pack id and kinds. */
    public static final class Pack {
        public final String dir, id;
        /** The header.version of its manifest.json. */
        public final JsonElement version;
        public final boolean behavior, resource, skin;
        /** header.name, or null. */
        public final String name;

        Pack(String dir, String id, JsonElement version, boolean behavior, boolean resource, boolean skin, String name) {
            this.dir = dir;
            this.id = id;
            this.version = version;
            this.behavior = behavior;
            this.resource = resource;
            this.skin = skin;
            this.name = name;
        }

        /** header.version as text: a string, or the numbers of an array joined by '.'. */
        public String versionText() {
            if (version == null) return "";
            if (version.isJsonPrimitive()) return version.getAsString();
            if (!version.isJsonArray()) return "";
            List<String> parts = new ArrayList<>();
            for (JsonElement e : version.getAsJsonArray()) if (e.isJsonPrimitive()) parts.add(e.getAsString());
            return String.join(".", parts);
        }
    }

    /**
     * The pack a manifest.json is (a JSON object, read leniently, whose header.uuid is a UUID and that has a
     * header.version); null when it is not one.
     */
    public static Pack pack(byte[] manifest, String dir) {
        JsonObject root = lenientObject(manifest);
        JsonElement h = root == null ? null : root.get("header");
        if (h == null || !h.isJsonObject()) return null;
        JsonObject header = h.getAsJsonObject();
        JsonElement uuid = header.get("uuid");
        if (uuid == null || !uuid.isJsonPrimitive() || !uuid.getAsJsonPrimitive().isString()
                || !UUID.matcher(uuid.getAsString()).matches() || !header.has("version")) {
            return null;
        }
        boolean behavior = false, resource = false, skin = false;
        JsonElement modules = root.get("modules");
        if (modules != null && modules.isJsonArray()) {
            for (JsonElement m : modules.getAsJsonArray()) {
                if (!m.isJsonObject()) continue;
                JsonElement t = m.getAsJsonObject().get("type");
                String type = t != null && t.isJsonPrimitive() && t.getAsJsonPrimitive().isString() ? t.getAsString() : "";
                switch (type) {
                    case "resources": resource = true; break;
                    case "data": case "script": case "javascript": behavior = true; break;
                    case "skin_pack": skin = true; break;
                    default: break;
                }
            }
        }
        JsonElement n = header.get("name");
        String name = n != null && n.isJsonPrimitive() && n.getAsJsonPrimitive().isString() ? n.getAsString() : null;
        return new Pack(dir, uuid.getAsString().toLowerCase(Locale.ROOT), header.get("version"), behavior, resource, skin, name);
    }

    /** The parent directory of an archive path ("" at the root). */
    static String parent(String path) {
        int k = path.lastIndexOf('/');
        return k < 0 ? "" : path.substring(0, k);
    }

    static int depth(String dir) {
        if (dir.isEmpty()) return 0;
        int n = 1;
        for (int i = 0; i < dir.length(); i++) if (dir.charAt(i) == '/') n++;
        return n;
    }

    /** The directories of the files that have the name {@code name}, in archive order, each once. */
    static List<String> dirsOf(List<String> files, String name) {
        Set<String> dirs = new LinkedHashSet<>();
        for (String f : files) if (f.equals(name) || f.endsWith("/" + name)) dirs.add(parent(f));
        return new ArrayList<>(dirs);
    }

    /** Of directories, the one with the fewest segments, the first in ordinal order of several; null for none. */
    static String shallowest(List<String> dirs) {
        String best = null;
        for (String d : dirs) {
            if (best == null || depth(d) < depth(best) || depth(d) == depth(best) && d.compareTo(best) < 0) best = d;
        }
        return best;
    }

    /**
     * The world name (lip-workspace(7), "Bedrock content"): the first line of levelname.txt cleaned, else the last
     * segment of the path of {@code url} (the first of urls, or src) without its extension, else "world".
     */
    public static String worldName(String levelName, String url) {
        String name = clean(levelName);
        if (!name.isEmpty()) return name;
        String path = url == null ? "" : url;
        try {
            URI u = new URI(path);
            if (u.getRawPath() != null) path = u.getPath();
        } catch (Exception e) {
            int k = path.indexOf('?');
            if (k < 0) k = path.indexOf('#');
            if (k >= 0) path = path.substring(0, k);
        }
        while (path.endsWith("/")) path = path.substring(0, path.length() - 1);
        String last = path.substring(path.lastIndexOf('/') + 1);
        int dot = last.lastIndexOf('.');
        if (dot > 0) last = last.substring(0, dot);
        name = clean(last);
        return name.isEmpty() ? "world" : name;
    }

    private static String clean(String s) {
        if (s == null) return "";
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < s.trim().length(); i++) {
            char c = s.trim().charAt(i);
            b.append("/\\:*?\"<>|".indexOf(c) >= 0 || Character.isISOControl(c) ? '_' : c);
        }
        int end = b.length();
        while (end > 0 && (b.charAt(end - 1) == '.' || b.charAt(end - 1) == ' ')) end--;
        return b.substring(0, end);
    }

    /** The first line of a levelname.txt, without a byte order mark. */
    static String firstLine(InputStream in) throws IOException {
        try (BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            String line = r.readLine();
            if (line == null) return "";
            return line.startsWith("﻿") ? line.substring(1) : line;
        }
    }

    /** A JSON object read as Bedrock writes JSON (comments, trailing commas); null when it is not one. */
    public static JsonObject lenientObject(byte[] data) {
        JsonElement v = lenient(data);
        return v != null && v.isJsonObject() ? v.getAsJsonObject() : null;
    }

    /** A JSON array read as Bedrock writes JSON; null when it is not one. */
    static JsonArray lenientArray(byte[] data) {
        JsonElement v = lenient(data);
        return v != null && v.isJsonArray() ? v.getAsJsonArray() : null;
    }

    static JsonElement lenient(byte[] data) {
        if (data == null) return null;
        try {
            return TextFormats.parseJson(stripExtensions(TextFormats.utf8(data)).getBytes(StandardCharsets.UTF_8));
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /** Removes comments and trailing commas outside strings. */
    static String stripExtensions(String s) {
        StringBuilder out = new StringBuilder(s.length());
        boolean inString = false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (inString) {
                out.append(c);
                if (c == '\\' && i + 1 < s.length()) out.append(s.charAt(++i));
                else if (c == '"') inString = false;
                continue;
            }
            if (c == '"') {
                inString = true;
                out.append(c);
            } else if (c == '/' && i + 1 < s.length() && s.charAt(i + 1) == '/') {
                while (i < s.length() && s.charAt(i) != '\n') i++;
                if (i < s.length()) out.append('\n');
            } else if (c == '/' && i + 1 < s.length() && s.charAt(i + 1) == '*') {
                i += 2;
                while (i + 1 < s.length() && !(s.charAt(i) == '*' && s.charAt(i + 1) == '/')) i++;
                i++;
                out.append(' ');
            } else if (c == ']' || c == '}') {
                int j = out.length() - 1;
                while (j >= 0 && Character.isWhitespace(out.charAt(j))) j--;
                if (j >= 0 && out.charAt(j) == ',') out.deleteCharAt(j);
                out.append(c);
            } else {
                out.append(c);
            }
        }
        return out.toString();
    }
}
