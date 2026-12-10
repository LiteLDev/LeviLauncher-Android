package org.levimc.launcher.core.packages.engine;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The packages of a source {@code curseforge.com/<project>}, which the engine defines itself from the files of that
 * project of CurseForge instead of reading them from a repository (lip-package(7), "CurseForge"), for the client
 * workspaces of LeviLauncher (a port of the desktop's {@code engine/curseforge.go}):
 * <ul>
 * <li>one package per installable file (an available .mcaddon, .mcpack or .mcworld with an https:// download URL), of
 * the version {@code <file id>.0.0}, {@code -beta} or {@code -alpha} by its release type;</li>
 * <li>its entry is for the side "client" and the platform of the workspace, has the file as its asset, and depends on
 * {@code curseforge.com/<modId>} ("*") for each required dependency of the file;</li>
 * <li>a behavior pack and a resource pack released together as two files ({@link #fileGroups}) are one package: the
 * package of either file has both files as assets and the dependencies of both;</li>
 * <li>the protocol makes the package depend on the server with the game lines of the file. A client workspace has no
 * server, so instead a file whose game lines all miss the game of the instance is no package of it: a dependency on a
 * project installs its newest file for the game of the instance.</li>
 * </ul>
 * These packages are in no repository and have no commit; they are installed, updated and uninstalled like others.
 */
public final class CurseForge {
    /** Reads a URL of the CurseForge API (with its API key); an IOException when it cannot. */
    public interface Reader {
        byte[] get(String url) throws IOException;
    }

    static final String HOST = "curseforge.com";
    public static final String API = "https://api.curseforge.com/v1";
    /** The game id of Minecraft Bedrock. */
    static final int BEDROCK = 78022;
    static final int PAGE_SIZE = 50;
    /** How far apart the files of one release may be uploaded. */
    private static final long RELEASE_WINDOW_SECONDS = 30 * 60;

    private static final Pattern LOCATION = Pattern.compile("(?i)curseforge\\.com/([1-9][0-9]*)");
    private static final Pattern GAME = Pattern.compile("([0-9]+)\\.([0-9]+)(?:\\.([0-9]+))?");
    private static final String[] TYPES = {"mcaddon", "mcpack", "mcworld"};

    private CurseForge() {
    }

    /** Whether a remote repository location names the packages of a CurseForge project. */
    public static boolean is(String location) {
        return location != null && LOCATION.matcher(location).matches();
    }

    /** The package id of a CurseForge project. */
    public static String id(long projectId) {
        return HOST + "/" + projectId;
    }

    static String projectId(String location) {
        Matcher m = LOCATION.matcher(location);
        return m.matches() ? m.group(1) : "";
    }

    /** The version of the package of the file {@code fileId}, whose release type (1 release, 2 beta, 3 alpha) is given. */
    public static String fileVersion(long fileId, long releaseType) {
        String v = fileId + ".0.0";
        if (releaseType == 1) return v;
        return v + (releaseType == 2 ? "-beta" : "-alpha");
    }

    /** The packages of a project, from the highest version to the lowest. */
    static final class Project {
        final List<SemVer> versions = new ArrayList<>();
        final Map<String, byte[]> files = new HashMap<>();

        byte[] packageFile(String version) {
            return files.get(version);
        }
    }

    /** What the engine reads of a file of the API. */
    static final class FileInfo {
        long id;
        String fileName = "";
        long releaseType;
        List<String> gameVersions = new ArrayList<>();
        /** Seconds since the epoch, or null without a valid fileDate. */
        Long date;
        boolean available;
        String downloadUrl;
        final Set<Long> requiredDeps = new LinkedHashSet<>();
    }

    /** Reads the project of a location and its files; a failure to read it is {@code NETWORK}. */
    static Project load(String location, Reader read, String platform, String gameVersion) throws PackageException {
        String project = projectId(location);
        String id = HOST + "/" + project;
        if (read == null) {
            throw new PackageException(PackageException.Kind.NETWORK, location, "This build of LeviLauncher has no"
                    + " CurseForge API key, so it cannot read the project " + id + " of CurseForge.");
        }
        JsonElement described = data(read, API + "/mods/" + project, id);
        JsonObject info = described.isJsonObject() ? described.getAsJsonObject() : null;
        if (info == null || !info.has("gameId")) {
            throw new PackageException(PackageException.Kind.NETWORK, location, "CurseForge describes the project " + id
                    + " in a form the package manager does not read.");
        }
        if (number(info.get("gameId")) != BEDROCK) {
            throw new PackageException(PackageException.Kind.INVALID_PACKAGE, location, "The project " + id
                    + " of CurseForge is not one of Minecraft Bedrock.");
        }
        String name = string(info.get("name"));
        String summary = string(info.get("summary"));
        String logo = null;
        if (info.get("logo") instanceof JsonObject) {
            JsonObject l = info.getAsJsonObject("logo");
            for (String k : new String[] {"thumbnailUrl", "url"}) {
                String u = string(l.get(k));
                if (u != null && u.startsWith("https://")) {
                    logo = u;
                    break;
                }
            }
        }
        long[] game = parseClientGame(gameVersion);

        List<FileInfo> all = new ArrayList<>();
        for (int index = 0; ; index += PAGE_SIZE) {
            JsonElement page = data(read, API + "/mods/" + project + "/files?index=" + index + "&pageSize=" + PAGE_SIZE, id);
            if (!page.isJsonArray()) {
                throw new PackageException(PackageException.Kind.NETWORK, location, "CurseForge lists the files of " + id
                        + " in a form the package manager does not read.");
            }
            JsonArray files = page.getAsJsonArray();
            for (JsonElement e : files) {
                if (!e.isJsonObject()) continue;
                FileInfo f = fileInfo(e.getAsJsonObject());
                if (f == null) continue;
                if (game != null) {
                    List<long[]> lines = gameLines(f.gameVersions);
                    boolean hit = lines.isEmpty();
                    for (long[] l : lines) hit |= contains(l, game);
                    if (!hit) continue;
                }
                if (installable(f)) all.add(f);
            }
            if (files.size() < PAGE_SIZE) break;
        }
        Map<Long, FileInfo> byId = new HashMap<>();
        for (FileInfo f : all) byId.put(f.id, f);
        Map<Long, List<Long>> groups = fileGroups(all);
        Project out = new Project();
        for (FileInfo f : all) {
            List<FileInfo> files = new ArrayList<>();
            files.add(f);
            for (Long sibling : groups.getOrDefault(f.id, Collections.<Long>emptyList())) {
                if (sibling != f.id) files.add(byId.get(sibling));
            }
            String version = fileVersion(f.id, f.releaseType);
            SemVer v = SemVer.parse(version);
            if (v == null || out.files.containsKey(v.toString())) continue;
            out.versions.add(v);
            out.files.put(v.toString(), packageFile(id, name, summary, logo, files, platform, v.toString())
                    .getBytes(StandardCharsets.UTF_8));
        }
        out.versions.sort(Collections.reverseOrder());
        return out;
    }

    private static JsonElement data(Reader read, String url, String id) throws PackageException {
        byte[] body;
        try {
            body = read.get(url);
        } catch (IOException e) {
            throw new PackageException(PackageException.Kind.NETWORK, id, "Could not read " + url + " of CurseForge: "
                    + e.getMessage(), e);
        }
        try {
            JsonElement root = TextFormats.parseJson(body);
            JsonElement data = root != null && root.isJsonObject() ? root.getAsJsonObject().get("data") : null;
            if (data != null && !data.isJsonNull()) return data;
        } catch (IllegalArgumentException ignored) {
            // reported below
        }
        throw new PackageException(PackageException.Kind.NETWORK, id, "CurseForge answered about " + id
                + " in a form the package manager does not read.");
    }

    static FileInfo fileInfo(JsonObject o) {
        if (!(o.get("id") instanceof JsonPrimitive) || !o.getAsJsonPrimitive("id").isNumber()) return null;
        FileInfo f = new FileInfo();
        f.id = number(o.get("id"));
        if (f.id < 0) return null;
        String fileName = string(o.get("fileName"));
        f.fileName = fileName == null ? "" : fileName;
        f.releaseType = number(o.get("releaseType"));
        f.available = o.get("isAvailable") instanceof JsonPrimitive && o.getAsJsonPrimitive("isAvailable").isBoolean()
                && o.get("isAvailable").getAsBoolean();
        f.downloadUrl = string(o.get("downloadUrl"));
        if (o.get("gameVersions") instanceof JsonArray) {
            for (JsonElement v : o.getAsJsonArray("gameVersions")) {
                String s = string(v);
                if (s != null) f.gameVersions.add(s);
            }
        }
        String date = string(o.get("fileDate"));
        if (date != null) {
            try {
                f.date = OffsetDateTime.parse(date).toEpochSecond();
            } catch (DateTimeParseException ignored) {
                f.date = null;
            }
        }
        if (o.get("dependencies") instanceof JsonArray) {
            for (JsonElement d : o.getAsJsonArray("dependencies")) {
                if (!d.isJsonObject()) continue;
                long relation = number(d.getAsJsonObject().get("relationType"));
                long mod = number(d.getAsJsonObject().get("modId"));
                if (relation == 3 && mod > 0) f.requiredDeps.add(mod);
            }
        }
        return f;
    }

    /** Whether a file is installable: available, with an https:// download URL and of an installable type. */
    static boolean installable(FileInfo f) {
        return f.available && f.downloadUrl != null && f.downloadUrl.startsWith("https://") && !type(f.fileName).isEmpty();
    }

    /** The asset type of a file name ("mcaddon", "mcpack", "mcworld"), or "". */
    static String type(String name) {
        for (String t : TYPES) {
            if (name.length() > t.length() + 1 && name.regionMatches(true, name.length() - t.length() - 1, "." + t, 0, t.length() + 1)) {
                return t;
            }
        }
        return "";
    }

    private static String packageFile(String id, String name, String summary, String logo, List<FileInfo> files,
                                      String platform, String version) {
        JsonObject entry = new JsonObject();
        entry.addProperty("side", Manifest.SIDE_CLIENT);
        entry.addProperty("platform", platform);
        JsonObject deps = new JsonObject();
        JsonArray assets = new JsonArray();
        for (FileInfo f : files) {
            for (long mod : f.requiredDeps) {
                String dep = HOST + "/" + mod;
                if (!dep.equalsIgnoreCase(id)) deps.addProperty(dep, "*");
            }
            JsonObject asset = new JsonObject();
            asset.addProperty("type", type(f.fileName).toLowerCase(Locale.ROOT));
            JsonArray urls = new JsonArray();
            urls.add(f.downloadUrl);
            asset.add("urls", urls);
            assets.add(asset);
        }
        if (deps.size() > 0) entry.add("deps", deps);
        entry.add("assets", assets);

        JsonObject meta = new JsonObject();
        if (name != null) meta.addProperty("name", name);
        meta.addProperty("description", summary != null && !summary.trim().isEmpty() ? summary.trim()
                : "The file " + files.get(0).id + " of " + id + " on CurseForge.");
        if (logo != null) meta.addProperty("logo", logo);
        JsonArray entries = new JsonArray();
        entries.add(entry);
        JsonObject variants = new JsonObject();
        variants.add("", entries);
        JsonObject file = new JsonObject();
        file.addProperty("format", 4);
        file.addProperty("id", id);
        file.addProperty("version", version);
        file.add("info", meta);
        file.add("variants", variants);
        return TomlWriter.document(file);
    }

    /** An archive whose only file is the package file {@code lip.toml}. */
    static Archive archive(byte[] packageFile) {
        List<String> list = Collections.singletonList(Manifest.FILE);
        return new Archive() {
            @Override
            List<String> files() {
                return list;
            }

            @Override
            InputStream open(String path) {
                return new ByteArrayInputStream(packageFile);
            }
        };
    }

    // ---- game lines ----

    /** Whether the line {minor, from} (1.minor.from to 1.minor.from+9) contains the game {minor, patch}. */
    static boolean contains(long[] line, long[] game) {
        return game[0] == line[0] && game[1] >= line[1] && game[1] < line[1] + 10;
    }

    /**
     * The game lines of the gameVersions of a file: a string of two or three decimal numbers names the game 1.B.C for
     * 1.B and 1.B.C, and 1.A.B for A.B and A.B.C when A is not 1 (CurseForge names the game 1.26.60 as 26.60); the
     * line of 1.X.P is {X, L}, L the patch rounded down to a multiple of 10. Other strings are ignored.
     */
    static List<long[]> gameLines(List<String> versions) {
        List<long[]> lines = new ArrayList<>();
        for (String s : versions) {
            Matcher m = GAME.matcher(s);
            if (!m.matches()) continue;
            long first, second, third;
            try {
                first = Long.parseLong(m.group(1));
                second = Long.parseLong(m.group(2));
                third = m.group(3) == null ? 0 : Long.parseLong(m.group(3));
            } catch (NumberFormatException e) {
                continue;
            }
            long minor = first, patch = second;
            if (first == 1) {
                minor = second;
                patch = third;
            }
            long[] line = {minor, patch / 10 * 10};
            boolean seen = false;
            for (long[] l : lines) seen |= l[0] == line[0] && l[1] == line[1];
            if (!seen) lines.add(line);
        }
        return lines;
    }

    /**
     * The game version of a client instance ("1.21.130.3", or "1.21.13001.0" where the patch and hotfix are packed
     * together) as {minor, patch}; null when it is none.
     */
    static long[] parseClientGame(String v) {
        if (v == null) return null;
        String[] parts = v.trim().split("\\.");
        if (parts.length < 3 || !parts[0].equals("1")) return null;
        try {
            long minor = Long.parseLong(parts[1]), patch = Long.parseLong(parts[2]);
            if (patch >= 1000) patch /= 100;
            return new long[] {minor, patch};
        } catch (NumberFormatException e) {
            return null;
        }
    }

    // ---- files released together ----

    private static final Pattern WORD = Pattern.compile("[a-z0-9]+");
    private static final Pattern VERSION_WORD = Pattern.compile("v?[0-9]+");
    private static final Map<String, Integer> SIDE_WORDS = new HashMap<>();

    static {
        for (String w : new String[] {"b", "bp", "beh", "behavior", "behaviour", "behaviors", "behaviours"}) SIDE_WORDS.put(w, 1);
        for (String w : new String[] {"r", "rp", "res", "resource", "resources"}) SIDE_WORDS.put(w, 2);
    }

    /**
     * The name of a .mcpack file without its extension, version numbers, the word "pack" and the word that says which
     * half of an add-on it is, and that half (1 behavior, 2 resource); null when the file is no .mcpack or its name
     * names no half, or names both.
     */
    static Object[] releaseKey(String fileName) {
        String name = fileName.replace('\\', '/');
        name = name.substring(name.lastIndexOf('/') + 1).toLowerCase(Locale.ROOT);
        if (!name.endsWith(".mcpack")) return null;
        name = name.substring(0, name.length() - ".mcpack".length());
        List<String> words = new ArrayList<>();
        int side = 0;
        Matcher m = WORD.matcher(name);
        while (m.find()) {
            String w = m.group();
            Integer s = SIDE_WORDS.get(w);
            if (s != null) {
                if (side != 0 && side != s) return null;
                side = s;
                continue;
            }
            if (w.equals("pack") || VERSION_WORD.matcher(w).matches()) continue;
            words.add(w);
        }
        if (side == 0 || words.isEmpty()) return null;
        return new Object[] {String.join(" ", words), side};
    }

    /**
     * The files released together as the behavior pack and the resource pack of one add-on: two .mcpack files of the
     * same release type and game versions, uploaded at most 30 minutes apart, whose names are the same but for the word
     * that says which half each is and version numbers. It maps the id of each file of such a pair to the ids of both,
     * ascending; files of no pair are not in it. A name matching more than one file of each half makes no pair.
     */
    static Map<Long, List<Long>> fileGroups(List<FileInfo> files) {
        Map<String, List<Object[]>> byKey = new LinkedHashMap<>();
        for (FileInfo f : files) {
            Object[] key = releaseKey(f.fileName);
            if (key == null || f.date == null) continue;
            String full = key[0] + "\0" + String.join(",", new TreeSet<>(f.gameVersions)) + "\0" + f.releaseType;
            byKey.computeIfAbsent(full, k -> new ArrayList<>()).add(new Object[] {f, key[1]});
        }
        Map<Long, List<Long>> groups = new HashMap<>();
        for (List<Object[]> candidates : byKey.values()) {
            candidates.sort((x, y) -> Long.compare(((FileInfo) x[0]).date, ((FileInfo) y[0]).date));
            for (int i = 0; i + 1 < candidates.size(); i++) {
                FileInfo a = (FileInfo) candidates.get(i)[0], b = (FileInfo) candidates.get(i + 1)[0];
                if (candidates.get(i)[1].equals(candidates.get(i + 1)[1]) || b.date - a.date > RELEASE_WINDOW_SECONDS) continue;
                if (i > 0 && ((FileInfo) candidates.get(i - 1)[0]).date - a.date > -RELEASE_WINDOW_SECONDS) continue;
                if (i + 2 < candidates.size() && ((FileInfo) candidates.get(i + 2)[0]).date - b.date < RELEASE_WINDOW_SECONDS) continue;
                List<Long> pair = new ArrayList<>();
                pair.add(Math.min(a.id, b.id));
                pair.add(Math.max(a.id, b.id));
                groups.put(a.id, pair);
                groups.put(b.id, pair);
                i++;
            }
        }
        return groups;
    }

    private static long number(JsonElement e) {
        if (!(e instanceof JsonPrimitive) || !((JsonPrimitive) e).isNumber()) return 0;
        try {
            return new BigInteger(e.getAsString()).longValueExact();
        } catch (ArithmeticException | NumberFormatException ex) {
            return 0;
        }
    }

    private static String string(JsonElement e) {
        return e instanceof JsonPrimitive && ((JsonPrimitive) e).isString() ? e.getAsString() : null;
    }
}
