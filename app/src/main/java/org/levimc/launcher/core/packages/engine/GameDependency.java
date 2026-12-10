package org.levimc.launcher.core.packages.engine;

import java.util.Locale;

/**
 * The game dependencies of lip: {@code github.com/LiteLDev/minecraft} in a client entry, the client game
 * ({@link ClientGame}), and {@code github.com/LiteLDev/bds} in a server entry, the dedicated server. Both are virtual:
 * they name no repository and nothing is downloaded; an instance satisfies the client one when its game version
 * satisfies the range, and the launcher runs no server, so the server one is never satisfied here.
 */
public final class GameDependency {
    /** The source that names the dedicated server, the game dependency of a server entry. */
    public static final String BDS = "github.com/LiteLDev/bds";

    private GameDependency() {
    }

    /**
     * Whether a dependency key ("id" or "id#variant") names the dedicated server, with or without a variant. It is
     * virtual too: its versions are the server's releases, never a repository, so it is never fetched.
     */
    public static boolean isBds(String key) {
        if (key == null) return false;
        String k = key.trim();
        int hash = k.indexOf('#');
        return (hash < 0 ? k : k.substring(0, hash)).toLowerCase(Locale.ROOT).equals(BDS.toLowerCase(Locale.ROOT));
    }

    /** Whether a dependency key names a game: the client ({@link ClientGame#isDependency}) or the server, both virtual. */
    public static boolean isGame(String key) {
        return ClientGame.isDependency(key == null ? null : key.trim()) || isBds(key);
    }
}
