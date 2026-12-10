package org.levimc.launcher.util;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TimeZone;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The .levibackup format (schema 2), shared with the desktop LeviLauncher: a ZIP archive with {@code manifest.json}
 * and these sections, which any platform restores:
 * <pre>
 *   worlds/&lt;folder&gt;/...                      a world folder (the folder under minecraftWorlds)
 *   packs/{behavior,resource,skin}/&lt;uuid&gt;/...  a pack, by its header UUID in lowercase (its folder name without one)
 *   config/mcmod/&lt;mod&gt;/&lt;path&gt;               a configuration file of a mod a package owns, relative to the mod folder
 *   packages.json                            the explicit packages of .lip/state.json, reinstalled on restore
 *   platform/&lt;rid&gt;/...                      what only that platform can use, skipped on another one
 * </pre>
 * This launcher writes its platform data as {@code platform/<rid>/profile/<path>} (the instance folder),
 * {@code platform/<rid>/shared/<path>} (the shared data of an instance without version isolation),
 * {@code platform/<rid>/runtime_libs/<path>} and {@code platform/<rid>/package/<path>} (the installed game's APKs),
 * the layout of the earlier format ({@code levilauncher_instance_backup}, schema 1) under the platform. The files of
 * packages and {@code .lip/} are left out, as the packages are installed again. The manifest's
 * {@code platform.<rid>} records the instance and where each world and pack came from
 * ({@code "worlds/<f>": "profile/internal/games/com.mojang/minecraftWorlds/<f>"}).
 */
public final class LeviBackupFormat {
    public static final String FORMAT = "levimc_instance_backup";
    public static final int SCHEMA_VERSION = 2;
    public static final String LEGACY_FORMAT = "levilauncher_instance_backup";
    public static final String MANIFEST = "manifest.json";
    public static final String PACKAGES = "packages.json";
    public static final String APP = "LeviLauncher-Android";

    public static final String WORLDS = "worlds", PACKS = "packs", CONFIG = "config", SECTION_PACKAGES = "packages",
            PLATFORM = "platform";
    /** The scopes of the platform data: the instance folder, the shared data, the runtime libraries, the game's APKs. */
    public static final String PROFILE = "profile", SHARED = "shared", RUNTIME_LIBS = "runtime_libs", PACKAGE = "package";

    private static final String[] SECTION_ORDER = {WORLDS, PACKS, CONFIG, SECTION_PACKAGES, PLATFORM};
    private static final Pattern GAME_FOLDER = Pattern.compile(
            "((?:internal|external)/games/com\\.mojang)/(minecraftWorlds|behavior_packs|resource_packs|skin_packs)/([^/]+)/(.+)");
    private static final Map<String, String> PACK_KINDS = new LinkedHashMap<>();
    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().setPrettyPrinting().create();

    static {
        PACK_KINDS.put("behavior_packs", "behavior");
        PACK_KINDS.put("resource_packs", "resource");
        PACK_KINDS.put("skin_packs", "skin");
    }

    private LeviBackupFormat() {
    }

    /** The folder of a pack kind ({@code behavior} → {@code behavior_packs}), or null. */
    public static String packFolder(String kind) {
        for (Map.Entry<String, String> e : PACK_KINDS.entrySet()) if (e.getValue().equals(kind)) return e.getKey();
        return null;
    }

    /** Reads the header UUID of the pack at a path of a scope, or null. */
    public interface PackUuids {
        String uuidOf(String scope, String packPath);
    }

    /** One explicit package of packages.json. */
    public static final class Pkg {
        public final String id, variant, version;

        public Pkg(String id, String variant, String version) {
            this.id = id;
            this.variant = variant == null ? "" : variant;
            this.version = version;
        }

        /** The source that installs it: {@code id[#variant]@version}. */
        public String source() {
            return id + (variant.isEmpty() ? "" : "#" + variant) + "@" + version;
        }
    }

    /** Maps the files of an instance, by scope and path, to the entries of a .levibackup while it is written. */
    public static final class Writer {
        private final String rid;
        private final PackUuids uuids;
        /** The mod folders packages own (lowercase): their files are reinstalled, their configuration files kept. */
        private final Set<String> packageModFolders = new LinkedHashSet<>();
        private final Set<String> sections = new LinkedHashSet<>();
        private final Map<String, String> origins = new LinkedHashMap<>();
        private final Map<String, String> uuidCache = new HashMap<>();

        public Writer(String rid, PackUuids uuids) {
            this.rid = rid;
            this.uuids = uuids;
        }

        public void packageModFolder(String folder) {
            packageModFolders.add(folder.toLowerCase(Locale.ROOT));
        }

        /**
         * The entry of the file {@code path} of a scope, or null to leave it out. {@code configFile} says whether
         * the file is a configuration file of its mod folder ({@code mods/<folder>/<config path>}); {@code owned}
         * whether a package (other than content of the launcher) owns it.
         */
        public String entryOf(String scope, String path, boolean configFile, boolean owned) {
            if (scope.equals(PROFILE)) {
                if (path.equals(".lip") || path.startsWith(".lip/")) return null;
                String[] parts = path.split("/", 3);
                if (parts.length == 3 && parts[0].equals("mods") && packageModFolders.contains(parts[1].toLowerCase(Locale.ROOT))) {
                    if (configFile) {
                        sections.add(CONFIG);
                        return CONFIG + "/mcmod/" + parts[1] + "/" + parts[2];
                    }
                    return null;
                }
            }
            if (owned) return null;
            if (scope.equals(PROFILE) || scope.equals(SHARED)) {
                Matcher m = GAME_FOLDER.matcher(path);
                if (m.matches()) {
                    String origin = scope + "/" + m.group(1) + "/" + m.group(2) + "/" + m.group(3);
                    String key;
                    if (m.group(2).equals("minecraftWorlds")) {
                        key = WORLDS + "/" + m.group(3);
                    } else {
                        String uuid = uuidCache.get(origin);
                        if (uuid == null) {
                            uuid = uuids == null ? null : uuids.uuidOf(scope, m.group(1) + "/" + m.group(2) + "/" + m.group(3));
                            uuid = safeSegment(uuid == null ? null : uuid.toLowerCase(Locale.ROOT), m.group(3));
                            uuidCache.put(origin, uuid);
                        }
                        key = PACKS + "/" + PACK_KINDS.get(m.group(2)) + "/" + uuid;
                    }
                    String recorded = origins.get(key);
                    // The same world folder or pack in two places: the second stays with the platform data.
                    if (recorded == null || recorded.equals(origin)) {
                        origins.put(key, origin);
                        sections.add(key.substring(0, key.indexOf('/')));
                        return key + "/" + m.group(4);
                    }
                }
            }
            sections.add(PLATFORM);
            return PLATFORM + "/" + rid + "/" + scope + "/" + path;
        }

        /** The manifest, with the sections written and {@code instance} (the platform's own record of the instance). */
        public String manifest(long createdAt, String gameVersion, String instanceName, JsonObject instance,
                               boolean hasPackages) {
            if (hasPackages) sections.add(SECTION_PACKAGES);
            JsonObject o = new JsonObject();
            o.addProperty("format", FORMAT);
            o.addProperty("schemaVersion", SCHEMA_VERSION);
            o.addProperty("createdAt", rfc3339(createdAt));
            JsonObject source = new JsonObject();
            source.addProperty("app", APP);
            source.addProperty("rid", rid);
            source.addProperty("gameVersion", gameVersion == null ? "" : gameVersion);
            source.addProperty("instanceName", instanceName == null ? "" : instanceName);
            o.add("source", source);
            JsonArray s = new JsonArray();
            for (String name : SECTION_ORDER) if (sections.contains(name)) s.add(name);
            o.add("sections", s);
            JsonObject own = new JsonObject();
            if (instance != null) own.add("instance", instance);
            JsonObject originsJson = new JsonObject();
            for (Map.Entry<String, String> e : origins.entrySet()) originsJson.addProperty(e.getKey(), e.getValue());
            own.add("origins", originsJson);
            JsonObject platform = new JsonObject();
            platform.add(rid, own);
            o.add("platform", platform);
            return GSON.toJson(o);
        }
    }

    /** packages.json of the explicit packages. */
    public static String packagesJson(List<Pkg> pkgs) {
        JsonArray list = new JsonArray();
        for (Pkg p : pkgs) {
            JsonObject o = new JsonObject();
            o.addProperty("id", p.id);
            if (!p.variant.isEmpty()) o.addProperty("variant", p.variant);
            o.addProperty("version", p.version);
            list.add(o);
        }
        JsonObject root = new JsonObject();
        root.add("packages", list);
        return GSON.toJson(root);
    }

    /** The packages of packages.json; none when it is not of that form. */
    public static List<Pkg> parsePackages(String json) {
        List<Pkg> out = new ArrayList<>();
        try {
            JsonElement root = JsonParser.parseString(json);
            JsonElement list = root.isJsonObject() ? root.getAsJsonObject().get("packages") : null;
            if (list == null || !list.isJsonArray()) return out;
            for (JsonElement e : list.getAsJsonArray()) {
                if (!e.isJsonObject()) continue;
                String id = string(e.getAsJsonObject(), "id"), version = string(e.getAsJsonObject(), "version");
                if (id.isEmpty() || version.isEmpty()) continue;
                out.add(new Pkg(id, string(e.getAsJsonObject(), "variant"), version));
            }
        } catch (RuntimeException ignored) {
            // not JSON
        }
        return out;
    }

    /** A read manifest.json: of the shared format (schema 1..2), or of the earlier Android format. */
    public static final class Manifest {
        public final JsonObject json;

        private Manifest(JsonObject json) {
            this.json = json;
        }

        public static Manifest parse(String text) {
            JsonElement e = JsonParser.parseString(text);
            if (!e.isJsonObject()) throw new IllegalArgumentException("manifest.json is not an object");
            return new Manifest(e.getAsJsonObject());
        }

        public String format() {
            return string(json, "format");
        }

        public boolean isShared() {
            return FORMAT.equals(format());
        }

        public boolean isLegacy() {
            return LEGACY_FORMAT.equals(format());
        }

        public int schemaVersion() {
            try {
                return json.get("schemaVersion").getAsInt();
            } catch (RuntimeException e) {
                return 0;
            }
        }

        public JsonObject source() {
            return json.get("source") instanceof JsonObject ? json.getAsJsonObject("source") : new JsonObject();
        }

        public String sourceRid() {
            return string(source(), "rid");
        }

        /** The record of the platform {@code rid}, when the backup was made on it; else null. */
        public JsonObject ownPlatform(String rid) {
            if (!rid.equals(sourceRid()) || !(json.get("platform") instanceof JsonObject)) return null;
            JsonElement own = json.getAsJsonObject("platform").get(rid);
            return own instanceof JsonObject ? own.getAsJsonObject() : null;
        }

        /** Where a world or pack ({@code worlds/<f>}, {@code packs/<kind>/<uuid>}) came from on {@code rid}, or null. */
        public String origin(String rid, String key) {
            JsonObject own = ownPlatform(rid);
            JsonElement origins = own == null ? null : own.get("origins");
            if (!(origins instanceof JsonObject)) return null;
            String v = string(origins.getAsJsonObject(), key);
            return v.isEmpty() ? null : v;
        }
    }

    /** {scope, path} of an entry {@code platform/<rid>/<scope>/<path>} of the platform {@code rid}, else null. */
    public static String[] platformEntry(String entry, String rid) {
        String prefix = PLATFORM + "/" + rid + "/";
        if (!entry.startsWith(prefix)) return null;
        String rest = entry.substring(prefix.length());
        int slash = rest.indexOf('/');
        if (slash <= 0 || slash == rest.length() - 1) return null;
        return new String[] {rest.substring(0, slash), rest.substring(slash + 1)};
    }

    /** {key, path in the folder} of an entry of the worlds or packs section ({@code worlds/<f>/<path>}), else null. */
    public static String[] portableEntry(String entry) {
        String[] parts = entry.split("/", -1);
        if (parts.length >= 3 && parts[0].equals(WORLDS) && !parts[1].isEmpty()) {
            return new String[] {WORLDS + "/" + parts[1], join(parts, 2)};
        }
        if (parts.length >= 4 && parts[0].equals(PACKS) && packFolder(parts[1]) != null && !parts[2].isEmpty()) {
            return new String[] {PACKS + "/" + parts[1] + "/" + parts[2], join(parts, 3)};
        }
        return null;
    }

    /** {mod folder, path in it} of an entry {@code config/mcmod/<mod>/<path>}, else null. */
    public static String[] configEntry(String entry) {
        String[] parts = entry.split("/", 4);
        if (parts.length == 4 && parts[0].equals(CONFIG) && parts[1].equals("mcmod") && !parts[2].isEmpty() && !parts[3].isEmpty()) {
            return new String[] {parts[2], parts[3]};
        }
        return null;
    }

    private static String join(String[] parts, int from) {
        StringBuilder b = new StringBuilder();
        for (int i = from; i < parts.length; i++) b.append(i > from ? "/" : "").append(parts[i]);
        return b.toString();
    }

    static String rfc3339(long millis) {
        SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US);
        f.setTimeZone(TimeZone.getTimeZone("UTC"));
        return f.format(new Date(millis));
    }

    /** A path segment from a UUID: the value when it is one safe segment, else the fallback. */
    private static String safeSegment(String value, String fallback) {
        if (value == null || value.isEmpty() || value.equals(".") || value.equals("..") || value.contains("/")
                || value.contains("\\") || value.indexOf('\0') >= 0) {
            return fallback;
        }
        return value;
    }

    private static String string(JsonObject o, String key) {
        JsonElement e = o.get(key);
        return e != null && e.isJsonPrimitive() ? e.getAsString().trim() : "";
    }
}
