package org.levimc.launcher.core.packages;

import android.content.Context;
import android.os.Build;
import android.os.PowerManager;
import android.util.Log;

import org.levimc.launcher.core.versions.GameVersion;
import org.levimc.launcher.core.versions.VersionManager;
import org.levimc.launcher.settings.FeatureSettings;
import org.levimc.launcher.util.LauncherStorage;
import org.levimc.lip.Cancel;
import org.levimc.lip.ErrorCodes;
import org.levimc.lip.LipException;
import org.levimc.lip.config.Config;
import org.levimc.lip.config.ConfigStore;
import org.levimc.lip.config.Scope;
import org.levimc.lip.engine.Engine;
import org.levimc.lip.engine.EngineFactory;
import org.levimc.lip.engine.EngineOptions;
import org.levimc.lip.engine.InstalledPackage;
import org.levimc.lip.engine.OperationOptions;
import org.levimc.lip.host.Confirmer;
import org.levimc.lip.host.Host;
import org.levimc.lip.ids.Ids;
import org.levimc.lip.ids.PackageSpec;
import org.levimc.lip.packagefile.Dependency;
import org.levimc.lip.packagefile.Entry;
import org.levimc.lip.packagefile.Info;
import org.levimc.lip.packagefile.PackageFile;
import org.levimc.lip.packagefile.PackageFileDocument;
import org.levimc.lip.packagefile.StateFile;
import org.levimc.lip.sources.ArchiveSource;
import org.levimc.lip.sources.Sources;

import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.regex.Pattern;

import okhttp3.Cache;
import okhttp3.OkHttpClient;

/**
 * The launcher side of the package manager: runs {@link Engine} operations from {@code lip-sdk}
 * on game instances (one writer per instance, the download cache shared with cache clean), adds the
 * launcher policy (catalogue identifiers, the client variant with its fallback, explicit/dependency
 * rules) and turns failures into result codes the UI shows. Every operation blocks; run it on
 * {@link #EXECUTOR}.
 */
public final class PackageService {
    public static final String SIDE = "client";

    // Result codes ("" = success).
    public static final String ERR_TARGET_NOT_FOUND = "ERR_TARGET_NOT_FOUND";
    public static final String ERR_ACCESS_VERSIONS_DIR = "ERR_ACCESS_VERSIONS_DIR";
    public static final String ERR_PKG_WORKSPACE_ENV_MISMATCH = "ERR_PKG_WORKSPACE_ENV_MISMATCH";
    public static final String ERR_PKG_WORKSPACE_INVALID = "ERR_PKG_WORKSPACE_INVALID";
    public static final String ERR_PKG_WORKSPACE_BUSY = "ERR_PKG_WORKSPACE_BUSY";
    public static final String ERR_PACKAGE_INVALID_IDENTIFIER = "ERR_PACKAGE_INVALID_IDENTIFIER";
    public static final String ERR_PACKAGE_VERSION_REQUIRED = "ERR_PACKAGE_VERSION_REQUIRED";
    public static final String ERR_PACKAGE_INSTALL_FAILED = "ERR_PACKAGE_INSTALL_FAILED";
    public static final String ERR_PACKAGE_UNINSTALL_FAILED = "ERR_PACKAGE_UNINSTALL_FAILED";
    public static final String ERR_PACKAGE_REQUIRED_BY_DEPENDENTS = "ERR_PACKAGE_REQUIRED_BY_DEPENDENTS";
    public static final String ERR_PACKAGE_DEMOTED_TO_DEPENDENCY = "ERR_PACKAGE_DEMOTED_TO_DEPENDENCY";
    public static final String ERR_PACKAGE_QUERY_FAILED = "ERR_PACKAGE_QUERY_FAILED";
    public static final String ERR_PACKAGE_NOT_FOUND = "ERR_PACKAGE_NOT_FOUND";
    public static final String ERR_PKG_NO_ANDROID_BUILD = "ERR_PKG_NO_ANDROID_BUILD";
    public static final String ERR_PKG_TASK_CANCELLED = "ERR_PKG_TASK_CANCELLED";
    public static final String ERR_PKG_HOOK_FAILED = "ERR_PKG_HOOK_FAILED";
    public static final String ERR_PKG_INSTALL_FAILED = "ERR_PKG_INSTALL_FAILED";
    public static final String ERR_PKG_CACHE_CLEAN_FAILED = "ERR_PKG_CACHE_CLEAN_FAILED";
    public static final String ERR_PKG_INVALID_GITHUB_PROXY = "ERR_PKG_INVALID_GITHUB_PROXY";
    public static final String ERR_PKG_LOCAL_SOURCE_FAILED = "ERR_PKG_LOCAL_SOURCE_FAILED";
    public static final String ERR_PKG_INDEX_TIMEOUT = "ERR_PKG_INDEX_TIMEOUT";
    public static final String ERR_PKG_INDEX_UNAVAILABLE = "ERR_PKG_INDEX_UNAVAILABLE";
    public static final String ERR_WRITE_FILE = "ERR_WRITE_FILE";
    public static final String ERR_FETCH_LL_DB = "ERR_FETCH_LL_DB";
    public static final String ERR_INVALID_VERSION_FORMAT = "ERR_INVALID_VERSION_FORMAT";
    public static final String ERR_LL_NOT_SUPPORTED = "ERR_LL_NOT_SUPPORTED";
    public static final String ERR_LL_VERSION_UNSUPPORTED = "ERR_LL_VERSION_UNSUPPORTED";
    public static final String ERR_LL_MANAGED_IN_VERSION_SETTINGS = "ERR_LL_MANAGED_IN_VERSION_SETTINGS";
    public static final String ERR_MOD_DELETE_FAILED = "ERR_MOD_DELETE_FAILED";
    public static final String ERR_NO_UPDATE_SOURCE = "ERR_NO_UPDATE_SOURCE";
    public static final String ERR_ALREADY_LATEST = "ERR_ALREADY_LATEST";

