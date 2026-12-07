package org.levimc.launcher.core.mods.config;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * What the validation of a value against a schema gives at each location, a JSON Pointer ("" is the whole value):
 * the title and the description that the schema gives to the location, and the errors there.
 */
public final class ConfigReport {
    /** One error of the validation of a value. */
    public static final class Issue {
        /** The keyword and the place in the schema that gave the error. */
        public final String key;
        public final String message;

        public Issue(String key, String message) {
            this.key = key;
            this.message = message;
        }
    }

    public final Map<String, String> titles = new HashMap<>();
    public final Map<String, String> descriptions = new HashMap<>();
    public final Map<String, List<Issue>> errors = new LinkedHashMap<>();

    /** The report of a value that has no schema. */
    public static ConfigReport empty() {
        return new ConfigReport();
    }

    void add(String at, Issue issue) {
        errors.computeIfAbsent(at, k -> new ArrayList<>()).add(issue);
    }

    /** The errors at a location. */
    public List<Issue> at(String location) {
        List<Issue> list = errors.get(location);
        return list == null ? new ArrayList<>() : list;
    }

    private static boolean within(String at, String location) {
        return at.equals(location) || at.startsWith(location + "/");
    }

    /** The errors at a location and below it. */
    public List<Issue> below(String location) {
        List<Issue> out = new ArrayList<>();
        for (Map.Entry<String, List<Issue>> e : errors.entrySet()) {
            if (within(e.getKey(), location)) out.addAll(e.getValue());
        }
        return out;
    }

    /** Whether a location or one below it has an error. */
    public boolean hasErrorBelow(String location) {
        for (String at : errors.keySet()) {
            if (within(at, location)) return true;
        }
        return false;
    }

    /**
     * The message of an error that this report gives at a location or below it, and {@code before} did not: why a
     * change there is not taken. Errors are the same when they are at the same place and have the same key.
     * Null when there is none.
     */
    public String newErrorBelow(ConfigReport before, String location) {
        for (Map.Entry<String, List<Issue>> e : errors.entrySet()) {
            if (!within(e.getKey(), location)) continue;
            for (Issue issue : e.getValue()) {
                boolean found = false;
                for (Issue old : before.at(e.getKey())) {
                    if (old.key.equals(issue.key)) {
                        found = true;
                        break;
                    }
                }
                if (!found) return issue.message;
            }
        }
        return null;
    }
}
