package org.levimc.launcher.util;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.util.Log;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.core.content.FileProvider;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import org.levimc.launcher.R;
import org.levimc.launcher.core.packages.PackageService;
import org.levimc.launcher.core.packages.engine.SemVer;
import org.levimc.launcher.settings.FeatureSettings;
import org.levimc.launcher.ui.dialogs.CustomAlertDialog;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.TimeUnit;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

public class GithubReleaseUpdater {
    private static final String TAG = "GithubReleaseUpdater";
    private static final String GITHUB_RELEASES_API = "https://api.github.com/repos/%s/%s/releases";
    private static final String APK_ASSET_KEYWORD = ".apk";
    private static final String PREF_IGNORED_VERSION = "update_ignored_version";
    /**
     * The GitHub proxies the release list and the APK are fetched through when GitHub cannot be reached, as the
     * desktop's update.go does: tried after GitHub, or before it when mirroring (mainland China).
     */
    static final String[] RELEASE_API_PROXIES = {
            "https://ghproxy.vip/", "https://cdn.gh-proxy.org/", "https://v4.gh-proxy.org/", "https://v6.gh-proxy.org/",
            "https://gh-proxy.org/"};
    private final Activity activity;
    private final String owner;
    private final String repo;
    private final OkHttpClient client = new OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).build();
    private ActivityResultLauncher<Intent> permissionResultLauncher;

    public GithubReleaseUpdater(Activity activity, String owner, String repo,
                                ActivityResultLauncher<Intent> permissionResultLauncher) {
        this.activity = activity;
        this.owner = owner;
        this.repo = repo;
        this.permissionResultLauncher = permissionResultLauncher;
    }

    /** Compares two versions ("v1.2.3", "1.2.3-beta.1") by SemVer precedence; numeric dotted versions otherwise. */
    public static int compareVersion(String a, String b) {
        a = a.startsWith("v") ? a.substring(1) : a;
        b = b.startsWith("v") ? b.substring(1) : b;
        SemVer x = SemVer.parse(a), y = SemVer.parse(b);
        if (x != null && y != null) return Integer.signum(x.compareTo(y));
        String[] p = a.split("[.-]");
        String[] q = b.split("[.-]");
        int len = Math.max(p.length, q.length);
        for (int i = 0; i < len; i++) {
            int vi = i < p.length ? leadingNumber(p[i]) : 0;
            int vj = i < q.length ? leadingNumber(q[i]) : 0;
            if (vi != vj) return vi > vj ? 1 : -1;
        }
        return 0;
    }

    private static int leadingNumber(String s) {
        int n = 0;
        for (int i = 0; i < s.length() && Character.isDigit(s.charAt(i)) && n < 100_000_000; i++) n = n * 10 + (s.charAt(i) - '0');
        return n;
    }

    /** Whether updates include prereleases: the beta setting is on, or this build is itself a prerelease. */
    static boolean acceptBeta(boolean betaSetting, String localVersion) {
        if (betaSetting) return true;
        String v = localVersion == null ? "" : localVersion.startsWith("v") ? localVersion.substring(1) : localVersion;
        SemVer local = SemVer.parse(v);
        return local != null && local.isPrerelease();
    }

    /** The URLs of the release list, GitHub first or (when mirroring) last. */
    static List<String> releaseApiUrls(String api, boolean mirror) {
        List<String> urls = new ArrayList<>();
        urls.add(api);
        for (String p : RELEASE_API_PROXIES) urls.add(p + api);
        if (mirror) Collections.reverse(urls);
        return urls;
    }

    /** The URLs of a release asset: GitHub, then the proxies; the proxies first when mirroring. */
    static List<String> downloadUrls(String url, boolean mirror) {
        List<String> urls = new ArrayList<>();
        if (!url.startsWith("https://github.com/")) return Collections.singletonList(url);
        for (String p : new String[] {"https://gh-proxy.org/", "https://v4.gh-proxy.org/", "https://v6.gh-proxy.org/",
                "https://gh.bibk.top/"}) {
            urls.add(p + url);
        }
        if (mirror) urls.add(url);
        else urls.add(0, url);
        return urls;
    }

    /** A release to update to: its tag and the download URL of its APK. */
    static final class Release {
        final String version, apkUrl;

        Release(String version, String apkUrl) {
            this.version = version;
            this.apkUrl = apkUrl;
        }
    }

    /**
     * The newest release of the list (newest first, as GitHub lists them) newer than {@code localVersion} that has an
     * APK, skipping prereleases unless {@code acceptBeta}; null when none.
     */
    static Release select(JsonArray releases, String localVersion, boolean acceptBeta) {
        for (JsonElement e : releases) {
            if (!e.isJsonObject()) continue;
            JsonObject r = e.getAsJsonObject();
            if (r.has("draft") && r.get("draft").getAsBoolean()) continue;
            if (r.has("prerelease") && r.get("prerelease").getAsBoolean() && !acceptBeta) continue;
            if (!r.has("tag_name") || !r.get("tag_name").isJsonPrimitive()) continue;
            String tag = r.get("tag_name").getAsString();
            String apk = null;
            if (r.get("assets") instanceof JsonArray) {
                for (JsonElement a : r.getAsJsonArray("assets")) {
                    JsonObject asset = a.isJsonObject() ? a.getAsJsonObject() : null;
                    if (asset != null && asset.has("name") && asset.get("name").getAsString().endsWith(APK_ASSET_KEYWORD)
                            && asset.has("browser_download_url")) {
                        apk = asset.get("browser_download_url").getAsString();
                        break;
                    }
                }
            }
            if (apk == null) continue;
            try {
                if (compareVersion(tag, localVersion) > 0) return new Release(tag, apk);
            } catch (RuntimeException ignored) {
                // not a version
            }
        }
        return null;
    }

    private String localVersion() throws PackageManager.NameNotFoundException {
        return activity.getPackageManager().getPackageInfo(activity.getPackageName(), 0).versionName;
    }

    /** The release to update to, read through GitHub or its proxies (blocking); null when up to date. */
    private Release fetch(String localVersion) throws IOException {
        boolean beta = acceptBeta(FeatureSettings.getInstance().isBetaUpdatesEnabled(), localVersion);
        IOException last = null;
        for (String url : releaseApiUrls(String.format(GITHUB_RELEASES_API, owner, repo), PackageService.mirrorEnabled())) {
            try (Response response = client.newCall(new Request.Builder().url(url + "?per_page=30").build()).execute()) {
                if (!response.isSuccessful()) {
                    last = new IOException("HTTP " + response.code() + " from " + url);
                    continue;
                }
                JsonElement json = JsonParser.parseString(response.body().string());
                if (!json.isJsonArray() || json.getAsJsonArray().size() == 0) {
                    last = new IOException("no release list from " + url);
                    continue;
                }
                return select(json.getAsJsonArray(), localVersion, beta);
            } catch (IOException | RuntimeException e) {
                last = e instanceof IOException ? (IOException) e : new IOException(e.getMessage(), e);
                Log.w(TAG, "Release list from " + url + " failed: " + e.getMessage());
            }
        }
        throw last != null ? last : new IOException("no release list");
    }

    public void checkUpdate() {
        new Thread(() -> {
            try {
                String localVersion = localVersion();
                Release r = fetch(localVersion);
                if (r != null) {
                    showUpdateDialog(r.version, r.apkUrl);
                } else {
                    activity.runOnUiThread(() ->
                            Toast.makeText(activity, activity.getString(R.string.already_latest_version, localVersion), Toast.LENGTH_SHORT).show());
                }
            } catch (Exception e) {
                Log.e(TAG, "Update check failed: " + e.getMessage());
                activity.runOnUiThread(() ->
                        Toast.makeText(activity, activity.getString(R.string.update_failed, e.getMessage()), Toast.LENGTH_SHORT).show());
            }
        }, "update-check").start();
    }

    public void checkUpdateOnLaunch() {
        new Thread(() -> {
            try {
                String localVersion = localVersion();
                Release r = fetch(localVersion);
                if (r == null) return;
                SharedPreferences prefs = activity.getSharedPreferences("no_update_version", Context.MODE_PRIVATE);
                String ignoredVersion = prefs.getString(PREF_IGNORED_VERSION, "");
                if (!ignoredVersion.equals(r.version)) showUpdateDialogWithIgnore(r.version, r.apkUrl);
            } catch (Exception e) {
                Log.e(TAG, "Update check failed: " + e.getMessage());
            }
        }, "update-check").start();
    }

    private void showUpdateDialog(String version, String url) {
        activity.runOnUiThread(() -> {
            CustomAlertDialog dialog = new CustomAlertDialog(activity);
            dialog.setTitleText(activity.getString(R.string.new_version_found, version));
            dialog.setMessage(activity.getString(R.string.update_question));
            dialog.setPositiveButton(activity.getString(R.string.download_update), (d) -> downloadApk(url));
            dialog.setNegativeButton(activity.getString(R.string.cancel), null);
            dialog.show();
        });
    }

    private void showUpdateDialogWithIgnore(String version, String url) {
        activity.runOnUiThread(() -> {
            CustomAlertDialog dialog = new CustomAlertDialog(activity);
            dialog.setTitleText(activity.getString(R.string.new_version_found, version));
            dialog.setMessage(activity.getString(R.string.update_question));
            dialog.setPositiveButton(activity.getString(R.string.download_update), (d) -> downloadApk(url));
            dialog.setNegativeButton(activity.getString(R.string.cancel), null);
            dialog.setNeutralButton(activity.getString(R.string.ignore_this_version), (d) -> ignoreThisVersion(version));
            dialog.show();
        });
    }

    private void ignoreThisVersion(String version) {
        SharedPreferences prefs = activity.getSharedPreferences("no_update_version", Context.MODE_PRIVATE);
        prefs.edit().putString(PREF_IGNORED_VERSION, version).apply();
        activity.runOnUiThread(() -> Toast.makeText(activity, activity.getString(R.string.version_ignored), Toast.LENGTH_SHORT).show());
    }

    private void downloadApk(String url) {
        activity.runOnUiThread(() -> Toast.makeText(activity, activity.getString(R.string.downloading_update), Toast.LENGTH_SHORT).show());
        new Thread(() -> {
            File apkFile = new File(activity.getExternalCacheDir(), "update_apk.apk");
            Exception last = null;
            for (String u : downloadUrls(url, PackageService.mirrorEnabled())) {
                try {
                    download(u, apkFile);
                    installApk(apkFile);
                    return;
                } catch (Exception e) {
                    last = e;
                    Log.w(TAG, "Download from " + u + " failed: " + e.getMessage());
                }
            }
            String message = last == null ? "" : last.getMessage();
            activity.runOnUiThread(() ->
                    Toast.makeText(activity, activity.getString(R.string.update_failed, message), Toast.LENGTH_LONG).show());
        }, "update-download").start();
    }

    private void download(String url, File apkFile) throws IOException {
        try (Response response = client.newCall(new Request.Builder().url(url).build()).execute()) {
            if (!response.isSuccessful()) throw new IOException("HTTP " + response.code() + " from " + url);
            long total = response.body().contentLength();
            long downloaded = 0, lastToastTime = 0;
            byte[] buf = new byte[65536];
            try (InputStream is = response.body().byteStream(); FileOutputStream fos = new FileOutputStream(apkFile)) {
                for (int len; (len = is.read(buf)) > 0; ) {
                    fos.write(buf, 0, len);
                    downloaded += len;
                    long now = System.currentTimeMillis();
                    if (now - lastToastTime > 500 && total > 0) {
                        int percent = (int) (downloaded * 100 / total);
                        activity.runOnUiThread(() ->
                                Toast.makeText(activity, activity.getString(R.string.update_progress, percent), Toast.LENGTH_SHORT).show());
                        lastToastTime = now;
                    }
                }
            }
            if (total >= 0 && downloaded != total) throw new IOException("the download of " + url + " was cut off");
        }
    }

    private void installApk(File apkFile) {
        PermissionsHandler handler = PermissionsHandler.getInstance();
        handler.setActivity(activity, permissionResultLauncher);
        handler.requestPermission(PermissionsHandler.PermissionType.UNKNOWN_SOURCES,
                new PermissionsHandler.PermissionResultCallback() {
                    @Override
                    public void onPermissionGranted(PermissionsHandler.PermissionType type) {
                        activity.runOnUiThread(() -> {
                            try {
                                Intent intent = new Intent(Intent.ACTION_VIEW);
                                Uri apkUri;
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                                    apkUri = FileProvider.getUriForFile(
                                            activity,
                                            activity.getPackageName() + ".fileprovider",
                                            apkFile
                                    );
                                    intent.setFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
                                } else {
                                    apkUri = Uri.fromFile(apkFile);
                                    intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                                }
                                intent.setDataAndType(apkUri, "application/vnd.android.package-archive");
                                activity.startActivity(intent);
                            } catch (Exception e) {
                                Toast.makeText(activity, activity.getString(R.string.install_failed, e.getMessage()), Toast.LENGTH_LONG).show();
                            }
                        });
                    }

                    @Override
                    public void onPermissionDenied(PermissionsHandler.PermissionType type, boolean permanentlyDenied) {
                        activity.runOnUiThread(() ->
                                Toast.makeText(activity, activity.getString(R.string.unknown_sources_permission_message), Toast.LENGTH_LONG).show()
                        );
                    }
                }
        );
    }
}