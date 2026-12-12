package org.levimc.launcher.core.packages.engine;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import okhttp3.OkHttpClient;

/**
 * A package manager for one workspace (a game instance directory) that follows the lip protocol: install,
 * update and uninstall (cli 5.1-5.3) as atomic operations (workspace 7.4), recovery of interrupted ones,
 * and the state of the workspace. Side {@code client}; platform (RID) as the state file records it, else the
 * device's. All calls block; call them off the main thread.
 */
public final class PackageEngine {
    public static final String SIDE = Manifest.SIDE_CLIENT;
    static final String TOOTH_LOCK = "tooth_lock.json";

    private enum Op { INSTALL, UPDATE, UNINSTALL }

    private final File root;
    private final Config config;
    private final OkHttpClient client;
    private final String devicePlatform, defaultGithubProxy;
    private final BedrockLayout layout;
    /** The game version of the instance, which satisfies dependencies on the client game ({@link ClientGame}); or null. */
    private final String gameVersion;
    /** Reads the CurseForge API for packages curseforge.com/<project> ({@link CurseForge}); null without an API key. */
    private CurseForge.Reader curseForge;
    /** Why a workspace without a layout holds no Bedrock content. */
    static final String NO_LAYOUT = "this instance cannot hold, as where its game keeps its data is not known";

    /** {@code defaultGithubProxy} (or null) applies when config.toml sets no {@code github_proxy}. */
    public PackageEngine(File workspace, Config config, OkHttpClient client, String devicePlatform, String defaultGithubProxy) {
        this(workspace, config, client, devicePlatform, defaultGithubProxy, null);
    }

    /** {@code layout} (or null for none) is where the Bedrock content of packages goes. */
    public PackageEngine(File workspace, Config config, OkHttpClient client, String devicePlatform, String defaultGithubProxy,
                         BedrockLayout layout) {
        this(workspace, config, client, devicePlatform, defaultGithubProxy, layout, null);
    }

    /**
     * {@code gameVersion} (or null when not known) is the version of the instance's game ("1.21.132.1"): what satisfies
     * a dependency on the client game {@code github.com/LiteLDev/minecraft}, which is never installed.
     */
    public PackageEngine(File workspace, Config config, OkHttpClient client, String devicePlatform, String defaultGithubProxy,
                         BedrockLayout layout, String gameVersion) {
        this.gameVersion = gameVersion;
        this.layout = layout != null ? layout : BedrockLayout.unavailable(NO_LAYOUT);
        this.root = workspace;
        this.config = config;
        this.client = client;
        this.devicePlatform = devicePlatform;
        this.defaultGithubProxy = defaultGithubProxy;
    }

    /** Sets how the engine reads the CurseForge API (null: packages of CurseForge cannot be resolved); returns this. */
    public PackageEngine curseForge(CurseForge.Reader reader) {
        this.curseForge = reader;
        return this;
    }

    /** The platform (RID) of an Android ABI ({@code Build.SUPPORTED_ABIS[0]}). */
    public static String platformForAbi(String abi) {
        switch (abi) {
            case "arm64-v8a": return "android-arm64";
            case "armeabi-v7a": return "android-arm";
            case "x86_64": return "android-x64";
            default: return "android-" + abi;
        }
    }

    /** {@code url} through the GitHub proxy {@code proxy} when it is a GitHub request; else null. */
    public static String githubProxied(String proxy, String url) {
        return Http.proxied(proxy, url);
    }

    public static boolean hasJournal(File workspace) {
        return Journal.exists(workspace);
    }

    /** Installs packages; each becomes explicitly installed (cli 5.1). */
    public Plan install(List<String> sources, boolean ignoreScripts, Cancel cancel, Listener listener) throws PackageException {
        return run(Op.INSTALL, sources, ignoreScripts, cancel, listener);
    }

    /** Updates the installed packages the sources name, or every explicitly installed one without any (cli 5.3). */
    public Plan update(List<String> sources, boolean ignoreScripts, Cancel cancel, Listener listener) throws PackageException {
        return run(Op.UPDATE, sources, ignoreScripts, cancel, listener);
    }