    public static final String LEVILAMINA_PACKAGE_ID = "github.com/LiteLDev/LeviLamina";
    /** The variant holding a package's client build (tooth.json label "client"). */
    public static final String CLIENT_VARIANT = "client";
    /** The built-in GitHub proxy (LeviLauncher's default): gh-proxy.org, which takes the whole GitHub URL. */
    public static final String DEFAULT_GITHUB_PROXY = "https://gh-proxy.org/https://github.com";
    private static final String[] FULL_URL_PROXY_HOSTS = {"gh-proxy.org", "ghproxy.vip", "gh.bibk.top"};
    private static final String GITHUB_ORIGIN = "https://github.com";
    private static final List<String> PROTECTED_DIRS = Collections.singletonList("mods");
    public static final long TASK_TIMEOUT_MS = TimeUnit.MINUTES.toMillis(15);
    public static final ExecutorService EXECUTOR = Executors.newCachedThreadPool(daemon("package-task"));

    private static final String TAG = "packages";
    private static final Pattern REPO = Pattern.compile("^[A-Za-z0-9._-]+/[A-Za-z0-9._-]+$");
    private static volatile PackageService instance;

    /** A launcher failure with its result code; the message is "code: detail". */
    public static final class Failure extends Exception {
        public final String code;

        public Failure(String code, String detail, Throwable cause) {
            super(detail == null || detail.isEmpty() ? code : code + ": " + detail, cause);
            this.code = code;
        }
    }

    public enum MirrorMode {
        AUTO, ON, OFF;

        public static MirrorMode of(String value) {
            for (MirrorMode m : values()) if (m.name().equalsIgnoreCase(value == null ? "" : value.trim())) return m;
            return AUTO;
        }
    }

    /** Metadata read from a local package archive or directory for import UI. */
    public static final class PackageInfo {
        public final String id, version, name, description;
        public final boolean hasEntry, modpack;
        public final Map<String, String> deps;

        PackageInfo(String id, String version, String name, String description,
                    boolean hasEntry, boolean modpack, Map<String, String> deps) {
            this.id = id;
            this.version = version;
            this.name = name;
            this.description = description;
            this.hasEntry = hasEntry;
            this.modpack = modpack;
            this.deps = Collections.unmodifiableMap(deps);
        }
    }

    /** Snapshot of a workspace's side, platform, and installed packages. */
    public static final class WorkspaceState {
        public final String side, platform;
        public final List<InstalledPackage> packages;

        WorkspaceState(String side, String platform, List<InstalledPackage> packages) {
            this.side = side;
            this.platform = platform;
            this.packages = Collections.unmodifiableList(packages);
        }
    }

    private final File filesDir, configDir, cacheDir, httpCacheDir;
    private final Context context;
    private final FeatureSettings settings;
    private volatile OkHttpClient http, cachedHttp;
    private final Map<String, Semaphore> locks = new ConcurrentHashMap<>();
    private final ReentrantReadWriteLock cacheLock = new ReentrantReadWriteLock(true);

    /** A service over the given app directories (tests); {@link #get()} after {@link #init} in the app. */
    public PackageService(Context context, FeatureSettings settings, File filesDir, File cacheDir) {
        this.context = context;
        this.settings = settings;
        this.filesDir = filesDir;
        this.configDir = new File(filesDir, "packages/config");
        this.cacheDir = new File(cacheDir, "packages");
        this.httpCacheDir = new File(cacheDir, "packages-http");
    }

    public static synchronized void init(Context context) {
        if (instance == null) {
            Context app = context.getApplicationContext();
            instance = new PackageService(app, FeatureSettings.getInstance(), app.getFilesDir(), app.getCacheDir());
        }
    }

    public static PackageService get() {
        PackageService s = instance;
        if (s == null) throw new IllegalStateException("PackageService.init has not run");
        return s;
    }

    /** For tests: replaces the app's service. */
    public static void set(PackageService service) {
        instance = service;
    }

    // #region Environment

    /** The platform (RID) of an Android ABI ({@code Build.SUPPORTED_ABIS[0]}). */
    public static String platformForAbi(String abi) {
        if (abi == null) return "android-arm64";
        switch (abi) {
            case "arm64-v8a": return "android-arm64";
            case "armeabi-v7a": return "android-arm";
            case "x86_64": return "android-x64";
            default: return "android-" + abi;
        }
    }

    /** This device's platform, a runtime identifier ("android-arm64" on an arm64 device). */
    public static String rid() {
        String[] abis = Build.SUPPORTED_ABIS;
        return abis == null || abis.length == 0 || abis[0] == null ? "android-arm64" : platformForAbi(abis[0]);
    }

    public static boolean hasJournal(File workspace) {
        return workspace != null && new File(workspace, PackageFile.JOURNAL_FILE_NAME).isFile();
    }

    /** {@code url} through the GitHub proxy prefix {@code proxy} when it is a github.com URL; else null. */
    public static String githubProxied(String proxy, String url) {
        if (proxy == null || proxy.isEmpty() || url == null || url.isEmpty()) return null;
        try {
            URI u = new URI(url);
            URI rewritten = Config.rewrite(proxy, u);
            if (rewritten == null) return null;
            String s = rewritten.toString();
            return s.equals(url) ? null : s;
        } catch (URISyntaxException | RuntimeException e) {
            return null;
        }
    }

