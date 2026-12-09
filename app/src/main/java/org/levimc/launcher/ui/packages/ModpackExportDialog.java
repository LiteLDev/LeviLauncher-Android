package org.levimc.launcher.ui.packages;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.provider.DocumentsContract;
import android.text.format.Formatter;
import android.util.TypedValue;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.core.content.res.ResourcesCompat;

import org.levimc.launcher.R;
import org.levimc.launcher.core.packages.InstanceContent;
import org.levimc.launcher.core.packages.LegacyVariants;
import org.levimc.launcher.core.packages.ModpackExport;
import org.levimc.launcher.core.packages.PackageService;
import org.levimc.launcher.core.packages.engine.PackageEngine;
import org.levimc.launcher.core.packages.engine.PackageException;
import org.levimc.launcher.core.versions.GameVersion;
import org.levimc.launcher.ui.dialogs.CustomAlertDialog;
import org.levimc.launcher.ui.dialogs.InstallProgressDialog;
import org.levimc.launcher.ui.dialogs.SimpleTextWatcher;

import java.io.File;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * "Export as modpack" (LiteLDev/LeviLauncher#311): a preview of what the instance shares (dependencies, mod
 * configuration, and the embedded mods, packages, packs and worlds), each with its size and a checkbox, and its id,
 * name and version; then the ZIP is written to a .mcmodpack document the user picks and can be shared.
 */
public final class ModpackExportDialog {
    private ModpackExportDialog() {
    }

    /** An export the user confirmed, waiting for its document. */
    public static final class Pending {
        final GameVersion version;
        final File dir;
        final ModpackExport.Plan plan;
        final Set<String> excluded;
        final ModpackExport.Meta meta;

        Pending(GameVersion version, File dir, ModpackExport.Plan plan, Set<String> excluded, ModpackExport.Meta meta) {
            this.version = version;
            this.dir = dir;
            this.plan = plan;
            this.excluded = excluded;
            this.meta = meta;
        }

        /** The suggested file name: "&lt;name&gt;-&lt;version&gt;.mcmodpack". */
        public String fileName() {
            return ModpackExport.fileName(meta);
        }
    }

    /** Reads what the instance shares, then shows the preview; {@code save} is given the confirmed export. */
    public static void show(Activity a, GameVersion version, Consumer<Pending> save) {
        if (a.isFinishing() || a.isDestroyed()) return;
        Context app = a.getApplicationContext();
        Handler ui = new Handler(Looper.getMainLooper());
        InstallProgressDialog progress = new InstallProgressDialog(a);
        progress.setTitleText(a.getString(R.string.pkg_modpack_export_title));
        progress.setStatusText(a.getString(R.string.pkg_modpack_export_reading));
        progress.setProgress(0);
        progress.show();
        PackageService.EXECUTOR.execute(() -> {
            File dir = null;
            ModpackExport.Plan plan = null;
            File gameData = null;
            String error = null;
            try {
                PackageService service = PackageService.get();
                dir = service.resolve(version);
                PackageEngine.State state = service.engine(dir).state();
                gameData = InstanceContent.gameDataDir(app, version);
                plan = ModpackExport.plan(dir, ModpackExport.Pkg.of(state.packages), state.platform, gameData,
                        PackagesActivity.Instances.gameVersion(version));
            } catch (PackageService.Failure | PackageException | RuntimeException e) {
                error = PackageService.message(e);
            }
            File d = dir;
            ModpackExport.Plan p = plan;
            boolean shared = !InstanceContent.isolated(version);
            String why = error;
            ui.post(() -> {
                progress.dismiss();
                if (a.isFinishing() || a.isDestroyed()) return;
                if (p == null) {
                    failed(a, why);
                    return;
                }
                if (p.game == null) {
                    // A modpack depends on its game version, which an instance of unknown version cannot give.
                    new CustomAlertDialog(a)
                            .setTitleText(a.getString(R.string.pkg_modpack_export_title))
                            .setMessage(a.getString(R.string.pkg_modpack_export_no_game_version))
                            .setPositiveButton(a.getString(R.string.confirm), null)
                            .show();
                    return;
                }
                preview(a, version, d, p, shared, save);
            });
        });
    }

    private static void failed(Activity a, String why) {
        new CustomAlertDialog(a)
                .setTitleText(a.getString(R.string.pkg_modpack_export_title))
                .setMessage(a.getString(R.string.pkg_modpack_export_failed, why))
                .setPositiveButton(a.getString(R.string.confirm), null)
                .show();
    }

