package org.levimc.launcher.core.mods.config;

import com.google.gson.JsonElement;

import org.levimc.launcher.core.packages.engine.TextFormats;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.HashMap;
import java.util.Map;

/**
 * Reads, checks and writes the configuration files of one installed mod, as lip does (lip-tui(1),
 * "Configuration"), with an optional JSON Schema that describes and checks them.
 */
public final class ModConfigService {
    /** Bounds the files that are read. */
    public static final int MAX_FILE_SIZE = 8 << 20;

    /** A configuration file as the editor shows it. */
    public static final class ReadResult {
        public String format;
        /** The value; null when the file cannot be parsed, which is then only shown (see {@link #text}). */
        public JsonElement value;
        /** Why the file cannot be parsed. */
        public String parseError;
        /** The text of a file that cannot be parsed. */
        public String text;
        /** The schema reference of the file, null without a schema. */
        public String schemaRef;
        /** Whether {@link #schemaRef} is the member or the key {@code $schema}, which is not to be edited. */
        public boolean schemaMember;
        /** Why the schema is not used. */
        public String schemaError;
        public ConfigReport report = ConfigReport.empty();
    }

    /** The result of a change. */
    public static final class CheckResult {
        /** Why the change is not taken, in English; null when it is. */
        public String reason;
        /** Whether it is not taken because TOML holds no null. */
        public boolean nullRejected;
        public ConfigReport report = ConfigReport.empty();
    }

    private final SchemaSource source;
    private final Map<String, ConfigSchema> loaded = new HashMap<>();

    public ModConfigService(SchemaSource source) {
        this.source = source;
    }

    private static String readText(File file) throws ConfigException {
        try {
            if (Files.size(file.toPath()) > MAX_FILE_SIZE) throw new ConfigException(ConfigException.READ, "the file is too large");
            byte[] data = Files.readAllBytes(file.toPath());
            try {
                return TextFormats.utf8(data);
            } catch (IllegalArgumentException e) {
                throw new ConfigException(ConfigException.PARSE, "the file is not UTF-8 text");
            }
        } catch (IOException e) {
            throw new ConfigException(ConfigException.READ, e.getMessage(), e);
        }
    }

    /**
     * Reads a configuration file of the mod and loads its schema. A file that cannot be parsed is returned with
     * its text and the reason, to be shown and not written. A schema that cannot be used does not fail the read:
     * the file is edited as without one, and {@code schemaError} says why.
     */
    public synchronized ReadResult read(String rel) throws ConfigException {
        File file = ConfigFiles.resolve(source.modDir(), rel);
        String text = readText(file);
        ReadResult res = new ReadResult();
        res.format = ConfigFiles.formatOf(rel);
        loaded.remove(rel);
        try {
            res.value = ConfigParser.parse(res.format, text);
        } catch (ConfigException e) {
            res.parseError = e.getMessage();
            res.text = text;
            return res;
        }
        SchemaSource.Reference written = SchemaSource.writtenReference(res.format, text, res.value);
        if (written != null) {
            res.schemaRef = written.value;
            res.schemaMember = written.member;
        }
        try {
            ConfigSchema schema = ConfigSchema.load(source, file, res.format, text, res.value);
            if (schema != null) {
                loaded.put(rel, schema);
                res.schemaRef = schema.reference;
                res.report = schema.evaluate(res.value);
            }
        } catch (SchemaException e) {
            res.schemaError = e.getMessage();
        }
        return res;
    }

    /**
     * Checks a change of the value of a file, from {@code before} to {@code after}, whose location is the JSON
     * Pointer of the value that changed (of the array or the object, for a value added to it or removed from it).
     * The change is not taken when, with it, the validation gives an error at the location or below it that it
     * does not give without it.
     */
    public synchronized CheckResult check(String rel, JsonElement before, JsonElement after, String location) throws ConfigException {
        ConfigFiles.resolve(source.modDir(), rel);
        CheckResult res = new CheckResult();
        if (ConfigFiles.FORMAT_TOML.equals(ConfigFiles.formatOf(rel)) && JsonValues.hasNull(after)) {
            res.nullRejected = true;
            res.reason = "TOML holds no null.";
            return res;
        }
        ConfigSchema schema = loaded.get(rel);
        if (schema == null) return res;
        res.report = schema.evaluate(after);
        res.reason = res.report.newErrorBelow(schema.evaluate(before), location);
        return res;
    }

    /**
     * Writes the value of a configuration file, atomically, after keeping the file as {@code <name>.backup}. A JSON
     * file is written as a JSON file, which holds no comments. A TOML file keeps its comments, and changes only
     * where the value differs ({@link TomlEditor}).
     */
    public synchronized void save(String rel, JsonElement value) throws ConfigException {
        File file = ConfigFiles.resolve(source.modDir(), rel);
        String text = readText(file);
        String format = ConfigFiles.formatOf(rel);
        JsonElement old = ConfigParser.parse(format, text);
        String out;
        if (ConfigFiles.FORMAT_TOML.equals(format)) {
            if (JsonValues.hasNull(value)) throw new ConfigException(ConfigException.VALUE, "TOML holds no null");
            if (!value.isJsonObject() || !old.isJsonObject()) throw new ConfigException(ConfigException.VALUE, "A TOML document is a table.");
            out = TomlEditor.render(text, old.getAsJsonObject(), value.getAsJsonObject());
        } else {
            out = ConfigParser.marshal(format, value);
        }
        try {
            Files.copy(file.toPath(), new File(file.getPath() + ".backup").toPath(), StandardCopyOption.REPLACE_EXISTING);
            TextFormats.writeAtomically(file, out.getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new ConfigException(ConfigException.WRITE, e.getMessage(), e);
        }
    }
}
