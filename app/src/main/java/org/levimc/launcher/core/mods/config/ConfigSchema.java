package org.levimc.launcher.core.mods.config;

import com.google.gson.JsonElement;

import org.levimc.launcher.core.mods.config.SchemaResources.Target;

import java.io.File;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.LinkOption;

/** A schema of a configuration file, loaded with the schemas it refers to. */
public final class ConfigSchema {
    /** The schema reference, as the file writes it or as it is found next to it. */
    public final String reference;
    private final SchemaEvaluator evaluator;
    private final Target root;

    private ConfigSchema(String reference, SchemaEvaluator evaluator, Target root) {
        this.reference = reference;
        this.evaluator = evaluator;
        this.root = root;
    }

    /**
     * Loads the schema of a file: the one it refers to, or {@code <stem>.schema.json} next to it. {@code file} is
     * the real path of the file. Null when the file has none; a {@link SchemaException} when the schema cannot be
     * used.
     */
    public static ConfigSchema load(SchemaSource src, File file, String format, String text, JsonElement value) throws SchemaException {
        SchemaSource.Reference written = SchemaSource.writtenReference(format, text, value);
        String ref;
        if (written != null) {
            ref = written.value;
        } else {
            String name = SchemaSource.defaultReference(file.getName());
            File next = new File(file.getParentFile(), name);
            if (!Files.isRegularFile(next.toPath(), LinkOption.NOFOLLOW_LINKS)) return null;
            ref = name;
        }
        URI location = src.resolve(file, ref);
        SchemaResources resources = new SchemaResources(src);
        Target root;
        try {
            root = resources.loadRoot(location);
        } catch (SchemaException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new SchemaException(ref + " is not a JSON Schema: " + e.getMessage());
        }
        if (!root.schema.isJsonObject() && !(root.schema.isJsonPrimitive() && root.schema.getAsJsonPrimitive().isBoolean())) {
            throw new SchemaException(ref + " is not a JSON Schema.");
        }
        return new ConfigSchema(ref, new SchemaEvaluator(resources), root);
    }

    /** Validates a value: the titles, the descriptions and the errors at each location. */
    public ConfigReport evaluate(JsonElement value) {
        return evaluator.evaluate(root, value);
    }
}