    private static void preview(Activity a, GameVersion version, File dir, ModpackExport.Plan plan, boolean contentShared,
                                Consumer<Pending> save) {
        View body = LayoutInflater.from(a).inflate(R.layout.dialog_pkg_modpack_export, null, false);
        TextView kind = body.findViewById(R.id.pkg_modpack_export_kind);
        EditText name = body.findViewById(R.id.pkg_modpack_export_name);
        EditText id = body.findViewById(R.id.pkg_modpack_export_id);
        EditText ver = body.findViewById(R.id.pkg_modpack_export_version);
        LinearLayout items = body.findViewById(R.id.pkg_modpack_export_items);
        ScrollView scroll = body.findViewById(R.id.pkg_modpack_export_scroll);
        TextView total = body.findViewById(R.id.pkg_modpack_export_total);
        TextView error = body.findViewById(R.id.pkg_modpack_export_error);

        String text = plan.leviLamina != null ? a.getString(R.string.pkg_modpack_export_kind_loader, plan.game, plan.leviLamina)
                : a.getString(R.string.pkg_modpack_export_kind_no_loader, plan.game);
        if (contentShared) text += "\n" + a.getString(R.string.pkg_modpack_export_no_isolation);
        kind.setText(text);
        ModpackExport.Meta defaults = ModpackExport.Meta.defaults(PackagesActivity.Instances.displayName(version));
        name.setText(defaults.name);
        id.setText(defaults.id);
        ver.setText(defaults.version);

        Map<String, CheckBox> boxes = new LinkedHashMap<>();
        ModpackExport.Kind section = null;
        for (ModpackExport.Item it : plan.items) {
            if (it.kind != section) {
                section = it.kind;
                items.addView(header(a, sectionTitle(a, it.kind), items.getChildCount() > 0));
            }
            CheckBox box = new CheckBox(a);
            StringBuilder label = new StringBuilder(it.kind == ModpackExport.Kind.DEPENDENCY || it.kind == ModpackExport.Kind.LOCAL_PACKAGE
                    ? LegacyVariants.displayIdentity(it.name) : it.name);
            if (!it.detail.isEmpty()) label.append("  ").append(it.detail);
            if (it.required) label.append(" · ").append(a.getString(R.string.pkg_modpack_export_required));
            if (it.kind != ModpackExport.Kind.DEPENDENCY) label.append(" · ").append(Formatter.formatShortFileSize(a, it.size));
            box.setText(label);
            box.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            box.setTextColor(a.getColor(R.color.on_surface));
            Typeface font = ResourcesCompat.getFont(a, R.font.misans);
            if (font != null) box.setTypeface(font);
            box.setChecked(true);
            box.setEnabled(!it.required);
            items.addView(box, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            boxes.put(it.id, box);
        }
        if (plan.items.isEmpty()) items.addView(header(a, a.getString(R.string.pkg_modpack_export_nothing), false));
        int max = (int) (a.getResources().getDisplayMetrics().heightPixels * 0.35f);
        scroll.post(() -> {
            if (scroll.getHeight() > max) {
                ViewGroup.LayoutParams lp = scroll.getLayoutParams();
                lp.height = max;
                scroll.setLayoutParams(lp);
            }
        });

        Pending[] pending = {null};
        CustomAlertDialog dialog = new CustomAlertDialog(a)
                .setTitleText(a.getString(R.string.pkg_modpack_export_title))
                .setCustomView(body)
                .setPositiveButton(a.getString(R.string.pkg_modpack_export_button), v -> {
                    if (pending[0] != null) save.accept(pending[0]);
                })
                .setNegativeButton(a.getString(R.string.dialog_negative_cancel), null);
        dialog.show();
        Button positive = dialog.getPositiveButton();
        Runnable render = () -> {
            Set<String> excluded = new HashSet<>();
            for (Map.Entry<String, CheckBox> e : boxes.entrySet()) if (!e.getValue().isChecked()) excluded.add(e.getKey());
            for (ModpackExport.Item it : plan.items) {
                if (it.owner == null) continue;
                CheckBox box = boxes.get(it.id), owner = boxes.get(it.owner);
                boolean on = owner == null || owner.isChecked();
                box.setEnabled(on);
                box.setAlpha(on ? 1f : 0.5f);
            }
            total.setText(a.getString(R.string.pkg_modpack_export_total, Formatter.formatShortFileSize(a, plan.size(excluded))));
            ModpackExport.Meta meta = new ModpackExport.Meta(id.getText().toString(), ver.getText().toString(), name.getText().toString());
            String problem = null;
            try {
                ModpackExport.manifest(plan, excluded, meta);
            } catch (IllegalArgumentException e) {
                problem = e.getMessage();
            }
            pending[0] = problem == null ? new Pending(version, dir, plan, excluded, meta) : null;
            error.setText(problem == null ? "" : a.getString(R.string.pkg_modpack_export_invalid, problem));
            error.setVisibility(problem == null ? View.GONE : View.VISIBLE);
            if (positive != null) {
                positive.setEnabled(problem == null);
                positive.setAlpha(problem == null ? 1f : 0.5f);
            }
        };
        for (CheckBox box : boxes.values()) box.setOnCheckedChangeListener((b, checked) -> render.run());
        for (EditText e : new EditText[] {name, id, ver}) e.addTextChangedListener(SimpleTextWatcher.after(s -> render.run()));
        render.run();
    }

    private static TextView header(Context c, String text, boolean gap) {
        TextView t = new TextView(c);
        t.setText(text);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        t.setTypeface(ResourcesCompat.getFont(c, R.font.misans), Typeface.BOLD);
        t.setTextColor(c.getColor(R.color.text_secondary));
        int pad = (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, gap ? 8 : 0, c.getResources().getDisplayMetrics());
        t.setPadding(0, pad, 0, 0);
        return t;
    }

    private static String sectionTitle(Context c, ModpackExport.Kind kind) {
        switch (kind) {
            case DEPENDENCY: return c.getString(R.string.pkg_modpack_export_section_deps);
            case CONFIG: return c.getString(R.string.pkg_modpack_export_section_configs);
            case MOD: return c.getString(R.string.pkg_modpack_export_section_mods);
            case LOCAL_PACKAGE: return c.getString(R.string.pkg_modpack_export_section_local);
            case PACK: return c.getString(R.string.pkg_modpack_export_section_packs);
            case ADDON: return c.getString(R.string.pkg_modpack_export_section_addons);
            default: return c.getString(R.string.pkg_modpack_export_section_worlds);
        }
    }

    /** Writes the confirmed export to the document uri, holding the instance's lock, then offers to share it. */
    public static void write(Activity a, Pending p, Uri uri) {
        if (p == null || uri == null || a.isFinishing() || a.isDestroyed()) return;
        Context app = a.getApplicationContext();
        Handler ui = new Handler(Looper.getMainLooper());
        AtomicBoolean cancelled = new AtomicBoolean();
        InstallProgressDialog progress = new InstallProgressDialog(a);
        progress.setTitleText(a.getString(R.string.pkg_modpack_export_title));
        progress.setStatusText(a.getString(R.string.pkg_modpack_export_writing));
        progress.setProgress(0);
        progress.setCancelable(true);
        progress.setOnCancelListener(d -> cancelled.set(true));
        progress.show();
        PackageService.EXECUTOR.execute(() -> {
            String error = null;
            int[] last = {-1};
            try (PackageService.Held ignored = PackageService.get().lockWorkspace(p.dir);
                 OutputStream out = app.getContentResolver().openOutputStream(uri, "wt")) {
                if (out == null) throw new IOException("cannot open " + uri);
                ModpackExport.write(p.plan, p.excluded, p.meta, out, app.getCacheDir(), (done, all) -> {
                    int percent = all <= 0 ? 100 : (int) (done * 100 / all);
                    if (percent != last[0]) {
                        last[0] = percent;
                        ui.post(() -> progress.setProgress(percent));
                    }
                }, cancelled::get);
            } catch (InterruptedIOException e) {
                error = "";
            } catch (IOException | RuntimeException e) {
                PackageService.warn("modpack export failed", e);
                error = String.valueOf(e.getMessage());
            }
            if (error != null) {
                try {
                    DocumentsContract.deleteDocument(app.getContentResolver(), uri);
                } catch (Exception ignored) {
                    // a partial file the user can delete
                }
            }
            String why = error;
            ui.post(() -> {
                progress.dismiss();
                if (a.isFinishing() || a.isDestroyed()) return;
                if (why != null) {
                    if (!why.isEmpty()) failed(a, why);
                    return;
                }
                new CustomAlertDialog(a)
                        .setTitleText(a.getString(R.string.pkg_modpack_export_done_title))
                        .setMessage(a.getString(R.string.pkg_modpack_export_done_body, p.fileName()))
                        .setPositiveButton(a.getString(R.string.pkg_modpack_export_share), v -> share(a, uri))
                        .setNegativeButton(a.getString(R.string.confirm), null)
                        .show();
            });
        });
    }

    private static void share(Activity a, Uri uri) {
        Intent send = new Intent(Intent.ACTION_SEND)
                .setType("application/octet-stream")
                .putExtra(Intent.EXTRA_STREAM, uri)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            a.startActivity(Intent.createChooser(send, a.getString(R.string.pkg_modpack_export_share)));
        } catch (RuntimeException e) {
            failed(a, String.valueOf(e.getMessage()));
        }
    }
}