    /** Uninstalls explicitly installed packages by identity, with the dependencies nothing else needs (cli 5.2). */
    public Plan uninstall(List<String> identities, boolean ignoreScripts, Cancel cancel, Listener listener) throws PackageException {
        return run(Op.UNINSTALL, identities, ignoreScripts, cancel, listener);
    }

    /** Recovers an interrupted operation under the workspace lock; false when there was none. */
    public boolean recover(Cancel cancel, Listener listener) throws PackageException {
        cancel.check();
        try (Journal j = Journal.lock(root, Journal.outsideRoots(layout))) {
            if (!Journal.exists(root)) return false;
            j.recover(listener);
            return true;
        }
    }

    /** Content to adopt: the local source of its content package and the files of the workspace it already has. */
    public static final class Adoption {
        public final String source;
        public final List<String> files;

        public Adoption(String source, List<String> files) {
            this.source = source;
            this.files = Collections.unmodifiableList(new ArrayList<>(files));
        }
    }

    /**
     * Adoption (lip-workspace(7), "Adoption"): records content placed by hand as the explicitly installed content
     * packages of {@code adoptions}, owning the files they list, without changing any file of the workspace; only the
     * state file is written. One whose package has no entry for the workspace, whose identity is installed already or
     * one of whose files a package owns is left alone, so adopting again changes nothing. Returns the identities
     * adopted. A workspace with a tooth_lock.json and no state file is left to its first operation.
     */
    public List<String> adopt(List<Adoption> adoptions, Cancel cancel, Listener listener) throws PackageException {
        cancel.check();
        List<String> adopted = new ArrayList<>();
        try (Journal journal = Journal.lock(root, Journal.outsideRoots(layout))) {
            if (Journal.exists(root)) journal.recover(listener);
            File stateFile = new File(root, StateFile.PATH);
            if (!stateFile.exists() && new File(root, TOOTH_LOCK).exists()) return adopted;
            StateFile old = load(null);
            if (old == null) old = new StateFile(SIDE, devicePlatform, Collections.<StateFile.Pkg>emptyList());
            if (!old.side.equals(SIDE)) return adopted;
            Set<String> owned = new HashSet<>(), identities = new HashSet<>();
            for (StateFile.Pkg p : old.packages) {
                identities.add(Resolver.key(p.identity()));
                for (String f : p.files) owned.add(Resolver.key(f));
            }
            List<StateFile.Pkg> pkgs = new ArrayList<>(old.packages);
            for (Adoption a : adoptions) {
                cancel.check();
                Source s;
                Manifest m;
                try {
                    s = Source.parse(a.source);
                    if (s.kind != Source.Kind.LOCAL || !s.variant.isEmpty()) continue;
                    try (Archive archive = Archive.local(new File(s.location))) {
                        m = Manifest.read(archive.read(Manifest.FILE), null, SIDE, old.platform, null);
                    }
                } catch (PackageException | IOException e) {
                    listener.log(Listener.Level.WARN, "Not adopting " + a.source + ": " + e.getMessage());
                    continue;
                }
                boolean free = m.entry("", SIDE, old.platform) != null && !identities.contains(Resolver.key(m.id));
                for (String f : a.files) free &= journal.safe(f) && !owned.contains(Resolver.key(f));
                if (!free) continue;
                pkgs.add(new StateFile.Pkg(m, "", true, s.toString(), null, a.files));
                identities.add(Resolver.key(m.id));
                for (String f : a.files) owned.add(Resolver.key(f));
                adopted.add(m.id);
            }
            if (adopted.isEmpty()) return adopted;
            try {
                TextFormats.writeAtomically(stateFile, new StateFile(old.side, old.platform, pkgs).toJson());
            } catch (IOException e) {
                throw Journal.io("Cannot write the state file", e);
            }
            return adopted;
        }
    }

