package org.levimc.launcher.core.packages.engine;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

import okio.ByteString;

/**
 * Confirming hook commands (lip-workspace(7), "Confirming hook commands"): the hooks hash of a package entry, and
 * what the user is asked to let run. The state file records the confirmed hash of a package as
 * {@code hooks_confirmed} (state.json(5)).
 */
public final class Hooks {
    private Hooks() {
    }

    /** A package whose hook commands need a confirmation, with the commands it would run. */
    public static final class Request {
        /** The package identity (id, then '#' and the variant when not ""). */
        public final String identity;
        /** Whether the operation uninstalls the package (only its uninstall hooks run), else installs it. */
        public final boolean uninstall;
        public final List<String> preInstall, postInstall, preUninstall, postUninstall;

        Request(String identity, boolean uninstall, Manifest.Entry e) {
            this.identity = identity;
            this.uninstall = uninstall;
            this.preInstall = uninstall ? Collections.<String>emptyList() : copy(e.preInstall);
            this.postInstall = uninstall ? Collections.<String>emptyList() : copy(e.postInstall);
            this.preUninstall = copy(e.preUninstall);
            this.postUninstall = copy(e.postUninstall);
        }

        public Request(String identity, boolean uninstall, List<String> preInstall, List<String> postInstall,
                       List<String> preUninstall, List<String> postUninstall) {
            this.identity = identity;
            this.uninstall = uninstall;
            this.preInstall = copy(preInstall);
            this.postInstall = copy(postInstall);
            this.preUninstall = copy(preUninstall);
            this.postUninstall = copy(postUninstall);
        }

        /** The commands that the operation would run for this package, each prefixed with its hook name. */
        public List<String> commands() {
            List<String> out = new ArrayList<>();
            if (!uninstall) {
                for (String c : preInstall) out.add("pre_install: " + c);
                for (String c : postInstall) out.add("post_install: " + c);
            } else {
                for (String c : preUninstall) out.add("pre_uninstall: " + c);
                for (String c : postUninstall) out.add("post_uninstall: " + c);
            }
            return out;
        }

        private static List<String> copy(List<String> l) {
            return l == null ? Collections.<String>emptyList() : Collections.unmodifiableList(new ArrayList<>(l));
        }

        @Override
        public String toString() {
            return identity + (uninstall ? " (uninstall)" : "") + " " + commands();
        }
    }

    /** Whether the entry's {@code hooks} have a hook command. */
    static boolean hasCommands(Manifest.Entry e) {
        return !e.preInstall.isEmpty() || !e.postInstall.isEmpty() || !e.preUninstall.isEmpty() || !e.postUninstall.isEmpty();
    }

    /** Whether uninstalling a package of the entry would run a hook command. */
    static boolean hasUninstallCommands(Manifest.Entry e) {
        return !e.preUninstall.isEmpty() || !e.postUninstall.isEmpty();
    }

    /** The hooks hash of an entry. */
    static String hash(Manifest.Entry e) {
        return hash(e.preInstall, e.postInstall, e.preUninstall, e.postUninstall);
    }

    /**
     * The hooks hash: the lowercase hexadecimal SHA-256 of the UTF-8 octets of the RFC 8785 (JCS) text of the object
     * with the members pre_install, post_install, pre_uninstall and post_uninstall, each an array of strings.
     */
    public static String hash(List<String> preInstall, List<String> postInstall, List<String> preUninstall, List<String> postUninstall) {
        // JCS sorts the members by their names' UTF-16 code units: post_install, post_uninstall, pre_install, pre_uninstall.
        String json = "{\"post_install\":" + array(postInstall) + ",\"post_uninstall\":" + array(postUninstall)
                + ",\"pre_install\":" + array(preInstall) + ",\"pre_uninstall\":" + array(preUninstall) + "}";
        return ByteString.of(json.getBytes(StandardCharsets.UTF_8)).sha256().hex();
    }

    /** Whether {@code s} is a hooks hash as state.json(5) writes it: 64 lowercase hexadecimal digits. */
    static boolean isHash(String s) {
        return s != null && s.matches("[0-9a-f]{64}");
    }

    private static String array(List<String> values) {
        StringBuilder b = new StringBuilder("[");
        if (values != null) {
            for (int i = 0; i < values.size(); i++) {
                if (i > 0) b.append(',');
                string(b, values.get(i));
            }
        }
        return b.append(']').toString();
    }

    /** A JSON string as JCS (ECMAScript JSON.stringify) writes it. */
    static void string(StringBuilder b, String s) {
        b.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"': b.append("\\\""); break;
                case '\\': b.append("\\\\"); break;
                case '\b': b.append("\\b"); break;
                case '\f': b.append("\\f"); break;
                case '\n': b.append("\\n"); break;
                case '\r': b.append("\\r"); break;
                case '\t': b.append("\\t"); break;
                default:
                    if (c < 0x20) b.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
                    else b.append(c);
            }
        }
        b.append('"');
    }
}
