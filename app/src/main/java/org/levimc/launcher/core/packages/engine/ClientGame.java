package org.levimc.launcher.core.packages.engine;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * The client game (lip-package(7), "The client game"): the source {@code github.com/LiteLDev/minecraft}, compared
 * ASCII case-insensitively, names the game a launcher sets up and runs in an instance. It is a virtual package: no
 * archive is read for it and nothing is installed; the launcher satisfies a dependency on it with the game of the
 * instance, whose version must satisfy the range. The versions of the game are written as the versions of the
 * server are: a build a.b.c.d is the versions a.b.c and a.b.c-patch.d.
 */
public final class ClientGame {
    /** The location of the client game. */
    public static final String ID = "github.com/LiteLDev/minecraft";

    private ClientGame() {
    }

    /** Whether {@code location} (a module path) names the client game. */
    public static boolean is(String location) {
        return location != null && location.trim().toLowerCase(Locale.ROOT).equals(ID.toLowerCase(Locale.ROOT));
    }

    /**
     * Whether the key of "deps" ({@code id} or {@code id#variant}) names the client game, whatever its variant (the
     * client game has the default variant only, so a key with another one is a dependency nothing satisfies).
     */
    public static boolean isDependency(String key) {
        if (key == null) return false;
        int hash = key.indexOf('#');
        return is(hash < 0 ? key : key.substring(0, hash));
    }

    /** Whether the key of "deps" is the game dependency: the client game without a variant. */
    public static boolean isGameDependency(String key) {
        return key != null && key.indexOf('#') < 0 && is(key);
    }

    /**
     * The versions of the client game that the game version {@code game} is ("1.21.132.1": 1.21.132 and
     * 1.21.132-patch.1; "1.21.132": 1.21.132), leading zeros dropped; none when it is not three or four numbers.
     */
    public static List<String> versions(String game) {
        String g = game == null ? "" : game.trim();
        if (!g.isEmpty() && (g.charAt(0) == 'v' || g.charAt(0) == 'V')) g = g.substring(1);
        String[] parts = g.split("\\.", -1);
        if (parts.length != 3 && parts.length != 4) return Collections.emptyList();
        String[] n = new String[parts.length];
        for (int i = 0; i < parts.length; i++) {
            if (!digits(parts[i])) return Collections.emptyList();
            n[i] = new BigInteger(parts[i]).toString();
        }
        List<String> out = new ArrayList<>();
        String core = n[0] + "." + n[1] + "." + n[2];
        out.add(core);
        if (n.length == 4) out.add(core + "-patch." + n[3]);
        return out;
    }

    private static boolean digits(String s) {
        if (s.isEmpty()) return false;
        for (int i = 0; i < s.length(); i++) {
            if (s.charAt(i) < '0' || s.charAt(i) > '9') return false;
        }
        return true;
    }

    /**
     * Whether the game version {@code game} satisfies {@code range} (a lip version range): one of its
     * {@link #versions} matches it. False for a range lip rejects or a game that is no version.
     */
    public static boolean satisfies(String game, String range) {
        SemVer.Range r = range == null ? null : SemVer.Range.parse(range.trim());
        if (r == null) return false;
        for (String v : versions(game)) {
            if (r.matches(v)) return true;
        }
        return false;
    }
}
