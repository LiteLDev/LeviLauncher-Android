package org.levimc.launcher.core.packages;

import org.levimc.lip.Cancel;
import org.levimc.lip.CommandRunner;
import org.levimc.lip.Config;
import org.levimc.lip.Confirmer;
import org.levimc.lip.Environment;
import org.levimc.lip.ErrorCodes;
import org.levimc.lip.GameProvider;
import org.levimc.lip.GameVersion;
import org.levimc.lip.Host;
import org.levimc.lip.Lip;
import org.levimc.lip.LipException;
import org.levimc.lip.Profile;
import org.levimc.lip.Progress;
import org.levimc.lip.ProgressStage;
import org.levimc.lip.ProgressUnit;
import org.levimc.lip.Reporter;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import okhttp3.OkHttpClient;

/**
 * Android host implementations of {@link Host} for {@code lip-sdk}.
 */
public final class AndroidLipHost {
    public static final String APP_NAME = "LeviLauncher";
    public static final String USER_AGENT = "LeviLauncher-Android";
    private static final List<String> PROTECTED_DIRS = Collections.singletonList("mods");

    private AndroidLipHost() {
    }

    public static GameProvider gameProvider(String gameVersion) {
        GameVersion parsed = parseGameVersion(gameVersion);
        return new GameProvider() {
            @Override
            public GameVersion installed(File workspace, Cancel cancel) throws LipException {
                if (cancel != null) cancel.check();
                return parsed;
            }

            @Override
            public void install(File workspace, GameVersion version, String build, Reporter progress, Cancel cancel)
                    throws LipException {
                if (cancel != null) cancel.check();
                throw new LipException(ErrorCodes.ERR_PKG_GAME_VERSION_UNSUPPORTED,
                        "Installing Minecraft " + (version == null ? "" : version.build())
                                + " must be done through LeviLauncher's game installer");
            }
        };
    }

    public static GameVersion parseGameVersion(String raw) {
        if (raw == null) return null;
        String s = raw.trim();
        if (s.isEmpty()) return null;
        return Lip.parseGameVersion(s);
    }

    public static CommandRunner commandRunner() {
        return (directory, command, env, output, cancel) -> {
            if (cancel != null) cancel.check();
            ProcessBuilder pb = new ProcessBuilder(
                    "sh", "-c",
                    "echo $$; command -v setsid >/dev/null 2>&1 && exec setsid sh -c \"$0\"; exec sh -c \"$0\"",
                    command);
            pb.directory(directory);
            pb.redirectErrorStream(true);
            if (env != null && !env.isEmpty()) {
                Map<String, String> procEnv = pb.environment();
                for (Map.Entry<String, String> e : env.entrySet()) {
                    if (e.getKey() != null && e.getValue() != null) {
                        procEnv.put(e.getKey(), e.getValue());
                    }
                }
            }
            Process p;
            try {
                p = pb.start();
            } catch (IOException e) {
                throw new LipException(ErrorCodes.ERR_PKG_HOOK_FAILED, "Cannot run hook command: " + e.getMessage(), e);
            }
            String[] pid = new String[1];
            int exit;
            Cancel.Handle handle = cancel == null ? null : cancel.onCancel(() -> killProcessGroup(p, pid[0]));
            try (BufferedReader out = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
                p.getOutputStream().close();
                pid[0] = out.readLine();
                if (cancel != null && cancel.isCancelled()) killProcessGroup(p, pid[0]);
                for (String line; (line = out.readLine()) != null; ) {
                    if (output != null) output.info(line);
                }
                exit = p.waitFor();
            } catch (IOException | InterruptedException e) {
                killProcessGroup(p, pid[0]);
                if (e instanceof InterruptedException) Thread.currentThread().interrupt();
                if (cancel != null) cancel.check();
                throw new LipException(ErrorCodes.ERR_PKG_HOOK_FAILED, "Hook command failed: " + e.getMessage(), e);
            } finally {
                if (handle != null) handle.close();
            }
            if (cancel != null) cancel.check();
            return exit;
        };
    }

    private static void killProcessGroup(Process p, String pid) {
        if (pid != null && pid.matches("[0-9]+")) {
            try {
                new ProcessBuilder("sh", "-c", "kill -9 -" + pid + " 2>/dev/null || kill -9 " + pid + " 2>/dev/null")
                        .start().waitFor();
            } catch (IOException | InterruptedException ignored) {
                if (ignored instanceof InterruptedException) Thread.currentThread().interrupt();
            }
        }
        p.destroy();
    }

    public static Reporter reporter(Listener listener) {
        Listener target = listener == null ? Listener.NONE : listener;
        return new Reporter() {
            @Override
            public void info(String message) {
                target.log(Listener.Level.INFO, message);
            }

            @Override
            public void success(String message) {
                target.log(Listener.Level.INFO, message);
            }

            @Override
            public void warning(String message) {
                target.log(Listener.Level.WARN, message);
            }

            @Override
            public void error(String message) {
                target.log(Listener.Level.ERROR, message);
            }

            @Override
            public void progress(Progress record) {
                if (record == null) return;
                Listener.Stage stage = mapStage(record.stage());
                if (stage == null) return;
                long total = record.total() <= 0 ? -1L : record.total();
                long current = record.done() && total > 0 ? total : record.current();
                boolean bytes = record.unit() == ProgressUnit.BYTES;
                target.progress(record.id(), stage, record.pkg(), current, total, bytes);
            }
        };
    }

    private static Listener.Stage mapStage(ProgressStage stage) {
        if (stage == null) return Listener.Stage.RESOLVE;
        switch (stage) {
            case RESOLVE:
            case TASK:
                return Listener.Stage.RESOLVE;
            case GIT_FETCH:
                return Listener.Stage.GIT_FETCH;
            case DOWNLOAD:
                return Listener.Stage.DOWNLOAD;
            case EXTRACT:
                return Listener.Stage.EXTRACT;
            case PLACE:
                return Listener.Stage.PLACE;
            case SCRIPTS:
                return Listener.Stage.SCRIPTS;
            case REMOVE:
            case CACHE_CLEAN:
                return Listener.Stage.REMOVE;
            default:
                return Listener.Stage.RESOLVE;
        }
    }

    public static Host create(String platform, Config config, File cacheDir, OkHttpClient transport,
                              BedrockLayout layout, String gameVersion, Listener listener, Confirmer confirmer) {
        return new Host(
                new Environment(APP_NAME, USER_AGENT, cacheDir, transport),
                new Profile(PackageService.SIDE, platform, true, PROTECTED_DIRS, false),
                config,
                gameProvider(gameVersion),
                commandRunner(),
                reporter(listener),
                confirmer == null ? Confirmer.UNATTENDED : confirmer,
                new AndroidAssetHandler(layout),
                null);
    }
}
