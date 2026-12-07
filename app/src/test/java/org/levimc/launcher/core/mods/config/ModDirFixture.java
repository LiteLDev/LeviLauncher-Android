package org.levimc.launcher.core.mods.config;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/** A temporary mod directory for the tests. */
final class ModDirFixture {
    final File root;
    final File mod;

    ModDirFixture(File root) {
        this.root = root;
        this.mod = new File(root, "mod");
        mod.mkdirs();
    }

    File write(String rel, String text) throws IOException {
        return write(mod, rel, text);
    }

    static File write(File dir, String rel, String text) throws IOException {
        File f = new File(dir, rel);
        f.getParentFile().mkdirs();
        Files.write(f.toPath(), text.getBytes(StandardCharsets.UTF_8));
        return f;
    }

    String read(String rel) throws IOException {
        return new String(Files.readAllBytes(new File(mod, rel).toPath()), StandardCharsets.UTF_8);
    }

    ModConfigService service() {
        return new ModConfigService(new SchemaSource(mod, null, null));
    }

    static final String SAMPLE_SCHEMA = "{\n"
            + "  \"$schema\": \"https://json-schema.org/draft/2020-12/schema\",\n"
            + "  \"title\": \"Demo\",\n"
            + "  \"type\": \"object\",\n"
            + "  \"required\": [\"port\"],\n"
            + "  \"properties\": {\n"
            + "    \"port\": {\"type\": \"integer\", \"minimum\": 1, \"maximum\": 65535, \"title\": \"Port\", \"description\": \"The port.\"},\n"
            + "    \"name\": {\"$ref\": \"#/$defs/name\"},\n"
            + "    \"tags\": {\"type\": \"array\", \"items\": {\"type\": \"string\", \"title\": \"Tag\"}}\n"
            + "  },\n"
            + "  \"$defs\": {\"name\": {\"type\": \"string\", \"minLength\": 2, \"title\": \"Name\"}}\n"
            + "}";
}