    /** Null when {@code data} is a valid {@code lip.toml}, else why not. */
    public static String checkPackageFile(byte[] data) {
        try {
            PackageFile.parse(data);
            return null;
        } catch (LipException e) {
            return e.getMessage();
        }
    }

    /** Reads {@code lip.toml} from a local ZIP archive or directory for import UI. */
    public static PackageInfo readPackage(File archive, String platform) throws LipException {
        if (archive == null || !archive.exists()) {
            throw new LipException(ErrorCodes.ERR_PKG_LOCAL_NOT_FOUND, "Package file does not exist: " + archive);
        }
        try (ArchiveSource src = archive.isDirectory() ? Sources.directory(archive) : Sources.zip(archive)) {
            if (!src.files().contains("lip.toml")) {
                throw new LipException(ErrorCodes.ERR_PKG_LOCAL_NOT_A_PACKAGE,
                        "Not a package: " + archive.getName() + " has no lip.toml");
            }
            byte[] data = src.open("lip.toml", new Cancel());
            PackageFileDocument doc = PackageFile.parse(data);
            Entry entry = doc.selectEntry("", SIDE, platform);
            Map<String, String> deps = new LinkedHashMap<>();
            if (entry != null) {
                for (Dependency d : entry.deps()) deps.put(d.key(), d.range());
            }
            Info info = doc.info();
            return new PackageInfo(
                    doc.id(),
                    doc.version(),
                    info == null ? null : info.name(),
                    info == null ? null : info.description(),
                    entry != null,
                    entry != null && entry.modpack(),
                    deps);
        } catch (IOException e) {
            throw new LipException(ErrorCodes.ERR_PKG_INVALID_PACKAGE, "Cannot read " + archive + ": " + e.getMessage(), e);
        }
    }

    /** Validates a package source string (repo spec, https:// URL, or local path); null when valid. */
    public static String checkSource(String raw) {
        String s = raw == null ? "" : raw.trim();
        if (s.isEmpty()) return "enter a package source";
        if (s.startsWith("https://")) {
            try {
                URI u = new URI(s);
                if (u.getHost() == null || u.getHost().isEmpty()) return "invalid https URL";
                return null;
            } catch (URISyntaxException e) {
                return "invalid https URL";
            }
        }
        if (s.startsWith("file:")) {
            return s.startsWith("file:///") ? null : "invalid file URI";
        }
        if (s.startsWith("/") || s.startsWith("./") || s.startsWith("../")) {
            return null;
        }
        PackageSpec spec = Ids.parseSpec(s);
        if (spec != null && Ids.isValidId(spec.id())) {
            if (!spec.variant().isEmpty() && !Ids.isValidVariant(spec.variant())) {
                return "invalid package variant: " + spec.variant();
            }
            return null;
        }
        if (Request.parse(s) != null) return null;
        return "invalid package source";
    }

    /** The client of package operations (built on first use). */
    public OkHttpClient http() {
        OkHttpClient c = http;
        if (c == null) {
            synchronized (this) {
                if ((c = http) == null) {
                    http = c = new OkHttpClient.Builder()
                            .connectTimeout(15, TimeUnit.SECONDS)
                            .readTimeout(30, TimeUnit.SECONDS)
                            .build();
                }
            }
        }
        return c;
    }

    /** {@link #http()} with an HTTP cache, for the catalogue and the LeviLamina version database. */
    public OkHttpClient cachedHttp() {
        OkHttpClient c = cachedHttp;
        if (c == null) {
            synchronized (this) {
                if ((c = cachedHttp) == null) {
                    cachedHttp = c = http().newBuilder().cache(new Cache(httpCacheDir, 10L * 1024 * 1024)).build();
                }
            }
        }
        return c;
    }

    /** The app's package data directory (picked local packages are copied below it). */
    public File dataDir() {
        return new File(filesDir, "packages");
    }

    public File configDir() {
        return configDir;
    }

    public File cacheDir() {
        return cacheDir;
    }

    /** Total bytes stored in the package download cache. */
    public long cacheSize() {
        return directorySize(cacheDir);
    }

    private static long directorySize(File f) {
        if (f == null || !Files.exists(f.toPath(), LinkOption.NOFOLLOW_LINKS)) return 0;
        if (!Files.isDirectory(f.toPath(), LinkOption.NOFOLLOW_LINKS)) return f.length();
        File[] children = f.listFiles();
        if (children == null) return 0;
        long total = 0;
        for (File c : children) total += directorySize(c);
        return total;
    }

    private Host host(File workspace, Listener listener, BedrockLayout layout, String gameVersion) {
        return AndroidLipHost.create(
                rid(), configDir, cacheDir, dataDir(), http(),
                layout, gameVersion, listener, Confirmer.UNATTENDED);
    }

    private ConfigStore configStore() {
        Host h = AndroidLipHost.create(
                rid(), configDir, cacheDir, dataDir(), http(),
                null, null, Listener.NONE, Confirmer.UNATTENDED);
        return Config.open(h, null);
    }

    /** Opens a {@link Engine} for {@code workspace} wired to Android host adapters. */
    public Engine openEngine(File workspace, Listener listener) throws LipException {
        configuredGithubProxy();
        GameVersion instance = InstanceContent.versionAt(context, workspace);
        String game = instance == null || instance.versionCode == null ? null : instance.versionCode.trim();
        BedrockLayout layout = InstanceContent.layout(context, workspace, instance);
        EngineOptions options = new EngineOptions(SIDE, rid(), effectiveGithubProxy(), true, PROTECTED_DIRS);
        return EngineFactory.open(workspace, options, host(workspace, listener, layout, game));
    }