    public boolean importLocalMod(String folder, File source, java.util.function.Predicate<String> replace,
                                  Cancel cancel, Listener listener) throws PackageException {
        cancel.check();
        if (!validModFolder(folder)) return false;
        try (Journal journal = Journal.lock(root, Journal.outsideRoots(layout));
             Archive archive = Archive.directory(source)) {
            if (Journal.exists(root)) journal.recover(listener);
            StateFile old = load(null);
            if (old == null) old = new StateFile(SIDE, devicePlatform, Collections.emptyList());
            StateFile next = withoutLocalModOwner(old, folder);
            if (next == null) return false;
            journal.begin();
            try {
                new Workspace(root, next.packages, journal, false, cancel, listener, layout).importLocalMod(folder, archive, replace);
                cancel.check();
                journal.commit(next.toJson());
                return true;
            } catch (PackageException | RuntimeException e) {
                try {
                    journal.undo();
                } catch (PackageException recovery) {
                    e.addSuppressed(recovery);
                }
                throw e;
            }
        }
    }

    /** Releases the content-package record before a confirmed deletion of the entire mod folder. */
    public boolean releaseLocalMod(String folder, Cancel cancel, Listener listener) throws PackageException {
        cancel.check();
        if (!validModFolder(folder)) return false;
        try (Journal journal = Journal.lock(root, Journal.outsideRoots(layout))) {
            if (Journal.exists(root)) journal.recover(listener);
            StateFile old = load(null);
            if (old == null) return true;
            StateFile next = withoutLocalModOwner(old, folder);
            if (next == null) return false;
            if (next != old) {
                cancel.check();
                try {
                    TextFormats.writeAtomically(new File(root, StateFile.PATH), next.toJson());
                } catch (IOException e) {
                    throw Journal.io("Cannot write the state file", e);
                }
            }
            return true;
        }
    }

    private static boolean validModFolder(String folder) {
        return folder != null && !folder.isEmpty() && !folder.equals(".") && !folder.equals("..")
                && folder.indexOf('/') < 0 && folder.indexOf('\\') < 0 && folder.indexOf('\0') < 0;
    }

    private StateFile withoutLocalModOwner(StateFile old, String folder) throws PackageException {
        if (!SIDE.equals(old.side) || !devicePlatform.equals(old.platform)) return null;
        String prefix = Resolver.key("mods/" + folder + "/");
        StateFile.Pkg owner = null;
        for (StateFile.Pkg pkg : old.packages) {
            for (String file : pkg.files) {
                if (!Resolver.key(file).startsWith(prefix)) continue;
                if (owner != null && owner != pkg) return null;
                owner = pkg;
            }
        }
        if (owner == null) return old;
        if (!replaceableLocalMod(old, owner, folder, prefix)) return null;
        List<StateFile.Pkg> kept = new ArrayList<>(old.packages);
        kept.remove(owner);
        return new StateFile(old.side, old.platform, kept);
    }

    private static boolean replaceableLocalMod(StateFile state, StateFile.Pkg owner, String folder, String prefix)
            throws PackageException {
        if (!owner.explicit || !owner.variant.isEmpty()
                || !owner.manifest.id.equalsIgnoreCase("levimc.internal/mcmod/" + folder)) {
            return false;
        }
        if (Source.parse(owner.ref).kind != Source.Kind.LOCAL) return false;
        Manifest.Entry entry = owner.manifest.entry(owner.variant, state.side, state.platform);
        if (entry == null || entry.modpack || !entry.deps.isEmpty() || entry.assets.size() != 1
                || entry.mcmod() == null || !entry.preInstall.isEmpty() || !entry.postInstall.isEmpty()
                || !entry.preUninstall.isEmpty() || !entry.postUninstall.isEmpty()
                || !entry.preserve.isEmpty() || !entry.purge.isEmpty()) return false;
        for (String file : owner.files) if (!Resolver.key(file).startsWith(prefix)) return false;
        for (StateFile.Pkg pkg : state.packages) {
            if (pkg == owner) continue;
            Manifest.Entry other = pkg.manifest.entry(pkg.variant, state.side, state.platform);
            if (other == null) return false;
            for (String dep : other.deps.keySet()) {
                if (Resolver.key(dep).equals(Resolver.key(owner.identity()))) return false;
            }
        }
        return true;
    }

    /** The state file, read without the lock (workspace 7.2); a tooth_lock.json is read without commits. */
    public State state() throws PackageException {
        StateFile s = load(null);
        return new State(s == null ? new StateFile(SIDE, devicePlatform, Collections.<StateFile.Pkg>emptyList()) : s);
    }

