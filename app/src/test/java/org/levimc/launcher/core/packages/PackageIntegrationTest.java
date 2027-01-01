package org.levimc.launcher.core.packages;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.levimc.launcher.core.versions.GameVersion;
import org.levimc.launcher.settings.FeatureSettings;
import org.levimc.lip.Cancel;
import org.levimc.lip.Config;
import org.levimc.lip.Environment;
import org.levimc.lip.Host;
import org.levimc.lip.Profile;

import java.io.File;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.ServerSocket;
import java.net.SocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;
import java.util.concurrent.CopyOnWriteArrayList;

/** The launcher policy over the real engine with local packages (no network). */
public class PackageIntegrationTest {
    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();
    private final FeatureSettings settings = new FeatureSettings();
    private PackageService service;
    private GameVersion instance;
    private File dir;

    @Before
    public void setUp() throws Exception {
        service = new PackageService(null, settings, tmp.newFolder("files"), tmp.newFolder("cache"));
        PackageService.set(service);
        dir = tmp.newFolder("instance");
        instance = new GameVersion("instance", "Instance", "1.21.50.07", dir, false, "", "arm64-v8a");
    }

    /** A local directory package: lip.toml placing mods/&lt;mod&gt;/ from its own files. */
    private String pkg(String name, String id, String version, String mod) throws Exception {
        File d = new File(tmp.getRoot(), name);
        write(new File(d, "lip.toml"), "format = 4\nid = \"" + id + "\"\nversion = \"" + version + "\"\n"
                + "[[variants.\"\"]]\nside = \"client\"\nplatform = \"" + PackageService.rid() + "\"\n"
                + "assets = [{ type = \"self\", place = [{ src = \"mod/\", dest = \"mods/" + mod + "/\" }] }]\n");
        write(new File(d, "mod/lib" + mod + ".so"), version);
        return d.getPath();
    }