    /** Reads the workspace's state (supporting both {@code .lip/state.json} and legacy {@code tooth_lock.json}). */
    public WorkspaceState readWorkspaceState(File workspace) throws LipException {
        StateFile stateFile = PackageFile.readState(workspace);
        String side = stateFile != null ? stateFile.side() : SIDE;
        String platform = stateFile != null ? stateFile.platform() : rid();
        try (Engine e = openEngine(workspace, Listener.NONE)) {
            List<InstalledPackage> pkgs = e.packages(new Cancel());
            return new WorkspaceState(side, platform, pkgs);
        }
    }

    /** The GitHub proxy operations use: config.toml's, else the mirror default when mirroring; null for none. */
    public String effectiveGithubProxy() {
        String p = configuredGithubProxy();
        return p != null ? p : mirrorEnabled() ? DEFAULT_GITHUB_PROXY : null;
    }

    /**
     * config.toml's {@code github_proxy}, or null for none. A bare full-URL proxy that earlier versions offered
     * and saved (such as "https://gh-proxy.org") is completed ({@link #completeGithubProxy}) and saved back.
     */
    public String configuredGithubProxy() {
        ConfigStore store = configStore();
        String p;
        try {
            p = store.get(Scope.USER, Config.GITHUB_PROXY, new Cancel());
        } catch (LipException e) {
            warn("packages: cannot read config.toml", e);
            return null;
        }
        if (p != null && p.isEmpty()) p = null;
        String complete = completeGithubProxy(p);
        if (p != null && !p.equals(complete)) {
            try {
                store.set(Scope.USER, Config.GITHUB_PROXY, complete, new Cancel());
            } catch (LipException e) {
                warn("packages: cannot save the completed GitHub proxy " + complete, e);
            }
        }
        return complete;
    }

    /**
     * {@code proxy} with "/https://github.com" added when it is a bare full-URL proxy (FULL_URL_PROXY_HOSTS, or a
     * subdomain of one, with no path, query or fragment), so that the engine's path rewrite reaches GitHub
     * through it; any other proxy (and null) is returned unchanged.
     */
    public static String completeGithubProxy(String proxy) {
        if (proxy == null) return null;
        URI u;
        try {
            u = new URI(proxy);
        } catch (URISyntaxException e) {
            return proxy;
        }
        String host = u.getHost();
        String path = u.getRawPath() == null ? "" : u.getRawPath();
        if (host == null || !path.replace("/", "").isEmpty() || u.getRawQuery() != null || u.getRawFragment() != null) {
            return proxy;
        }
        host = host.toLowerCase(Locale.ROOT);
        for (String h : FULL_URL_PROXY_HOSTS) {
            if (host.equals(h) || host.endsWith("." + h)) return proxy.replaceAll("/+$", "") + "/" + GITHUB_ORIGIN;
        }
        return proxy;
    }

    public static MirrorMode mirrorMode() {
        return MirrorMode.of(get().settings.getPkgMirrorMode());
    }

    public static void setMirrorMode(MirrorMode mode) {
        get().settings.setPkgMirrorMode(mode == null || mode == MirrorMode.AUTO ? null : mode.name().toLowerCase(Locale.ROOT));
    }

    public static boolean mirrorEnabled() {
        return mirrorEnabled(mirrorMode(), Locale.getDefault(), TimeZone.getDefault().getID());
    }

    /** Auto mirrors for users in mainland China (time zone or locale). */
    public static boolean mirrorEnabled(MirrorMode mode, Locale locale, String timeZone) {
        if (mode != MirrorMode.AUTO) return mode == MirrorMode.ON;
        List<String> locales = locale == null ? Collections.emptyList()
                : Collections.singletonList(locale.toLanguageTag());
        return Config.isMainlandChina(timeZone == null ? "" : timeZone, locales);
    }

    /** "" or ERR_PKG_INVALID_GITHUB_PROXY / ERR_WRITE_FILE; blank resets to the default. */
    public String setGithubProxy(String raw) {
        String p = completeGithubProxy(raw == null ? "" : raw.trim().replaceAll("/+$", ""));
        ConfigStore store = configStore();
        try {
            if (p.isEmpty()) {
                store.delete(Scope.USER, Config.GITHUB_PROXY, new Cancel());
            } else {
                String normalized = Config.normalizeGithubProxy(p);
                if (!Config.isValidGithubProxy(normalized)) return ERR_PKG_INVALID_GITHUB_PROXY;
                store.set(Scope.USER, Config.GITHUB_PROXY, normalized, new Cancel());
            }
            return "";
        } catch (LipException e) {
            return ErrorCodes.ERR_PKG_INVALID_GITHUB_PROXY.equals(e.code())
                    || ErrorCodes.ERR_PKG_INVALID_ARGUMENT.equals(e.code())
                    ? ERR_PKG_INVALID_GITHUB_PROXY : ERR_WRITE_FILE;
        }
    }

    // #endregion

    // #region Workspaces and locks

    /**
     * The workspace of an instance: the directory holding its mods folder (the instance directory), else
     * the profile root of the instance.
     */
    public File workspaceDir(GameVersion version) {
        if (version.versionDir != null) return version.versionDir.getAbsoluteFile();
        return new File(LauncherStorage.getMinecraftRoot(context), LauncherStorage.sanitizeProfileId(version.getStorageProfileId()));
    }

    /** The workspace of version, checked: an existing directory whose state is for this device. */
    public File resolve(GameVersion version) throws Failure {
        return resolveState(version).dir;
    }

    /** A checked workspace with its state, read once. */
    static final class Resolved {
        final File dir;
        final WorkspaceState state;