    /** Null when {@code data} is a valid {@code lip.toml}, else why not (as lip words it). */
    public static String checkPackageFile(byte[] data) {
        try {
            Manifest.parseToml(data);
            return null;
        } catch (PackageException e) {
            return e.getMessage();
        }
    }

    /** What a package archive says about itself, read without installing it. */
    public static final class PackageInfo {
        public final String id, version, name, description;
        /** Whether the archive has an entry of the default variant for (client, platform). */
        public final boolean hasEntry;
        /** Whether that entry has the virtual dependency "@modpack". */
        public final boolean modpack;
        /** The dependencies of that entry ("id" or "id#variant" to range), without virtual ones. */
        public final Map<String, String> deps;

        PackageInfo(Manifest m, Manifest.Entry e) {
            id = m.id;
            version = m.version;
            com.google.gson.JsonObject info = m.json.has("info") && m.json.get("info").isJsonObject() ? m.json.getAsJsonObject("info") : null;
            name = info != null && info.has("name") ? info.get("name").getAsString() : null;
            description = info != null && info.has("description") ? info.get("description").getAsString() : null;
            hasEntry = e != null;
            modpack = e != null && e.modpack;
            deps = Collections.unmodifiableMap(e == null ? Collections.<String, String>emptyMap() : new LinkedHashMap<>(e.deps));
        }
    }

    /**
     * Reads the package file of a ZIP archive or directory {@code archive} (lip.toml or tooth.json) and its entry of
     * the default variant for (client, {@code platform}); an archive that is not a package is {@code INVALID_PACKAGE}.
     */
    public static PackageInfo readPackage(File archive, String platform) throws PackageException {
        try (Archive a = Archive.local(archive)) {
            Manifest m;
            try {
                m = Manifest.read(a.read(Manifest.FILE), a.read(ToothCompat.FILE), SIDE, platform, null);
            } catch (IOException e) {
                throw new PackageException(PackageException.Kind.INVALID_PACKAGE, null, "Cannot read " + archive + ": " + e.getMessage(), e);
            }
            return new PackageInfo(m, m.entry("", SIDE, platform));
        }
    }

    /** What an operation did. */
    public static final class Plan {
        public final List<Installed> install = new ArrayList<>(), uninstall = new ArrayList<>();
        public final List<String> markExplicit = new ArrayList<>(), unmarkExplicit = new ArrayList<>();

        public boolean isEmpty() {
            return install.isEmpty() && uninstall.isEmpty() && markExplicit.isEmpty() && unmarkExplicit.isEmpty();
        }
    }