    private static void write(File f, String text) throws Exception {
        f.getParentFile().mkdirs();
        Files.write(f.toPath(), text.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    public void installUpdateAndUninstallALocalPackage() throws Exception {
        String src = pkg("p1", "example.com/a/cool", "1.0.0", "CoolMod");
        assertEquals("", service.installSource(new Cancel(), Listener.NONE, instance, src));
        assertTrue(new File(dir, "mods/CoolMod/libCoolMod.so").isFile());

        InstalledPackages ws = InstalledPackages.read(dir);
        InstalledPackages.Pkg owner = ws.ownerOf("coolmod");
        assertNotNull(owner);
        assertEquals("example.com/a/cool", owner.id);
        assertTrue(owner.explicit);
        assertTrue(owner.isLocal());
        assertTrue(ws.ownsFile("mods/CoolMod/libCoolMod.so"));
        assertEquals(Arrays.asList("CoolMod", "loose"), InstalledPackages.order(Arrays.asList("CoolMod", "loose"), ws));

        // Installing it again (a newer copy) is an update of the explicitly installed package.
        pkg("p1", "example.com/a/cool", "1.1.0", "CoolMod");
        assertEquals("", service.installSource(new Cancel(), Listener.NONE, instance, src));
        assertEquals("1.1.0", InstalledPackages.read(dir).byId("example.com/a/cool").version);

        assertEquals("", service.uninstallById(new Cancel(), Listener.NONE, instance, owner.id, owner.identity));
        assertFalse(new File(dir, "mods/CoolMod").exists());
        assertTrue(InstalledPackages.read(dir).isEmpty());
    }

    @Test
    public void failuresBecomeCodes() throws Exception {
        Cancel cancelled = new Cancel();
        cancelled.cancel();
        String src = pkg("p2", "example.com/a/two", "1.0.0", "Two");
        assertEquals(PackageService.ERR_PKG_TASK_CANCELLED, service.installSource(cancelled, Listener.NONE, instance, src));
        assertEquals(PackageService.ERR_PACKAGE_INSTALL_FAILED,
                service.installSource(new Cancel(), Listener.NONE, instance, new File(tmp.getRoot(), "missing").getPath()));
        assertEquals(PackageService.ERR_PACKAGE_INVALID_IDENTIFIER, service.installPackage(new Cancel(), Listener.NONE, instance, "not an id", "1.0.0"));
        assertEquals(PackageService.ERR_PACKAGE_VERSION_REQUIRED, service.installPackage(new Cancel(), Listener.NONE, instance, "a/b", " "));
        assertEquals(PackageService.ERR_TARGET_NOT_FOUND, service.installSource(new Cancel(), Listener.NONE,
                new GameVersion("gone", "Gone", "1.0", new File(tmp.getRoot(), "gone"), false, "", ""), src));

        // A state file of another device is refused before any change.
        WorkspaceFixture.write(dir, "win-x64");
        assertEquals(PackageService.ERR_PKG_WORKSPACE_ENV_MISMATCH, service.installSource(new Cancel(), Listener.NONE, instance, src));
        assertEquals(PackageService.ERR_PKG_WORKSPACE_ENV_MISMATCH, service.installState(instance, "a/b").error);
    }

    @Test
    public void workspaceLockGuardsOperations() throws Exception {
        PackageService.Held held = service.tryLock(dir);
        assertNotNull(held);
        assertTrue(service.isBusy(dir));
        assertNull(service.tryLock(dir));
        // Waiting for the lock ends with the task's timeout.
        Cancel c = new Cancel().withTimeout(200);
        assertEquals(PackageService.ERR_PKG_TASK_CANCELLED, service.installSource(c, Listener.NONE, instance, pkg("p3", "example.com/a/x", "1.0.0", "X")));
        held.close();
        assertFalse(service.isBusy(dir));
    }

    @Test
    public void installStatesOfCatalogueIdentifiers() throws Exception {
        WorkspaceFixture.writeSample(dir);
        CatalogModels.InstallState ll = service.installState(instance, "LiteLDev/LeviLamina");
        assertTrue(ll.installed);
        assertFalse(ll.explicit);
        assertEquals("1.2.0", ll.installedVersion);
        assertEquals(PackageService.ERR_PACKAGE_INVALID_IDENTIFIER, service.installState(instance, "x").error);
        assertFalse(service.installState(instance, "a/none").installed);
    }

    @Test
    public void catalogueIdentifiers() {
        PackageService.Request r = PackageService.Request.parse("https://github.com/LiteLDev/LHolo/");
        assertEquals("LiteLDev/LHolo", r.identifier);
        assertEquals("github.com/LiteLDev/LHolo#client", r.requestRef);
        assertEquals("github.com/LiteLDev/LHolo", r.fallbackRef);
        r = PackageService.Request.parse("github.com/a/b#");
        assertEquals("github.com/a/b", r.requestRef);
        assertEquals("", r.fallbackRef);
        // a variant of the catalogue asks for the legacy client variant first (where a tooth.json keeps the client
        // build), then for itself; one named as a legacy client variant is asked for as it is
        r = PackageService.Request.parse("a/b#lua@1.0.0");
        assertEquals("a/b#lua", r.identifier);
        assertEquals("lua", r.variant);
        assertEquals("github.com/a/b#client_lua", r.requestRef);
        assertEquals("github.com/a/b#lua", r.fallbackRef);
        r = PackageService.Request.parse("a/b#client_lua");
        assertEquals("github.com/a/b#client_lua", r.requestRef);
        assertEquals("", r.fallbackRef);
        assertNull(PackageService.Request.parse("gitee.com/a/b/c"));
        assertEquals("LiteLDev/LHolo", PackageService.frontendIdentifier("github.com/LiteLDev/LHolo", "client"));
        assertEquals("LiteLDev/LSE#lua", PackageService.frontendIdentifier("github.com/LiteLDev/LSE", "client_lua"));
        assertNull(PackageService.frontendIdentifier("example.com/a/b", ""));
    }

    @Test
    public void mirrorAndProxySettings() {
        assertTrue(PackageService.mirrorEnabled(PackageService.MirrorMode.AUTO, Locale.US, "Asia/Shanghai"));
        assertTrue(PackageService.mirrorEnabled(PackageService.MirrorMode.AUTO, Locale.SIMPLIFIED_CHINESE, "UTC"));
        assertFalse(PackageService.mirrorEnabled(PackageService.MirrorMode.AUTO, Locale.US, "UTC"));
        assertTrue(PackageService.mirrorEnabled(PackageService.MirrorMode.ON, Locale.US, "UTC"));
        assertEquals(PackageService.ERR_PKG_INVALID_GITHUB_PROXY, service.setGithubProxy("ftp://x"));
        assertEquals("", service.setGithubProxy("https://proxy.example/"));
        assertEquals("https://proxy.example", service.configuredGithubProxy());
        assertEquals("https://proxy.example/https://github.com/LiteLDev/x", PackageService.githubProxied(service.effectiveGithubProxy(), "https://github.com/LiteLDev/x"));
        assertEquals("", service.setGithubProxy(""));
        assertNull(service.configuredGithubProxy());
    }

    @Test
    public void fullUrlGithubProxiesAreCompleted() throws Exception {
        assertEquals("https://gh-proxy.org/https://github.com", PackageService.DEFAULT_GITHUB_PROXY);
        assertEquals(PackageService.DEFAULT_GITHUB_PROXY, PackageService.completeGithubProxy("https://gh-proxy.org"));
        assertEquals("https://cdn.gh-proxy.org/https://github.com", PackageService.completeGithubProxy("https://cdn.gh-proxy.org/"));
        assertEquals("https://GHPROXY.vip/https://github.com", PackageService.completeGithubProxy("https://GHPROXY.vip"));
        assertEquals(PackageService.DEFAULT_GITHUB_PROXY, PackageService.completeGithubProxy(PackageService.DEFAULT_GITHUB_PROXY));
        assertEquals("https://proxy.example", PackageService.completeGithubProxy("https://proxy.example"));
        assertEquals("https://gh-proxy.org/x", PackageService.completeGithubProxy("https://gh-proxy.org/x"));
        assertEquals("https://gh-proxy.org?k=v", PackageService.completeGithubProxy("https://gh-proxy.org?k=v"));
        assertEquals("https://notgh-proxy.org", PackageService.completeGithubProxy("https://notgh-proxy.org"));
        assertNull(PackageService.completeGithubProxy(null));

        // Saving completes a bare full-URL proxy, and the engine's rewrite then reaches GitHub through it.
        assertEquals("", service.setGithubProxy("https://gh-proxy.org/"));
        assertEquals(PackageService.DEFAULT_GITHUB_PROXY, service.configuredGithubProxy());
        assertEquals("https://gh-proxy.org/https://github.com/LiteLDev/x",
                PackageService.githubProxied(service.effectiveGithubProxy(), "https://github.com/LiteLDev/x"));
    }

    @Test
    public void theProxyOfConfigTomlIsImportedOnce() throws Exception {
        File toml = new File(service.dataDir(), "config/config.toml");
        service.importConfigToml();
        assertNull(service.configuredGithubProxy());

        // A bare proxy saved by an earlier version is completed.
        write(toml, "format = 4\ngithub_proxy = \"https://ghproxy.vip\"\n");
        service.importConfigToml();
        assertEquals("https://ghproxy.vip/https://github.com", service.configuredGithubProxy());
        assertFalse(toml.getParentFile().exists());

        // The launcher's own setting wins.
        write(toml, "github_proxy = \"https://old.example\"\n");
        service.importConfigToml();
        assertEquals("https://ghproxy.vip/https://github.com", service.configuredGithubProxy());
        assertFalse(toml.exists());

        // An empty or invalid proxy is none.
        assertEquals("", service.setGithubProxy(""));
        for (String value : new String[]{"", "ftp://x"}) {
            write(toml, "github_proxy = \"" + value + "\"\n");
            service.importConfigToml();
            assertNull(service.configuredGithubProxy());
            assertFalse(toml.exists());
        }

        // A file that cannot be read stays.
        write(toml, "github_proxy = ");
        service.importConfigToml();
        assertNull(service.configuredGithubProxy());
        assertTrue(toml.isFile());
    }

    @Test
    public void withMirrorsOffAndNoProxyThereIsNone() {
        PackageService.setMirrorMode(PackageService.MirrorMode.OFF);
        assertEquals("", service.effectiveGithubProxy());
        assertNull(PackageService.githubProxied(service.effectiveGithubProxy(), "https://github.com/LiteLDev/x"));
        PackageService.setMirrorMode(PackageService.MirrorMode.ON);
        assertEquals(PackageService.DEFAULT_GITHUB_PROXY, service.effectiveGithubProxy());
    }

    @Test
    public void hooksRunOnlyWhenTheSettingAllowsThem() throws Exception {
        File d = new File(tmp.getRoot(), "hooked");
        write(new File(d, "lip.toml"), "format = 4\nid = \"example.com/a/hooked\"\nversion = \"1.0.0\"\n"
                + "[[variants.\"\"]]\nside = \"client\"\nplatform = \"" + PackageService.rid() + "\"\n"
                + "hooks = { post_install = [\"exit 1\"] }\n"
                + "assets = [{ type = \"self\", place = [{ src = \"data\", dest = \"data\" }] }]\n");
        write(new File(d, "data"), "x");
        // The hook command fails, so the installation fails exactly when it runs.
        assertFalse(service.installSource(new Cancel(), Listener.NONE, instance, d.getPath()).isEmpty());
        assertFalse(new File(dir, "data").exists());
        settings.setPkgRunScripts(false);
        assertEquals("", service.installSource(new Cancel(), Listener.NONE, instance, d.getPath()));
        assertTrue(new File(dir, "data").isFile());
    }

    private Config config() {
        return service.host(dir, Listener.NONE).config();
    }

    @Test
    public void theSettingsBecomeTheConfigOfTheHost() {
        // No proxy set: the mirror mode decides, and "" is GitHub itself.
        PackageService.setMirrorMode(PackageService.MirrorMode.OFF);
        assertEquals(new Config("", false), config());
        PackageService.setMirrorMode(PackageService.MirrorMode.ON);
        assertEquals(new Config("https://gh-proxy.org/https://github.com", false), config());

        // A proxy that is set wins over the mirror mode, as does a stored empty one.
        assertEquals("", service.setGithubProxy("https://proxy.example/"));
        assertEquals("https://proxy.example", config().githubProxy());
        settings.setPkgGithubProxy("");
        assertEquals("", config().githubProxy());
        assertEquals("", service.setGithubProxy(""));
        assertEquals(PackageService.DEFAULT_GITHUB_PROXY, config().githubProxy());

        settings.setPkgRunScripts(false);
        assertEquals(new Config(PackageService.DEFAULT_GITHUB_PROXY, true), config());
        settings.setPkgRunScripts(true);
        assertFalse(config().ignoreScripts());
    }

    @Test
    public void withoutASettingTheMirrorFollowsTheRegion() {
        Locale locale = Locale.getDefault();
        TimeZone zone = TimeZone.getDefault();
        try {
            Locale.setDefault(Locale.US);
            TimeZone.setDefault(TimeZone.getTimeZone("UTC"));
            assertEquals("", config().githubProxy());
            TimeZone.setDefault(TimeZone.getTimeZone("Asia/Shanghai"));
            assertEquals(PackageService.DEFAULT_GITHUB_PROXY, config().githubProxy());
            TimeZone.setDefault(TimeZone.getTimeZone("UTC"));
            Locale.setDefault(Locale.SIMPLIFIED_CHINESE);
            assertEquals(PackageService.DEFAULT_GITHUB_PROXY, config().githubProxy());
            PackageService.setMirrorMode(PackageService.MirrorMode.OFF);
            assertEquals("", config().githubProxy());
        } finally {
            Locale.setDefault(locale);
            TimeZone.setDefault(zone);
        }
    }

    @Test
    public void theHostDescribesTheLauncherAndItsInstances() {
        Host host = service.host(dir, Listener.NONE);
        assertEquals(new Profile("client", PackageService.rid(), true, Collections.singletonList("mods"), false), host.profile());
        assertEquals(new Environment("LeviLauncher", "LeviLauncher-Android", service.cacheDir(), service.http()), host.environment());
    }

    @Test
    public void aStoredProxyThatIsNotValidIsNotUsed() throws Exception {
        String src = pkg("p4", "example.com/a/four", "1.0.0", "Four");
        List<String> warnings = new ArrayList<>();
        Listener listener = new Listener() {
            @Override
            public void log(Level level, String message) {
                if (level == Level.WARN) warnings.add(message);
            }

            @Override
            public void progress(String id, Stage stage, String pkg, long current, long total, boolean bytes) {
            }
        };
        for (String proxy : new String[]{"socks5://user:secret@127.0.0.1:1080", "example.com/mirror"}) {
            settings.setPkgGithubProxy(proxy);
            warnings.clear();
            assertNull(service.configuredGithubProxy());
            PackageService.setMirrorMode(PackageService.MirrorMode.OFF);
            assertEquals("", config().githubProxy());
            PackageService.setMirrorMode(PackageService.MirrorMode.ON);
            assertEquals(PackageService.DEFAULT_GITHUB_PROXY, config().githubProxy());
            assertEquals("", service.installSource(new Cancel(), listener, instance, src));
            assertFalse(warnings.isEmpty());
            for (String warning : warnings) {
                assertTrue(warning, warning.contains("GitHub proxy"));
                assertFalse(warning, warning.contains("secret"));
            }
        }
        assertEquals("", service.setGithubProxy("https://proxy.example"));
        warnings.clear();
        assertEquals("", service.installSource(new Cancel(), listener, instance, src));
        assertTrue(warnings.toString(), warnings.isEmpty());
    }

    /** The requests of an operation go through the mirror of the settings and the HTTP proxy of the system. */
    @Test
    public void requestsUseTheMirrorAndTheProxyOfTheSystem() throws Exception {
        int closed;
        try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            closed = socket.getLocalPort();
        }
        List<String> hosts = new CopyOnWriteArrayList<>();
        ProxySelector system = ProxySelector.getDefault();
        ProxySelector.setDefault(new ProxySelector() {
            @Override
            public List<Proxy> select(URI uri) {
                if (!"socket".equals(uri.getScheme())) hosts.add(uri.getHost());
                return Collections.singletonList(new Proxy(Proxy.Type.HTTP,
                        new InetSocketAddress(InetAddress.getLoopbackAddress(), closed)));
            }

            @Override
            public void connectFailed(URI uri, SocketAddress address, IOException e) {
            }
        });
        try {
            PackageService.setMirrorMode(PackageService.MirrorMode.ON);
            assertFalse(service.installPackage(new Cancel(), Listener.NONE, instance, "a/b", "1.0.0").isEmpty());
            assertEquals("gh-proxy.org", hosts.get(0));
            hosts.clear();
            PackageService.setMirrorMode(PackageService.MirrorMode.OFF);
            assertFalse(service.installPackage(new Cancel(), Listener.NONE, instance, "a/c", "1.0.0").isEmpty());
            assertEquals(Collections.singleton("github.com"), new HashSet<>(hosts));
        } finally {
            ProxySelector.setDefault(system);
        }
    }
}