        Resolved(File dir, WorkspaceState state) {
            this.dir = dir;
            this.state = state;
        }
    }

    Resolved resolveState(GameVersion version) throws Failure {
        if (version == null) throw new Failure(ERR_TARGET_NOT_FOUND, "no instance", null);
        File dir;
        try {
            dir = workspaceDir(version);
        } catch (RuntimeException e) {
            throw new Failure(ERR_ACCESS_VERSIONS_DIR, e.getMessage(), e);
        }
        if (!dir.isDirectory()) throw new Failure(ERR_TARGET_NOT_FOUND, dir.toString(), null);
        WorkspaceState s;
        try {
            s = readWorkspaceState(dir);
        } catch (LipException e) {
            throw new Failure(codeOf(e, ERR_PKG_WORKSPACE_INVALID), message(e), e);
        }
        if (!SIDE.equals(s.side) || !rid().equals(s.platform)) {
            throw new Failure(ERR_PKG_WORKSPACE_ENV_MISMATCH, "the workspace records " + s.side + "/" + s.platform
                    + ", this device is " + SIDE + "/" + rid(), null);
        }
        return new Resolved(dir, s);
    }

    private Semaphore lockOf(File dir) {
        String key;
        try {
            key = dir.getCanonicalPath();
        } catch (IOException e) {
            key = dir.getAbsolutePath();
        }
        return locks.computeIfAbsent(key, k -> new Semaphore(1));
    }

    /** Whether an operation holds dir (launch, backup and delete guards). */
    public boolean isBusy(File dir) {
        return dir != null && lockOf(dir).availablePermits() == 0;
    }

    /**
     * Why the launcher may not change the instance's mods now: an operation holds it, or an interrupted one
     * left its journal (recovered by the next operation, launch or backup); null otherwise.
     */
    public String busyReason(File dir) {
        if (isBusy(dir)) return "a package operation is changing the instance";
        if (hasJournal(dir)) return "an interrupted package operation has not been recovered yet";
        return null;
    }

    /** A held workspace lock. */
    public interface Held extends AutoCloseable {
        @Override
        void close();
    }

    /** Holds dir's lock (no operation runs meanwhile); null when an operation holds it. */
    public Held tryLock(File dir) {
        Semaphore lock = lockOf(dir);
        if (!lock.tryAcquire()) return null;
        AtomicInteger once = new AtomicInteger();
        return () -> {
            if (once.getAndIncrement() == 0) lock.release();
        };
    }

    /**
     * Holds dir's lock after recovering an interrupted operation (backups, restores, launch);
     * IOException when an operation holds it or recovery fails.
     */
    public Held lockWorkspace(File dir) throws IOException {
        Held held = tryLock(dir);
        if (held == null) throw new IOException(context.getString(org.levimc.launcher.R.string.pkg_err_workspace_busy));
        try {
            if (hasJournal(dir)) {
                try (Engine e = openEngine(dir, logListener())) {
                    e.recover(new Cancel());
                }
            }
        } catch (LipException e) {
            held.close();
            throw new IOException(context.getString(org.levimc.launcher.R.string.pkg_err_recover_failed, e.getMessage()), e);
        }
        return held;
    }

    private interface TryAcquire {
        boolean within(long millis) throws InterruptedException;
    }

    /** Waits for a lock, failing as soon as cancel fires. */
    private static void acquire(TryAcquire lock, Cancel cancel) throws LipException {
        while (true) {
            if (cancel != null) cancel.check();
            try {
                if (lock.within(50)) return;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new LipException(ErrorCodes.ERR_PKG_TASK_CANCELLED, "interrupted", e);
            }
        }
    }

    /** One engine call under the workspace lock, the shared cache lock and a wake lock. */
    private interface Op<T> {
        T run(Engine engine) throws LipException;
    }

    /** Runs op; after it succeeded, the mod list of the instance follows (failed operations change nothing). */
    private <T> T locked(File dir, Cancel cancel, Listener listener, Op<T> op) throws LipException {
        boolean existed = dir.isDirectory();
        PowerManager.WakeLock wake = wakeLock();
        Semaphore lock = lockOf(dir);
        try {
            T result;
            acquire(ms -> lock.tryAcquire(ms, TimeUnit.MILLISECONDS), cancel);
            try {
                acquire(ms -> cacheLock.readLock().tryLock(ms, TimeUnit.MILLISECONDS), cancel);
                try {
                    if (existed && !dir.isDirectory()) {
                        throw new LipException(ErrorCodes.ERR_PKG_OPERATION_FAILED, "the instance " + dir + " was removed");
                    }
                    try (Engine e = openEngine(dir, listener)) {
                        result = op.run(e);
                    }
                } finally {
                    cacheLock.readLock().unlock();
                }
            } finally {
                lock.release();
            }
            InstalledPackages.sync(dir);
            return result;
        } catch (RuntimeException e) {
            warn("package operation failed", e);
            throw new LipException(ErrorCodes.ERR_PKG_OPERATION_FAILED, "internal error: " + e, e);
        } finally {
            if (wake != null && wake.isHeld()) wake.release();
        }
    }