    private Plan run(Op op, List<String> args, boolean ignoreScripts, Cancel cancel, Listener listener) throws PackageException {
        cancel.check();
        String proxy = config.githubProxy();
        Http http = new Http(client, config.cacheDir(), proxy != null ? proxy : defaultGithubProxy, cancel, listener);
        try (Journal journal = Journal.lock(root, Journal.outsideRoots(layout))) {
            if (Journal.exists(root)) journal.recover(listener);
            StateFile old = load(new Git(http));
            boolean migrated = old != null && !new File(root, StateFile.PATH).exists();
            if (old == null) old = new StateFile(SIDE, devicePlatform, Collections.<StateFile.Pkg>emptyList());
            if (!old.side.equals(SIDE)) {
                throw new PackageException(PackageException.Kind.ENV_MISMATCH, null, "The state file " + StateFile.PATH
                        + " records the side \"" + old.side + "\" in its \"side\" field, but LeviLauncher manages client"
                        + " workspaces only (\"" + SIDE + "\"). Server workspaces are managed by lip.");
            }
            try (Resolver r = new Resolver(SIDE, old.platform, http, gameVersion)) {
                r.curseForge = curseForge;
                Set<String> localUpdates = new HashSet<>();
                List<Resolver.Member> members = solve(op, args, old, r, localUpdates);
                Map<String, StateFile.Pkg> byKey = new HashMap<>();
                for (StateFile.Pkg p : old.packages) byKey.put(Resolver.key(p.identity()), p);
                Set<String> kept = new HashSet<>();
                Set<String> restoring = new HashSet<>();
                List<Resolver.Member> added = new ArrayList<>();
                Plan plan = new Plan();
                for (Resolver.Member m : members) {
                    String key = Resolver.key(m.candidate.identity);
                    StateFile.Pkg o = byKey.get(key);
                    if (o == null || !m.candidate.sameAs(o)) {
                        added.add(m);
                        continue;
                    }
                    kept.add(key);
                    if (localUpdates.contains(key) && standaloneBedrockContent(m.candidate)) {
                        added.add(m);
                        restoring.add(key);
                    }
                    if (m.explicit && !o.explicit) plan.markExplicit.add(o.identity());
                    if (!m.explicit && o.explicit) plan.unmarkExplicit.add(o.identity());
                }
                List<StateFile.Pkg> removed = new ArrayList<>();
                for (StateFile.Pkg p : old.packages) if (!kept.contains(Resolver.key(p.identity()))) removed.add(0, p);
                listener.log(Listener.Level.INFO, "Uninstalling " + removed.size() + ", installing " + added.size() + " packages");
                Map<String, List<String>> files = steps(new Workspace(root, old.packages, null, false, cancel, listener, layout), r, removed, added, restoring);
                cancel.check();
                HookAnswer hooks = confirmHooks(ignoreScripts, r, removed, added, byKey, listener);
                cancel.check();
                if (!removed.isEmpty() || !added.isEmpty()) {
                    journal.begin();
                    try {
                        Workspace w = new Workspace(root, old.packages, journal, !ignoreScripts, cancel, listener, layout);
                        w.skipHooks(hooks.skipInstall, hooks.skipUninstall);
                        files = steps(w, r, removed, added, restoring);
                        journal.commit(newState(old, members, byKey, files, plan, hooks).toJson());
                    } catch (PackageException | RuntimeException e) {
                        try {
                            journal.undo();
                        } catch (PackageException u) {
                            e.addSuppressed(u);
                        }
                        throw e;
                    }
                } else {
                    try {
                        TextFormats.writeAtomically(new File(root, StateFile.PATH), newState(old, members, byKey, files, plan, hooks).toJson());
                    } catch (IOException e) {
                        throw Journal.io("Cannot write the state file", e);
                    }
                }
                for (StateFile.Pkg p : removed) plan.uninstall.add(new Installed(p, old.side, old.platform));
                if (migrated) new File(root, TOOTH_LOCK).delete();
                return plan;
            }
        }
    }

    private static boolean standaloneBedrockContent(Resolver.Candidate c) {
        Manifest.Entry entry = c.entry;
        if (c.source.kind != Source.Kind.LOCAL || entry.modpack || !entry.deps.isEmpty() || entry.assets.size() != 1
                || Hooks.hasCommands(entry)) return false;
        Manifest.Asset asset = entry.assets.get(0);
        return asset.bedrock() && ("content." + asset.type).equals(asset.src)
                && Resolver.key(c.manifest.id).startsWith(Resolver.INTERNAL + asset.type + "/");
    }

    /** The steps of an operation (design 1.5): uninstalls in reverse installation order, then installs in order. */
    private static Map<String, List<String>> steps(Workspace w, Resolver r, List<StateFile.Pkg> removed,
                                                   List<Resolver.Member> added, Set<String> restoring) throws PackageException {
        if (!removed.isEmpty() || !added.isEmpty()) w.prepareMods(); // only an operation that changes the workspace (workspace 2)
        for (StateFile.Pkg p : removed) w.uninstall(p, r.installed(p).entry);
        Map<String, List<String>> files = new HashMap<>();
        for (Resolver.Member m : added) {
            String key = Resolver.key(m.candidate.identity);
            files.put(key, w.install(r, m.candidate, restoring.contains(key)));
        }
        for (StateFile.Pkg p : removed) w.removeDisabledManifests(p, r.installed(p).entry);
        w.activatePacks();
        return files;
    }

    /** The packages whose hook commands the user did not let run, by key (lip-workspace(7), "Confirming hook commands"). */
    private static final class HookAnswer {
        /** Whether the operation may run hooks (it does not ignore scripts). */
        final boolean mayRun;
        final Set<String> skipInstall = new HashSet<>(), skipUninstall = new HashSet<>();

        HookAnswer(boolean mayRun) {
            this.mayRun = mayRun;
        }
    }

