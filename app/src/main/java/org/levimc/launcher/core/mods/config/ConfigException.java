package org.levimc.launcher.core.mods.config;

/** A failure of reading, checking or writing a configuration file, with a code the screen maps to a text. */
public final class ConfigException extends Exception {
    public static final String PATH = "path";
    public static final String READ = "read";
    public static final String PARSE = "parse";
    public static final String VALUE = "value";
    public static final String WRITE = "write";

    private final String code;

    public ConfigException(String code, String message, Throwable cause) {
        super(message, cause);
        this.code = code;
    }

    public ConfigException(String code, String message) {
        this(code, message, null);
    }

    public String getCode() {
        return code;
    }
}