    private PowerManager.WakeLock wakeLock() {
        try {
            PowerManager pm = context == null ? null : (PowerManager) context.getSystemService(Context.POWER_SERVICE);
            if (pm == null) return null;
            PowerManager.WakeLock w = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "levi:package-task");
            w.setReferenceCounted(false);
            w.acquire(TimeUnit.MINUTES.toMillis(20));
            return w;
        } catch (RuntimeException e) {
            return null;
        }
    }

    // #endregion

    // #region Identifiers

    /** A catalogue identifier ("owner/repo", "github.com/owner/repo", a GitHub URL; "#variant", "@version" allowed). */
    public static final class Request {
        /** "owner/repo", with "#variant" for a variant other than client. */
        public final String identifier;
        /** "github.com/owner/repo". */
        public final String packageId;
        /** The requested variant other than client, or "". */
        public final String variant;
        /** The source of a new install ("#client" unless another variant or a bare "#" is named). */
        public final String requestRef;
        /** The source tried when requestRef has no package for this device ("" for none). */
        public final String fallbackRef;

        Request(String identifier, String packageId, String variant, String requestRef, String fallbackRef) {
            this.identifier = identifier;
            this.packageId = packageId;
            this.variant = variant;
            this.requestRef = requestRef;
            this.fallbackRef = fallbackRef;
        }

        /** null when s is not a GitHub repository identifier. */
        public static Request parse(String s) {
            String t = s == null ? "" : s.trim();
            String variant = "";
            boolean marker = false;
            int hash = t.indexOf('#');
            if (hash >= 0) {
                marker = true;
                variant = t.substring(hash + 1).trim();
                t = t.substring(0, hash).trim();
                int at = variant.indexOf('@');
                if (at >= 0) variant = variant.substring(0, at).trim();
            } else if (t.indexOf('@') >= 0) {
                t = t.substring(0, t.indexOf('@')).trim();
            }
            t = t.replaceFirst("(?i)^https?://", "").replaceAll("^/+|/+$", "");
            String[] parts = t.split("/+");
            if (parts.length == 3 && parts[0].equalsIgnoreCase("github.com")) parts = new String[]{parts[1], parts[2]};
            String base = parts.length == 2 ? parts[0] + "/" + parts[1] : "";
            if (!REPO.matcher(base).matches()) return null;
            String id = "github.com/" + base;
            if (!variant.isEmpty() && !variant.equalsIgnoreCase(CLIENT_VARIANT)) {
                if (LegacyVariants.base(variant) == null) {
                    return new Request(base + "#" + variant, id, variant, id + "#" + LegacyVariants.legacy(variant), id + "#" + variant);
                }
                return new Request(base + "#" + variant, id, variant, id + "#" + variant, "");
            }
            if (marker && variant.isEmpty()) return new Request(base, id, "", id, "");
            return new Request(base, id, "", id + "#" + CLIENT_VARIANT, id);
        }
    }

    /** The catalogue identifier of an installed package ("Owner/Repo[#variant]"); null when it is not on GitHub. */
    public static String frontendIdentifier(String id, String variant) {
        String s = (id == null ? "" : id.trim()).replaceFirst("(?i)^https?://", "");
        String[] parts = s.split("/+");
        if (parts.length == 3 && parts[0].equalsIgnoreCase("github.com")) parts = new String[]{parts[1], parts[2]};
        else if (!(parts.length == 2 && !parts[0].contains("."))) return null;
        String v = LegacyVariants.foldName(variant == null ? "" : variant.trim());
        return parts[0] + "/" + parts[1] + (v.isEmpty() ? "" : "#" + v);
    }

    /** ASCII-lowercase key of an id or identity. */
    public static String key(String id) {
        return id == null ? "" : id.trim().toLowerCase(Locale.ROOT);
    }

    /** Whether an id or identifier ("owner/repo", "#variant" allowed) names LeviLamina. */
    public static boolean isLeviLamina(String packageId) {
        return Catalog.Index.lookupKey(packageId).equals("github.com/liteldev/levilamina");
    }

    // #endregion

    // #region State

    /** The installed package with packageId (any variant); null when none. */
    static InstalledPackage find(WorkspaceState state, String packageId) {
        if (state != null) {
            for (InstalledPackage p : state.packages) {
                if (key(p.id()).equals(key(packageId))) return p;
            }
        }
        return null;
    }

    /** The state of each catalogue identifier in the instance (one read of its state file). */
    public List<CatalogModels.InstallState> installStates(GameVersion version, List<String> identifiers) {
        List<CatalogModels.InstallState> out = new ArrayList<>();
        String failure = "";
        WorkspaceState state = null;
        try {
            state = resolveState(version).state;
        } catch (Failure e) {
            failure = e.code;
        }
        for (String identifier : identifiers) {
            Request r = Request.parse(identifier);
            InstalledPackage p = r == null || state == null ? null : find(state, r.packageId);
            out.add(r == null ? CatalogModels.InstallState.failed(ERR_PACKAGE_INVALID_IDENTIFIER)
                    : !failure.isEmpty() ? CatalogModels.InstallState.failed(failure)
                    : p == null ? CatalogModels.InstallState.NOT_INSTALLED
                    : CatalogModels.InstallState.installed(p.explicit(), p.version()));
        }
        return out;
    }

    public CatalogModels.InstallState installState(GameVersion version, String identifier) {
        return installStates(version, Collections.singletonList(identifier)).get(0);
    }

    // #endregion

    // #region Operations

    /** The result code of a failed operation whose usual failure is failedCode. */
    static String codeOf(LipException e, String failedCode) {
        if (e == null || e.code() == null) return failedCode;
        switch (e.code()) {
            case ErrorCodes.ERR_PKG_TASK_CANCELLED:
                return ERR_PKG_TASK_CANCELLED;
            case ErrorCodes.ERR_PKG_HOOK_FAILED:
                return ERR_PKG_HOOK_FAILED;
            case ErrorCodes.ERR_PKG_WORKSPACE_LOCKED:
                return ERR_PKG_WORKSPACE_BUSY;
            case ErrorCodes.ERR_PKG_INVALID_STATE:
                return ERR_PKG_WORKSPACE_INVALID;
            case ErrorCodes.ERR_PKG_INVALID_GITHUB_PROXY:
                return ERR_PKG_INVALID_GITHUB_PROXY;
            case ErrorCodes.ERR_PKG_VERSION_NOT_FOUND:
                return ERR_PKG_NO_ANDROID_BUILD;
            default:
                return failedCode;
        }
    }

    private static String fail(Listener l, LipException e, String failedCode) {
        warn(e.code() + ": " + message(e));
        if (l != null) l.log(Listener.Level.ERROR, message(e));
        return codeOf(e, failedCode);
    }

    private static boolean canFallbackVariant(LipException e) {
        if (e == null || e.code() == null) return false;
        String code = e.code();
        return ErrorCodes.ERR_PKG_NOT_FOUND.equals(code)
                || ErrorCodes.ERR_PKG_VERSION_NOT_FOUND.equals(code)
                || ErrorCodes.ERR_PKG_UNRESOLVED.equals(code);
    }

    /**
     * Installs the catalogue package identifier at packageVersion, or updates it when it is installed
     * explicitly. An installed variant is changed in place; a new install asks for the client variant
     * and falls back to the default variant when that has no package for this device.
     */
    public String installPackage(Cancel c, Listener l, GameVersion version, String identifier, String packageVersion) {
        Request r = Request.parse(identifier);
        if (r == null) return ERR_PACKAGE_INVALID_IDENTIFIER;
        String v = packageVersion == null ? "" : packageVersion.trim();
        if (v.isEmpty()) return ERR_PACKAGE_VERSION_REQUIRED;
        Resolved w;
        try {
            w = resolveState(version);
        } catch (Failure e) {
            return e.code;
        }
        File dir = w.dir;
        InstalledPackage installed = find(w.state, r.packageId);
        if (installed != null && (r.variant.isEmpty() || LegacyVariants.same(installed.variant(), r.variant))) {
            return installOrUpdate(c, l, dir, installed.identity() + "@" + v, installed.explicit(), ERR_PACKAGE_INSTALL_FAILED);
        }
        String code = installOrUpdate(c, l, dir, r.requestRef + "@" + v, false,
                r.fallbackRef.isEmpty() ? ERR_PACKAGE_INSTALL_FAILED : null);
        return code != null ? code : installOrUpdate(c, l, dir, r.fallbackRef + "@" + v, false, ERR_PACKAGE_INSTALL_FAILED);
    }

    /**
     * Installs (or updates when explicit) one source; on "already explicitly installed" it updates. With
     * a null failedCode, a failure to find a package for source returns null (the caller falls back).
     */
    String installOrUpdate(Cancel c, Listener l, File dir, String source, boolean update, String failedCode) {
        List<String> args = Collections.singletonList(source);
        OperationOptions opts = new OperationOptions(false, ignoreScripts(), false);
        try {
            locked(dir, c, l, e -> {
                if (update) e.update(args, opts, c);
                else e.install(args, opts, c);
                return null;
            });
            return "";
        } catch (LipException e) {
            if (!update && ErrorCodes.ERR_PKG_ALREADY_INSTALLED.equals(e.code())) {
                return installOrUpdate(c, l, dir, source, true, failedCode == null ? ERR_PACKAGE_INSTALL_FAILED : failedCode);
            }
            if (failedCode == null && canFallbackVariant(e)) {
                if (l != null) {
                    l.log(Listener.Level.INFO, "The release keeps no separate client build; installing the variant as it is");
                }
                return null;
            }
            return fail(l, e, failedCode == null ? ERR_PACKAGE_INSTALL_FAILED : failedCode);
        }
    }

    /** Installs a source the engine takes as it is: a local path, an https:// URL or "host/path[#variant]@version". */
    public String installSource(Cancel c, Listener l, GameVersion version, String source) {
        String arg = source == null ? "" : source.trim();
        if (arg.isEmpty()) return ERR_PACKAGE_INVALID_IDENTIFIER;
        try {
            return installOrUpdate(c, l, resolve(version), arg, false, ERR_PACKAGE_INSTALL_FAILED);
        } catch (Failure e) {
            return e.code;
        }
    }

    /**
     * Uninstalls the explicitly installed package with packageId (by its identity, else identity).
     * ERR_PACKAGE_REQUIRED_BY_DEPENDENTS when it is only a dependency,
     * ERR_PACKAGE_DEMOTED_TO_DEPENDENCY when it stays installed as a dependency of another package.
     */
    public String uninstallById(Cancel c, Listener l, GameVersion version, String packageId, String identity) {
        Resolved w;
        try {
            w = resolveState(version);
        } catch (Failure e) {
            return e.code;
        }
        File dir = w.dir;
        InstalledPackage p = find(w.state, packageId);
        if (p != null && !p.explicit()) return ERR_PACKAGE_REQUIRED_BY_DEPENDENTS;
        String target = p != null ? p.identity() : identity;
        OperationOptions opts = new OperationOptions(false, ignoreScripts(), false);
        try {
            boolean demoted = locked(dir, c, l, e -> {
                e.uninstall(Collections.singletonList(target), opts, c);
                for (InstalledPackage after : e.packages(c)) {
                    if (key(after.identity()).equals(key(target)) && !after.explicit()) return true;
                }
                return false;
            });
            return demoted ? ERR_PACKAGE_DEMOTED_TO_DEPENDENCY : "";
        } catch (LipException e) {
            if (ErrorCodes.ERR_PKG_NOT_INSTALLED.equals(e.code())) return "";
            return fail(l, e, ERR_PACKAGE_UNINSTALL_FAILED);
        }
    }

    /** Finishes or undoes an interrupted operation of the instance; "" also when there was none. */
    public String recover(Cancel c, Listener l, GameVersion version) {
        try {
            File dir = resolve(version);
            if (!hasJournal(dir)) return "";
            locked(dir, c, l, e -> {
                e.recover(c);
                return null;
            });
            return "";
        } catch (Failure e) {
            return e.code;
        } catch (LipException e) {
            return fail(l, e, ERR_PACKAGE_INSTALL_FAILED);
        }
    }

    /**
     * Clears the download cache once running operations have finished, and the copies of picked local packages
     * no instance was installed from.
     */
    public String cacheClean(Cancel c, Listener l) {
        try {
            acquire(ms -> cacheLock.writeLock().tryLock(ms, TimeUnit.MILLISECONDS), c);
            try {
                deleteTree(cacheDir);
                pruneLocalCopies();
                return "";
            } finally {
                cacheLock.writeLock().unlock();
            }
        } catch (LipException e) {
            return fail(l, e, ERR_PKG_CACHE_CLEAN_FAILED);
        }
    }

    /** Recursively deletes a file or directory without following symlinks. */
    public static boolean deleteTree(File f) {
        if (f == null) return true;
        if (!Files.exists(f.toPath(), LinkOption.NOFOLLOW_LINKS)) return true;
        if (Files.isDirectory(f.toPath(), LinkOption.NOFOLLOW_LINKS)) {
            File[] children = f.listFiles();
            if (children != null) {
                for (File c : children) deleteTree(c);
            }
        }
        return f.delete();
    }

    /** Deletes dataDir/local/&lt;hash&gt; copies older than an hour that no instance's state names (all must be readable). */
    private void pruneLocalCopies() {
        VersionManager vm = VersionManager.getIfInitialized();
        File[] copies = LocalSources.localDir(dataDir()).listFiles();
        if (vm == null || copies == null) return;
        List<GameVersion> versions = new ArrayList<>(vm.getInstalledVersions());
        versions.addAll(vm.getCustomVersions());
        StringBuilder refs = new StringBuilder();
        try {
            for (GameVersion v : versions) {
                File dir = workspaceDir(v);
                if (!dir.isDirectory()) continue;
                for (InstalledPackages.Pkg p : InstalledPackages.read(dir).packages()) refs.append(p.ref).append('\n');
            }
        } catch (Failure | RuntimeException e) {
            warn("not pruning local package copies: " + message(e));
            return;
        }
        long before = System.currentTimeMillis() - TimeUnit.HOURS.toMillis(1);
        for (File copy : copies) {
            if (copy.lastModified() < before && !refs.toString().contains("/" + LocalSources.DIR_NAME + "/" + copy.getName() + "/")) {
                deleteTree(copy);
            }
        }
    }

    private boolean ignoreScripts() {
        return !settings.isPkgRunScripts();
    }

    // #endregion

    // #region Cancellation

    public static Failure cancelled() {
        return new Failure(ERR_PKG_TASK_CANCELLED, "cancelled", null);
    }

    /** Fails with ERR_PKG_TASK_CANCELLED once c (or null: never) is cancelled. */
    public static void check(Cancel c) throws Failure {
        if (c != null && c.isCancelled()) throw cancelled();
    }

    /** A token cancelled with parent (null: none) or after millis. */
    public static Cancel child(Cancel parent, long millis) {
        Cancel c = new Cancel().withTimeout(millis);
        if (parent != null) parent.onCancel(c::cancel);
        return c;
    }

    // #endregion

    // #region Logging

    /** s trimmed; "" for null. */
    public static String trim(String s) {
        return s == null ? "" : s.trim();
    }

    /** The detail of a failure for the log and the task console: its message, then each cause that adds one (as lip prints it). */
    public static String message(Throwable t) {
        if (t == null) return "";
        StringBuilder b = new StringBuilder(t.getMessage() != null ? t.getMessage() : t.toString());
        for (Throwable c = t.getCause(); c != null && c != c.getCause(); c = c.getCause()) {
            String m = c.getMessage();
            if (m != null && !m.isEmpty() && b.indexOf(m) < 0) b.append("\n  caused by: ").append(m);
        }
        return b.toString();
    }

    /** The result code of a failure. */
    public static String code(Throwable t) {
        if (t instanceof Failure) return ((Failure) t).code;
        if (t instanceof LipException) return codeOf((LipException) t, ERR_PKG_INSTALL_FAILED);
        return t == null ? "" : ERR_PKG_INSTALL_FAILED;
    }

    public static void info(String message) {
        try {
            Log.i(TAG, message);
        } catch (RuntimeException e) {
            System.err.println("I/" + TAG + ": " + message);
        }
    }

    public static void warn(String message) {
        warn(message, null);
    }

    public static void warn(String message, Throwable t) {
        try {
            Log.w(TAG, message, t);
        } catch (RuntimeException e) {
            System.err.println("W/" + TAG + ": " + message + (t == null ? "" : ": " + t));
        }
    }

    /** A listener that only logs (operations without a task). */
    public static Listener logListener() {
        return new Listener() {
            @Override
            public void log(Level level, String message) {
                if (level == Level.INFO) info(message);
                else warn(message);
            }

            @Override
            public void progress(String id, Stage stage, String pkg, long current, long total, boolean bytes) {
            }
        };
    }

    private static java.util.concurrent.ThreadFactory daemon(String prefix) {
        AtomicInteger n = new AtomicInteger();
        return r -> {
            Thread t = new Thread(r, prefix + "-" + n.incrementAndGet());
            t.setDaemon(true);
            return t;
        };
    }

    // #endregion
}