    /**
     * Asks the listener, once, whether to run the hook commands of the packages that need a confirmation: those the
     * operation installs whose hooks have a command, and those it uninstalls that would run an uninstall hook command,
     * unless the state file records their hooks hash as confirmed for the package of the same identity.
     */
    private static HookAnswer confirmHooks(boolean ignoreScripts, Resolver r, List<StateFile.Pkg> removed,
                                           List<Resolver.Member> added, Map<String, StateFile.Pkg> byKey,
                                           Listener listener) throws PackageException {
        HookAnswer a = new HookAnswer(!ignoreScripts);
        if (ignoreScripts) return a;
        List<Hooks.Request> asks = new ArrayList<>();
        Set<String> install = new HashSet<>(), uninstall = new HashSet<>();
        for (StateFile.Pkg p : removed) {
            Manifest.Entry e = r.installed(p).entry;
            if (Hooks.hasUninstallCommands(e) && !Hooks.hash(e).equals(p.hooksConfirmed)) {
                asks.add(new Hooks.Request(p.identity(), true, e));
                uninstall.add(Resolver.key(p.identity()));
            }
        }
        for (Resolver.Member m : added) {
            Manifest.Entry e = m.candidate.entry;
            String key = Resolver.key(m.candidate.identity);
            StateFile.Pkg o = byKey.get(key);
            if (Hooks.hasCommands(e) && (o == null || !Hooks.hash(e).equals(o.hooksConfirmed))) {
                asks.add(new Hooks.Request(m.candidate.identity, false, e));
                install.add(key);
            }
        }
        if (asks.isEmpty()) return a;
        StringBuilder text = new StringBuilder("These packages have hook commands that need your confirmation:");
        for (Hooks.Request q : asks) {
            text.append("\n  ").append(q.identity).append(q.uninstall ? " (uninstalling)" : "");
            for (String c : q.commands()) text.append("\n    ").append(c);
        }
        listener.log(Listener.Level.INFO, text.toString());
        if (listener.confirmHooks(Collections.unmodifiableList(asks))) {
            listener.log(Listener.Level.INFO, "Running the hook commands");
        } else {
            listener.log(Listener.Level.WARN, "Skipping the hook commands that were not confirmed");
            a.skipInstall.addAll(install);
            a.skipUninstall.addAll(uninstall);
        }
        return a;
    }

    private static StateFile newState(StateFile old, List<Resolver.Member> members, Map<String, StateFile.Pkg> byKey,
                                      Map<String, List<String>> files, Plan plan, HookAnswer hooks) throws PackageException {
        List<StateFile.Pkg> pkgs = new ArrayList<>();
        for (Resolver.Member m : members) {
            Resolver.Candidate c = m.candidate;
            String key = Resolver.key(c.identity);
            List<String> f = files.get(key);
            StateFile.Pkg o = byKey.get(key);
            String recorded = o == null ? null : o.hooksConfirmed;
            // An installed package records its hooks hash when its commands could run; every other keeps what was recorded.
            String confirmed = f != null && Hooks.hasCommands(c.entry) && hooks.mayRun && !hooks.skipInstall.contains(key)
                    ? Hooks.hash(c.entry) : recorded;
            StateFile.Pkg p = f == null ? new StateFile.Pkg(o.manifest, o.variant, m.explicit, c.source.toString(), o.commit, o.files, recorded)
                    : new StateFile.Pkg(c.manifest, c.source.variant, m.explicit, c.source.toString(), c.commit, f, confirmed);
            pkgs.add(p);
            if (f != null) plan.install.add(new Installed(p, old.side, old.platform));
        }
        return new StateFile(old.side, old.platform, pkgs);
    }

