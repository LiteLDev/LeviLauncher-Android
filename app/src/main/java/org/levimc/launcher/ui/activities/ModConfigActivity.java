package org.levimc.launcher.ui.activities;

import android.os.Bundle;
import android.view.View;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.OnBackPressedCallback;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import org.levimc.launcher.R;
import org.levimc.launcher.core.mods.config.ConfigEditor;
import org.levimc.launcher.core.mods.config.ConfigException;
import org.levimc.launcher.core.mods.config.ModConfigManager;
import org.levimc.launcher.core.mods.config.ModConfigService;
import org.levimc.launcher.ui.adapter.ModConfigAdapter;
import org.levimc.launcher.ui.animation.DynamicAnim;
import org.levimc.launcher.ui.dialogs.LauncherDialogBuilder;
import org.levimc.launcher.util.PersonalizationManager;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/**
 * Edits the configuration files of a mod as a tree: the .json and .toml files below its config/ directory and its
 * config.json and config.toml, described and checked by a JSON Schema when there is one.
 */
public class ModConfigActivity extends BaseActivity {
    public static final String EXTRA_MOD_NAME = "mod_name";
    public static final String EXTRA_MOD_ROOT = "mod_root";

    private final List<String> configFiles = new ArrayList<>();
    private TextView titleText;
    private TextView noticeText;
    private Spinner configSpinner;
    private RecyclerView recyclerView;
    private ScrollView rawScroll;
    private TextView rawText;
    private ProgressBar loadingProgress;
    private TextView emptyText;
    private Button saveButton;
    private ModConfigService service;
    private ModConfigAdapter adapter;
    private String currentFile;
    private int shownPosition = -1;
    private int loadToken;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_mod_config);

        View root = findViewById(R.id.mod_config_root);
        if (root != null) {
            DynamicAnim.applyPressScaleRecursively(root);
        }

        titleText = findViewById(R.id.mod_config_title);
        noticeText = findViewById(R.id.mod_config_notice);
        configSpinner = findViewById(R.id.mod_config_file_spinner);
        recyclerView = findViewById(R.id.mod_config_recycler);
        rawScroll = findViewById(R.id.mod_config_raw_scroll);
        rawText = findViewById(R.id.mod_config_raw_text);
        loadingProgress = findViewById(R.id.mod_config_loading);
        emptyText = findViewById(R.id.mod_config_empty);
        saveButton = findViewById(R.id.mod_config_save_button);
        PersonalizationManager pm = new PersonalizationManager(this);
        pm.applySolidAccentText(titleText, pm.getAccentColor());
        pm.applyAccentToView(saveButton, this);

        recyclerView.setLayoutManager(new LinearLayoutManager(this));
        saveButton.setOnClickListener(v -> saveCurrentConfig());
        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                confirmDiscard(() -> {
                    setEnabled(false);
                    getOnBackPressedDispatcher().onBackPressed();
                }, null);
            }
        });

        String modName = getIntent().getStringExtra(EXTRA_MOD_NAME);
        String modRootPath = getIntent().getStringExtra(EXTRA_MOD_ROOT);
        titleText.setText(getString(R.string.mod_config_title_format, modName == null ? "" : modName));

        if (modRootPath == null || modRootPath.trim().isEmpty()) {
            showEmpty(getString(R.string.mod_config_not_found));
            return;
        }

        File modRoot = new File(modRootPath);
        service = ModConfigManager.open(this, modRoot);
        loadConfigFiles(modRoot);
    }

    private boolean isDirty() {
        return adapter != null && adapter.getEditor().isDirty();
    }

    /** Runs {@code proceed} at once, or after the user agrees to drop the edits that are not saved. */
    private void confirmDiscard(Runnable proceed, Runnable cancelled) {
        if (!isDirty()) {
            proceed.run();
            return;
        }
        new LauncherDialogBuilder(this)
                .setTitle(R.string.mod_config_discard_title)
                .setMessage(R.string.mod_config_discard_message)
                .setPositiveButton(R.string.mod_config_discard, (d, w) -> proceed.run())
                .setNegativeButton(R.string.dialog_negative_cancel, (d, w) -> {
                    if (cancelled != null) cancelled.run();
                })
                .setOnCancelListener(d -> {
                    if (cancelled != null) cancelled.run();
                })
                .show();
    }

    private void loadConfigFiles(File modRoot) {
        loadingProgress.setVisibility(View.VISIBLE);
        new Thread(() -> {
            List<String> files = ModConfigManager.listFiles(modRoot);
            runOnUiThread(() -> {
                loadingProgress.setVisibility(View.GONE);
                configFiles.clear();
                configFiles.addAll(files);
                if (configFiles.isEmpty()) {
                    showEmpty(getString(R.string.mod_config_not_found));
                    return;
                }
                setupSpinner();
                loadConfig(configFiles.get(0));
            });
        }).start();
    }

    private void setupSpinner() {
        ArrayAdapter<String> spinnerAdapter = new ArrayAdapter<>(this, R.layout.spinner_item, configFiles);
        spinnerAdapter.setDropDownViewResource(R.layout.spinner_dropdown_item);
        configSpinner.setAdapter(spinnerAdapter);
        configSpinner.setVisibility(configFiles.size() > 1 ? View.VISIBLE : View.GONE);
        configSpinner.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(android.widget.AdapterView<?> parent, View view, int position, long id) {
                if (position < 0 || position >= configFiles.size() || position == shownPosition) {
                    return;
                }
                int previous = shownPosition;
                confirmDiscard(() -> loadConfig(configFiles.get(position)), () -> configSpinner.setSelection(Math.max(previous, 0)));
            }

            @Override
            public void onNothingSelected(android.widget.AdapterView<?> parent) {
            }
        });
    }

    private void loadConfig(String rel) {
        currentFile = rel;
        shownPosition = configFiles.indexOf(rel);
        if (configSpinner.getSelectedItemPosition() != shownPosition && shownPosition >= 0) {
            configSpinner.setSelection(shownPosition);
        }
        int token = ++loadToken;
        adapter = null;
        loadingProgress.setVisibility(View.VISIBLE);
        emptyText.setVisibility(View.GONE);
        recyclerView.setVisibility(View.GONE);
        rawScroll.setVisibility(View.GONE);
        noticeText.setVisibility(View.GONE);
        saveButton.setEnabled(false);
        new Thread(() -> {
            try {
                ModConfigService.ReadResult result = service.read(rel);
                runOnUiThread(() -> {
                    if (token != loadToken) return;
                    loadingProgress.setVisibility(View.GONE);
                    show(rel, result);
                });
            } catch (ConfigException e) {
                runOnUiThread(() -> {
                    if (token != loadToken) return;
                    loadingProgress.setVisibility(View.GONE);
                    showEmpty(getString(R.string.mod_config_load_failed, e.getMessage()));
                });
            }
        }).start();
    }

    private void show(String rel, ModConfigService.ReadResult result) {
        if (result.value == null) {
            // A file that cannot be parsed is shown, and not written.
            noticeText.setText(getString(R.string.mod_config_parse_failed, result.parseError));
            noticeText.setVisibility(View.VISIBLE);
            rawText.setText(result.text);
            rawScroll.setVisibility(View.VISIBLE);
            saveButton.setEnabled(false);
            return;
        }
        if (result.schemaError != null) {
            noticeText.setText(getString(R.string.mod_config_schema_unused, result.schemaError));
            noticeText.setVisibility(View.VISIBLE);
        }
        adapter = new ModConfigAdapter(new ConfigEditor(service, rel, result), () -> { });
        recyclerView.setAdapter(adapter);
        recyclerView.setVisibility(View.VISIBLE);
        saveButton.setEnabled(true);
    }

    private void saveCurrentConfig() {
        if (adapter == null || currentFile == null) {
            return;
        }
        ConfigEditor editor = adapter.getEditor();
        loadingProgress.setVisibility(View.VISIBLE);
        new Thread(() -> {
            try {
                editor.save();
                runOnUiThread(() -> {
                    loadingProgress.setVisibility(View.GONE);
                    Toast.makeText(this, R.string.mod_config_saved, Toast.LENGTH_SHORT).show();
                });
            } catch (ConfigException e) {
                runOnUiThread(() -> {
                    loadingProgress.setVisibility(View.GONE);
                    new LauncherDialogBuilder(this)
                            .setTitle(R.string.mod_config_save_failed)
                            .setMessage(e.getMessage())
                            .setPositiveButton(R.string.dialog_positive_ok, null)
                            .show();
                });
            }
        }).start();
    }

    private void showEmpty(String message) {
        recyclerView.setVisibility(View.GONE);
        rawScroll.setVisibility(View.GONE);
        emptyText.setText(message);
        emptyText.setVisibility(View.VISIBLE);
    }
}
