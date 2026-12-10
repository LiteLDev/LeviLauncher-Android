package org.levimc.launcher.core.packages.engine;

/** Receives the log and the progress of an operation; called on the operation's thread. */
public interface Listener {
    enum Level { INFO, WARN, ERROR }

    enum Stage { RESOLVE, GIT_FETCH, DOWNLOAD, EXTRACT, PLACE, SCRIPTS, REMOVE }

    Listener NONE = new Listener() {
        @Override
        public void log(Level level, String message) {
        }

        @Override
        public void progress(String id, Stage stage, String pkg, long current, long total, boolean bytes) {
        }
    };

    void log(Level level, String message);

    /**
     * Progress of the bar {@code id}: {@code current} of {@code total} ({@code total < 0}: unknown;
     * {@code current == total}: done), in bytes when {@code bytes}. {@code pkg} names the package or source.
     */
    void progress(String id, Stage stage, String pkg, long current, long total, boolean bytes);

    /**
     * Asks the user, once for all of {@code packages}, whether to run their hook commands (lip-workspace(7),
     * "Confirming hook commands"); called before the operation changes anything. Without a user to ask, the answer
     * is yes, as lip's without a terminal.
     */
    default boolean confirmHooks(java.util.List<Hooks.Request> packages) {
        return true;
    }
}