    /**
     * The packages that satisfy the requests of the operation (cli 5.1-5.3), in installation order. An argument
     * names the installed package of its identity (for a URL or local path: of its first candidate).
     */
    private static List<Resolver.Member> solve(Op op, List<String> args, StateFile old, Resolver r,
                                               Set<String> localUpdates) throws PackageException {
        List<Resolver.Request> requests = new ArrayList<>();
        Set<String> targets = new HashSet<>();
        for (String a : args) {
            Source s = op == Op.UNINSTALL ? null : Source.parse(a);
            if (s != null && s.kind == Source.Kind.REPO && ClientGame.is(s.location)) {
                throw new PackageException(PackageException.Kind.NO_PACKAGE_FOUND, a, a + " is the client game, which the"
                        + " launcher sets up for the instance; it is no package to install");
            }
            String identity = s == null ? a : s.kind == Source.Kind.REPO ? s.identity(s.location) : first(r.resolve(s, null, op == Op.UPDATE));
            StateFile.Pkg p = find(old, identity);
            if (p == null && op != Op.INSTALL) throw new PackageException(PackageException.Kind.NOT_INSTALLED, a, a + " is not installed");
            if (op == Op.UNINSTALL && !p.explicit) throw new PackageException(PackageException.Kind.NOT_EXPLICIT, a, a + " is not explicitly installed");
            if (op == Op.INSTALL && p != null && p.explicit) {
                throw new PackageException(PackageException.Kind.ALREADY_EXPLICITLY_INSTALLED, a, p.identity() + " is already explicitly installed");
            }
            String key = Resolver.key(identity);
            if (!targets.add(key) && s != null) {
                throw new PackageException(PackageException.Kind.INVALID_ARGUMENT, a, "Two package arguments request " + identity);
            }
            if (op == Op.UPDATE && s.kind == Source.Kind.LOCAL) localUpdates.add(key);
            if (s != null) requests.add(new Resolver.Request(s, null, true, op == Op.UPDATE, op == Op.INSTALL, null));
        }
        for (StateFile.Pkg p : old.packages) {
            if (!p.explicit || targets.contains(Resolver.key(p.identity()))) continue;
            Source s = Source.parse(p.ref);
            boolean update = op == Op.UPDATE && args.isEmpty() && (s.kind != Source.Kind.LOCAL || new File(s.location).exists());
            Resolver.Request request = new Resolver.Request(s, null, true, update, !update, null);
            request.replaceable = op == Op.INSTALL && Resolver.key(p.manifest.id).startsWith(Resolver.INTERNAL);
            requests.add(request);
        }
        List<Resolver.Candidate> installed = new ArrayList<>();
        for (StateFile.Pkg p : old.packages) installed.add(r.installed(p));
        return r.solve(requests, installed);
    }

    private static String first(Resolver.Candidates cs) throws PackageException {
        Resolver.Candidate c = cs.get(0);
        if (c == null) throw cs.none();
        return c.identity;
    }

    private static StateFile.Pkg find(StateFile s, String identity) {
        for (StateFile.Pkg p : s.packages) if (Resolver.key(p.identity()).equals(Resolver.key(identity))) return p;
        return null;
    }

    /**
     * The state file; without one, the state compatibility 3 derives from a tooth_lock.json (commits through
     * {@code git}, none when null); null when neither exists.
     */
    private StateFile load(Git git) throws PackageException {
        File state = new File(root, StateFile.PATH), lock = new File(root, TOOTH_LOCK);
        try {
            if (state.exists()) return StateFile.parse(Files.readAllBytes(state.toPath()));
            return lock.isFile() ? migrate(Files.readAllBytes(lock.toPath()), git) : null;
        } catch (IOException e) {
            throw Journal.io("Cannot read the state of the workspace", e);
        }
    }

