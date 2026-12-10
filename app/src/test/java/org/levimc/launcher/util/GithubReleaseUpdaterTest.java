package org.levimc.launcher.util;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonParser;

import org.junit.Test;

import java.util.List;

public class GithubReleaseUpdaterTest {
    private static JsonArray releases() {
        return JsonParser.parseString("["
                + "{\"tag_name\":\"v1.3.0-beta.1\",\"prerelease\":true,\"assets\":[{\"name\":\"a.apk\",\"browser_download_url\":\"https://github.com/x/b.apk\"}]},"
                + "{\"tag_name\":\"v1.2.1\",\"prerelease\":false,\"assets\":[{\"name\":\"notes.txt\",\"browser_download_url\":\"https://github.com/x/n\"}]},"
                + "{\"tag_name\":\"v1.2.0\",\"prerelease\":false,\"assets\":[{\"name\":\"a.apk\",\"browser_download_url\":\"https://github.com/x/a.apk\"}]}"
                + "]").getAsJsonArray();
    }

    @Test
    public void selectsTheNewestReleaseWithAnApkAndPrereleasesOnlyForBeta() {
        assertEquals("v1.2.0", GithubReleaseUpdater.select(releases(), "1.1.0", false).version);
        assertEquals("v1.3.0-beta.1", GithubReleaseUpdater.select(releases(), "1.1.0", true).version);
        assertNull(GithubReleaseUpdater.select(releases(), "1.2.0", false));
        assertTrue(GithubReleaseUpdater.compareVersion("1.3.0", "1.3.0-beta.1") > 0);
        assertTrue(GithubReleaseUpdater.acceptBeta(false, "1.3.0-beta.1"));
        assertFalse(GithubReleaseUpdater.acceptBeta(false, "1.3.0"));
    }

    @Test
    public void fallsBackThroughTheProxies() {
        List<String> api = GithubReleaseUpdater.releaseApiUrls("https://api.github.com/repos/o/r/releases", false);
        assertEquals("https://api.github.com/repos/o/r/releases", api.get(0));
        assertEquals("https://ghproxy.vip/https://api.github.com/repos/o/r/releases", api.get(1));
        assertEquals("https://gh-proxy.org/https://api.github.com/repos/o/r/releases", api.get(api.size() - 1));
        List<String> mirrored = GithubReleaseUpdater.releaseApiUrls("https://api.github.com/repos/o/r/releases", true);
        assertEquals("https://api.github.com/repos/o/r/releases", mirrored.get(mirrored.size() - 1));
        List<String> dl = GithubReleaseUpdater.downloadUrls("https://github.com/o/r/releases/download/v1/a.apk", true);
        assertEquals("https://gh-proxy.org/https://github.com/o/r/releases/download/v1/a.apk", dl.get(0));
        assertEquals("https://github.com/o/r/releases/download/v1/a.apk", dl.get(dl.size() - 1));
    }
}
