package org.levimc.launcher.ui.activities;

import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.view.View;
import android.view.ViewGroup;

import android.widget.ImageView;
import android.widget.ProgressBar;
import android.widget.TextView;

import android.widget.Toast;

import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.bumptech.glide.Glide;
import com.google.android.material.button.MaterialButton;

import org.levimc.launcher.R;
import org.levimc.launcher.core.curseforge.CurseForgeClient;
import org.levimc.launcher.core.curseforge.models.Content;
import org.levimc.launcher.core.curseforge.models.ContentFile;
import org.levimc.launcher.core.packages.Catalog;
import org.levimc.launcher.core.packages.engine.CurseForge;
import org.levimc.launcher.ui.packages.PackageActions;
import org.levimc.launcher.core.versions.GameVersion;
import org.levimc.launcher.core.versions.VersionManager;
import org.levimc.launcher.util.CatalogFormat;





public class ContentDetailsActivity extends BaseActivity {

    public static final String EXTRA_CONTENT = "extra_content";

    private Content content;
    private ImageView icon;
    private TextView title;
    private TextView author;
    private TextView metadata;

    private WebView summary;
    
    private MaterialButton btnInstall;
    private MaterialButton btnBrowser;
    private ProgressBar progressBar;

    private VersionManager versionManager;
    private CurseForgeClient client;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_content_details);

        content = (Content) getIntent().getSerializableExtra(EXTRA_CONTENT);
        if (content == null) {
            finish();
            return;
        }

        versionManager = VersionManager.get(this);
        client = CurseForgeClient.getInstance();

        initViews();
        bindData();
        loadDescription();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (summary != null) {
            summary.onResume();
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (summary != null) {
            summary.onPause();
        }
    }

    @Override
    protected void onDestroy() {
        if (summary != null) {
            ViewGroup parent = (ViewGroup) summary.getParent();
            if (parent != null) parent.removeView(summary);
            summary.destroy();
            summary = null;
        }
        super.onDestroy();
    }

    private void initWebView() {
        summary.setBackgroundColor(android.graphics.Color.TRANSPARENT);
        WebSettings settings = summary.getSettings();
        settings.setJavaScriptEnabled(false);
        settings.setDomStorageEnabled(false);
        settings.setDatabaseEnabled(false);
        settings.setLoadWithOverviewMode(true);
        settings.setUseWideViewPort(true);
        settings.setTextZoom(100);
        settings.setMediaPlaybackRequiresUserGesture(true);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        settings.setLoadsImagesAutomatically(true);
        settings.setCacheMode(WebSettings.LOAD_DEFAULT);
        summary.setVerticalScrollBarEnabled(false);
        summary.setHorizontalScrollBarEnabled(false);
        summary.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                return handleUrl(request.getUrl());
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, String url) {
                return handleUrl(Uri.parse(url));
            }

            private boolean handleUrl(Uri uri) {
                try {
                    startActivity(new Intent(Intent.ACTION_VIEW, uri));
                } catch (ActivityNotFoundException e) {
                    Toast.makeText(ContentDetailsActivity.this,
                            getString(R.string.cannot_open_link, uri.toString()), Toast.LENGTH_SHORT).show();
                } catch (Exception ignored) {
                }
                return true;
            }
        });
    }

    private void initViews() {

        icon = findViewById(R.id.detail_icon);
        title = findViewById(R.id.detail_title);
        author = findViewById(R.id.detail_author);
        metadata = findViewById(R.id.detail_metadata);
        summary = findViewById(R.id.detail_summary);
        btnInstall = findViewById(R.id.btn_install_header);
        btnBrowser = findViewById(R.id.btn_browser);
        progressBar = findViewById(R.id.download_progress);
        
        initWebView();
        
        btnInstall.setOnClickListener(v -> onInstallClick());
        btnBrowser.setOnClickListener(v -> onBrowserClick());
    }

    private void bindData() {
        title.setText(content.name != null ? content.name : "");
        if (content.authors != null && !content.authors.isEmpty() && content.authors.get(0) != null) {
            author.setText(getString(R.string.mod_author_byline, content.authors.get(0).name));
            author.setVisibility(View.VISIBLE);
        } else {
            author.setVisibility(View.GONE);
        }

        // Downloads · updated as the Marketplace's detail page shows them (full count, date), then the category.
        java.util.List<String> info = new java.util.ArrayList<>();
        long downloads = Math.round(content.downloadCount);
        if (downloads > 0) {
            info.add(getString(R.string.catalog_cf_downloads, CatalogFormat.full(this, downloads)));
        }
        String updated = CatalogFormat.date(this, Catalog.Search.updatedTime(content.dateModified));
        if (!updated.isEmpty()) {
            info.add(getString(R.string.pkg_updated, updated));
        }
        if (content.categories != null && !content.categories.isEmpty() && content.categories.get(0) != null
                && content.categories.get(0).name != null) {
            info.add(content.categories.get(0).name);
        }
        metadata.setText(String.join(" · ", info));
        org.levimc.launcher.ui.widget.UiKit.applyPrimary(btnInstall);
        if (content.logo != null && content.logo.thumbnailUrl != null) {
            Glide.with(this)
                    .load(content.logo.thumbnailUrl)
                    .centerCrop()
                    .placeholder(R.drawable.ic_minecraft_cube)
                    .error(R.drawable.ic_minecraft_cube)
                    .into(icon);
        }
    }

    private void loadDescription() {
        client.getContentDescription(content.id, new CurseForgeClient.CurseForgeCallback<String>() {
            @Override
            public void onSuccess(String result) {
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed() || summary == null || result == null || result.isEmpty()) return;
                    String html = "<html><head><meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">"
                            + "<style>body{color:" + getHexColor(R.color.on_surface)
                            + ";font-family:sans-serif;font-size:13px;line-height:1.5;overflow-wrap:anywhere;"
                            + "background:transparent;margin:0;padding:0}"
                            + "a{color:" + getHexColor(R.color.primary) + ";text-decoration:none}"
                            + "img{display:block;max-width:100%;height:auto;margin:8px auto;border-radius:7px}"
                            + "iframe{max-width:100%;width:100%;border:0;aspect-ratio:16/9}"
                            + "p{margin:7px 0}pre{white-space:pre-wrap;overflow-wrap:anywhere}"
                            + "table{max-width:100%;display:block;overflow-x:auto}</style></head><body>"
                            + result + "</body></html>";
                    summary.loadDataWithBaseURL("https://www.curseforge.com", html, "text/html", "utf-8", null);
                });
            }

            @Override
            public void onError(Throwable error) {
            }
        });
    }

    private void onInstallClick() {
        loadAllFiles();
    }

    private void loadAllFiles() {
        progressBar.setVisibility(View.VISIBLE);
        btnInstall.setEnabled(false);

        client.getModFiles(content.id, 0, 50, new CurseForgeClient.CurseForgeCallback<>() {
            @Override
            public void onSuccess(org.levimc.launcher.core.curseforge.models.ModFilesResponse result) {
                runOnUiThread(() -> {
                    progressBar.setVisibility(View.GONE);
                    btnInstall.setEnabled(true);
                    if (result != null && result.data != null && !result.data.isEmpty()) {
                        showFilesDialog(result.data);
                    } else {
                        Toast.makeText(ContentDetailsActivity.this, R.string.no_files_found, Toast.LENGTH_SHORT).show();
                    }
                });
            }

            @Override
            public void onError(Throwable t) {
                runOnUiThread(() -> {
                    progressBar.setVisibility(View.GONE);
                    btnInstall.setEnabled(true);
                    Toast.makeText(ContentDetailsActivity.this, getString(R.string.failed_to_load_files, t.getMessage()), Toast.LENGTH_SHORT).show();
                });
            }
        });
    }

    private void showFilesDialog(java.util.List<ContentFile> files) {
        android.app.Dialog dialog = new android.app.Dialog(this);
        dialog.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE);
        dialog.setContentView(R.layout.dialog_file_list);
        org.levimc.launcher.ui.dialogs.LauncherDialogs.bind(dialog, 560);
        dialog.findViewById(R.id.btn_cancel).setOnClickListener(v -> dialog.dismiss());

        org.levimc.launcher.util.PersonalizationManager pm = new org.levimc.launcher.util.PersonalizationManager(this);
        int accent = pm.hasCustomAccent() ? pm.getAccentColor() : androidx.core.content.ContextCompat.getColor(this, R.color.primary);

        RecyclerView recycler = dialog.findViewById(R.id.recycler_files);

        org.levimc.launcher.ui.adapter.FileListAdapter adapter = new org.levimc.launcher.ui.adapter.FileListAdapter(file -> {
            dialog.dismiss();
            installFile(file);
        }, accent);

        recycler.setLayoutManager(new LinearLayoutManager(this));
        recycler.setAdapter(adapter);
        adapter.setFiles(files);

        int maxListHeight = Math.round(getResources().getDisplayMetrics().heightPixels * 0.62f);
        int estimatedHeight = Math.round(getResources().getDisplayMetrics().density * 62f * files.size());
        ViewGroup.LayoutParams listParams = recycler.getLayoutParams();
        listParams.height = Math.min(maxListHeight, Math.max(1, estimatedHeight));
        recycler.setLayoutParams(listParams);
        recycler.setItemAnimator(null);

        if (dialog.getWindow() != null) {
            dialog.getWindow().setFlags(android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE);
        }

        dialog.show();
        
        if (dialog.getWindow() != null) {
            android.view.View decorView = dialog.getWindow().getDecorView();
            decorView.setSystemUiVisibility(
                    android.view.View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                            | android.view.View.SYSTEM_UI_FLAG_FULLSCREEN
                            | android.view.View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                            | android.view.View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                            | android.view.View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                            | android.view.View.SYSTEM_UI_FLAG_LAYOUT_STABLE
            );
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
                dialog.getWindow().setDecorFitsSystemWindows(false);
                android.view.WindowInsetsController controller = decorView.getWindowInsetsController();
                if (controller != null) {
                    controller.setSystemBarsBehavior(android.view.WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
                    controller.hide(android.view.WindowInsets.Type.statusBars() | android.view.WindowInsets.Type.navigationBars());
                }
            }
            dialog.getWindow().clearFlags(android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE);
        }

        org.levimc.launcher.ui.dialogs.LauncherDialogs.style(dialog, 560);
    }

    private void onBrowserClick() {
        if (content.links != null && content.links.websiteUrl != null) {
            Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(content.links.websiteUrl));
            startActivity(intent);
        } else {
            Toast.makeText(this, R.string.no_website_link_available, Toast.LENGTH_SHORT).show();
        }
    }

    /**
     * Installs a file of the project through the package engine as the package {@code curseforge.com/<project>} of the
     * file's version ({@code <file id>.0.0}, -beta or -alpha), so it is updated and uninstalled like other packages and
     * its required dependencies are installed with it.
     */
    private void installFile(ContentFile file) {
        GameVersion currentVersion = versionManager.getSelectedVersion();
        if (currentVersion == null) {
            Toast.makeText(this, R.string.not_found_version, Toast.LENGTH_SHORT).show();
            return;
        }
        String source = CurseForge.id(content.id) + "@" + CurseForge.fileVersion(file.id, file.releaseType);
        String label = (content.name != null ? content.name : CurseForge.id(content.id))
                + (file.displayName != null ? " (" + file.displayName + ")" : "");
        progressBar.setVisibility(View.VISIBLE);
        progressBar.setIndeterminate(true);
        btnInstall.setEnabled(false);
        PackageActions.installSource(this, currentVersion, label, () -> source, changed -> {
            if (isFinishing() || isDestroyed()) return;
            progressBar.setVisibility(View.GONE);
            btnInstall.setEnabled(true);
        });
    }

    private String getHexColor(int colorResId) {
        int color = getResources().getColor(colorResId, getTheme());
        return String.format("#%06X", (0xFFFFFF & color));
    }
}