    /** compatibility 3: the state file of a tooth_lock.json for (client, device platform); null when it is not one. */
    private StateFile migrate(byte[] data, Git git) throws PackageException {
        List<JsonObject> members = new ArrayList<>();
        try {
            JsonObject o = TextFormats.parseJson(data).getAsJsonObject();
            if (!Manifest.isNumber(o.get("format_version"), 3) || Manifest.array(o, "packages") == null) return null;
            for (JsonElement e : Manifest.array(o, "packages")) {
                JsonObject m = e.getAsJsonObject(); // members of other types throw: not a tooth_lock.json of compat 3
                Manifest.string(m, "variant", true);
                if (Manifest.object(m, "manifest") == null || Manifest.strings(m, "files") == null
                        || !m.get("locked").getAsJsonPrimitive().isBoolean()) return null;
                members.add(m);
            }
        } catch (RuntimeException e) {
            return null;
        }
        Map<String, StateFile.Pkg> pkgs = new LinkedHashMap<>();
        Map<String, List<String>> edges = new HashMap<>();
        Map<String, List<Git.Ref>> refs = new HashMap<>();
        for (JsonObject m : members) {
            Manifest manifest;
            String variant = m.get("variant").getAsString();
            try {
                manifest = Manifest.read(null, m.get("manifest").toString().getBytes(StandardCharsets.UTF_8), SIDE, devicePlatform, null);
            } catch (PackageException e) {
                continue;
            }
            Manifest.Entry entry = manifest.entry(variant, SIDE, devicePlatform);
            if (entry == null) continue;
            String ref = variant.isEmpty() ? manifest.id : manifest.id + "#" + variant, commit = null;
            if (git != null) {
                if (!refs.containsKey(Resolver.key(manifest.id))) refs.put(Resolver.key(manifest.id), git.lsRefs(manifest.id));
                for (Git.Ref t : refs.get(Resolver.key(manifest.id))) if (t.name.equals("refs/tags/v" + manifest.version)) commit = t.commit;
                if (commit == null) {
                    throw new PackageException(PackageException.Kind.NO_PACKAGE_FOUND, ref,
                            "The tag v" + manifest.version + " of " + manifest.id + " (from " + TOOTH_LOCK + ") is not found");
                }
            }
            List<String> files = new ArrayList<>();
            Path base = root.getAbsoluteFile().toPath().normalize();
            for (String f : Manifest.strings(m, "files")) {
                Path p = (new File(f).isAbsolute() ? new File(f).toPath() : base.resolve(f)).normalize();
                if (p.startsWith(base) && !p.equals(base)) files.add(base.relativize(p).toString().replace(File.separatorChar, '/'));
            }
            StateFile.Pkg pkg = new StateFile.Pkg(manifest, variant, m.get("locked").getAsBoolean(), ref, commit, files);
            pkgs.put(Resolver.key(pkg.identity()), pkg);
            edges.put(Resolver.key(pkg.identity()), new ArrayList<>(entry.deps.keySet()));
        }
        for (List<String> to : edges.values()) {
            to.replaceAll(Resolver::key);
            to.retainAll(pkgs.keySet());
        }
        List<StateFile.Pkg> ordered = new ArrayList<>();
        for (String id : Resolver.order(new ArrayList<>(pkgs.keySet()), edges)) ordered.add(pkgs.get(id));
        return new StateFile(SIDE, devicePlatform, ordered);
    }

    /** The state of a workspace (workspace 7.1). */
    public static final class State {
        public final String side, platform;
        /** In installation order. */
        public final List<Installed> packages;

        State(StateFile s) {
            side = s.side;
            platform = s.platform;
            List<Installed> list = new ArrayList<>();
            for (StateFile.Pkg p : s.packages) list.add(new Installed(p, s.side, s.platform));
            packages = Collections.unmodifiableList(list);
        }
    }

    /** One installed package. */
    public static final class Installed {
        public final String identity, id, variant, version, source, commit;
        public final boolean explicit;
        /** Whether its source is a remote repository (a GitHub id, curseforge.com/*, LeviLamina), not a file or URL. */
        public final boolean remote;
        public final List<String> files;
        public final JsonObject manifest;
        private final Map<String, String> deps;

        Installed(StateFile.Pkg p, String side, String platform) {
            identity = p.identity();
            id = p.manifest.id;
            variant = p.variant;
            version = p.manifest.version;
            source = p.ref;
            commit = p.commit;
            explicit = p.explicit;
            boolean repo;
            try {
                repo = Source.parse(p.ref).kind == Source.Kind.REPO;
            } catch (PackageException e) {
                repo = false;
            }
            remote = repo;
            files = p.files;
            manifest = p.manifest.json;
            Manifest.Entry e = p.manifest.entry(p.variant, side, platform);
            deps = Collections.unmodifiableMap(e == null ? Collections.<String, String>emptyMap() : e.deps);
        }

        /** The dependencies of its entry ("id" or "id#variant" to range). */
        public Map<String, String> deps() {
            return deps;
        }

        /** The mod name, from the {@code mods/<name>/manifest.json} it owns; or null. */
        public String modName() {
            return Resolver.modName(files);
        }
    }
}
