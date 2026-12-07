package org.levimc.launcher.core.mods.config;

import java.io.File;
import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Finds the configuration files of a mod directory, as lip does (lip-tui(1), "Configuration"): the .json and
 * .toml files below {@code config/} at any depth, and {@code config.json} and {@code config.toml} directly in
 * the mod directory. Paths are relative to the mod directory and separated by '/'. Links are never followed.
 */
public final class ConfigFiles {
    public static final String FORMAT_JSON = "json";
    public static final String FORMAT_TOML = "toml";
    public static final String CONFIG_DIR_NAME = "config";

    private ConfigFiles() {
    }

    /** The format by the name of the file, or null for a file that is neither JSON nor TOML. */
    public static String formatOf(String name) {
        if (name.endsWith(".json")) return FORMAT_JSON;
        if (name.endsWith(".toml")) return FORMAT_TOML;
        return null;
    }

    /** Lists the configuration files of a mod directory, sorted. Entries that are links are left out. */
    public static List<String> list(File modDir) {
        List<String> files = new ArrayList<>();
        if (modDir == null) return files;
        Path base = modDir.toPath();
        Path root = base.resolve(CONFIG_DIR_NAME);
        try {
            Files.walkFileTree(root, new SimpleFileVisitor<Path>() {
                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                    if (attrs.isRegularFile() && !attrs.isSymbolicLink() && formatOf(file.getFileName().toString()) != null) {
                        files.add(relative(base, file));
                    }
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFileFailed(Path file, IOException e) {
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException | RuntimeException ignored) {
            // No config directory, or one that cannot be read.
        }
        for (String name : new String[]{"config.json", "config.toml"}) {
            Path p = base.resolve(name);
            if (Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS)) files.add(name);
        }
        Collections.sort(files);
        return files;
    }

    private static String relative(Path base, Path file) {
        StringBuilder b = new StringBuilder();
        for (Path part : base.relativize(file)) {
            if (b.length() > 0) b.append('/');
            b.append(part.toString());
        }
        return b.toString();
    }

    /** Whether a relative path is one of the paths {@link #list} can list. */
    public static boolean isConfigFile(String rel) {
        if (rel.equals("config.json") || rel.equals("config.toml")) return true;
        return rel.startsWith("config/") && formatOf(rel) != null;
    }

    /**
     * The real path of a configuration file of the mod directory. It fails for anything else: a path that is not a
     * configuration file by name, leaves the directory, goes through a link, or is not a regular file.
     */
    public static File resolve(File modDir, String rel) throws ConfigException {
        if (rel == null || !isConfigFile(rel) || rel.indexOf('\\') >= 0 || rel.indexOf(':') >= 0) {
            throw new ConfigException(ConfigException.PATH, "not a configuration file of the mod");
        }
        for (String part : rel.split("/", -1)) {
            if (part.isEmpty() || part.equals(".") || part.equals("..")) {
                throw new ConfigException(ConfigException.PATH, "not a configuration file of the mod");
            }
        }
        try {
            Path base = modDir.toPath().toRealPath();
            Path real = base.resolve(rel).toRealPath();
            // Every level from the mod directory to the file must be a plain entry.
            if (!real.equals(base.resolve(rel).normalize()) || !real.startsWith(base)) {
                throw new ConfigException(ConfigException.PATH, "not a configuration file of the mod");
            }
            if (!Files.isRegularFile(real, LinkOption.NOFOLLOW_LINKS)) {
                throw new ConfigException(ConfigException.PATH, "not a configuration file of the mod");
            }
            return real.toFile();
        } catch (IOException e) {
            throw new ConfigException(ConfigException.PATH, e.getMessage(), e);
        }
    }

    /** Whether {@code path} is inside {@code dir} (both real paths). */
    static boolean within(Path dir, Path path) {
        return !path.equals(dir) && path.startsWith(dir);
    }
}
