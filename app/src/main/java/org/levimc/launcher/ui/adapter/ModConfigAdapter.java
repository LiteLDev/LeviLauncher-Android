package org.levimc.launcher.ui.adapter;

import android.content.Context;
import android.text.InputType;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.Spinner;
import android.widget.Switch;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.core.content.ContextCompat;
import androidx.recyclerview.widget.RecyclerView;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonPrimitive;

import org.levimc.launcher.R;
import org.levimc.launcher.core.mods.config.ConfigEditor;
import org.levimc.launcher.core.mods.config.ConfigReport;
import org.levimc.launcher.core.mods.config.JsonValues;
import org.levimc.launcher.ui.dialogs.LauncherDialogBuilder;
import org.levimc.launcher.util.PersonalizationManager;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The tree of a configuration file: objects and arrays that expand, and strings, numbers, booleans and (in JSON)
 * null that are edited in place. The title and the description of a value are the schema's; a value with a
 * validation error is red. An edit that would add an error is refused, and the reason is shown.
 */
public class ModConfigAdapter extends RecyclerView.Adapter<ModConfigAdapter.ConfigViewHolder> {
    /** Told of what the user does. */
    public interface Listener {
        /** The tree changed. */
        void onChanged();
    }

    private static final String[] TYPES = {"string", "number", "boolean", "object", "array", "null"};

    private final ConfigEditor editor;
    private final Listener listener;
    private final List<Row> rows = new ArrayList<>();
    private final Set<String> collapsed = new HashSet<>();

    public ModConfigAdapter(ConfigEditor editor, Listener listener) {
        this.editor = editor;
        this.listener = listener;
        rebuild();
    }

    public ConfigEditor getEditor() {
        return editor;
    }

    @NonNull
    @Override
    public ConfigViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View view = LayoutInflater.from(parent.getContext()).inflate(R.layout.item_mod_config_node, parent, false);
        return new ConfigViewHolder(view);
    }

    @Override
    public void onBindViewHolder(@NonNull ConfigViewHolder holder, int position) {
        holder.bind(rows.get(position));
    }

    @Override
    public int getItemCount() {
        return rows.size();
    }

    private void rebuild() {
        rows.clear();
        JsonElement root = editor.root();
        if (root.isJsonObject() || root.isJsonArray()) {
            addChildren(new ArrayList<>(), root, 0);
        } else {
            rows.add(new Row(new ArrayList<>(), "", root, 0, false));
        }
    }

    private void addChildren(List<String> path, JsonElement container, int depth) {
        if (container.isJsonObject()) {
            for (Map.Entry<String, JsonElement> e : container.getAsJsonObject().entrySet()) {
                addRow(child(path, e.getKey()), e.getKey(), e.getValue(), depth, false);
            }
        } else if (container.isJsonArray()) {
            JsonArray a = container.getAsJsonArray();
            for (int i = 0; i < a.size(); i++) addRow(child(path, String.valueOf(i)), String.valueOf(i), a.get(i), depth, true);
        }
    }

    private void addRow(List<String> path, String key, JsonElement value, int depth, boolean inArray) {
        Row row = new Row(path, key, value, depth, inArray);
        rows.add(row);
        if ((value.isJsonObject() || value.isJsonArray()) && !collapsed.contains(row.pointer)) {
            addChildren(path, value, depth + 1);
        }
    }

    private static List<String> child(List<String> path, String token) {
        List<String> p = new ArrayList<>(path);
        p.add(token);
        return p;
    }

    private void refresh() {
        rebuild();
        notifyDataSetChanged();
        listener.onChanged();
    }

    /** Shows why an edit was not taken, and puts the views back. */
    private void refuse(Context context, ConfigEditor.Outcome outcome) {
        String message;
        switch (outcome.problem) {
            case TOML_NULL: message = context.getString(R.string.mod_config_toml_no_null); break;
            case EXISTS: message = context.getString(R.string.mod_config_name_exists, outcome.name); break;
            case EMPTY_NAME: message = context.getString(R.string.mod_config_name_empty); break;
            case READ_ONLY: message = context.getString(R.string.mod_config_read_only_message); break;
            case SCHEMA: message = outcome.reason; break;
            default: message = context.getString(R.string.mod_config_edit_failed);
        }
        showMessage(context, context.getString(R.string.mod_config_change_rejected), message);
        notifyDataSetChanged();
    }

    private void showMessage(Context context, String title, String message) {
        new LauncherDialogBuilder(context)
                .setTitle(title)
                .setMessage(message)
                .setPositiveButton(R.string.dialog_positive_ok, null)
                .show();
    }

    private void take(Context context, ConfigEditor.Outcome outcome) {
        if (outcome.taken) refresh();
        else refuse(context, outcome);
    }

    private static String typeLabel(Context context, String type) {
        switch (type) {
            case "number": return context.getString(R.string.mod_config_type_number);
            case "boolean": return context.getString(R.string.mod_config_type_boolean);
            case "object": return context.getString(R.string.mod_config_type_object);
            case "array": return context.getString(R.string.mod_config_type_array);
            case "null": return context.getString(R.string.mod_config_type_null);
            default: return context.getString(R.string.mod_config_type_string);
        }
    }

    private List<String> typesFor() {
        List<String> types = new ArrayList<>();
        for (String t : TYPES) {
            if (t.equals("null") && editor.isToml()) continue;
            types.add(t);
        }
        return types;
    }

    /** A value of another type, from a value: the text of a scalar is kept where it means something. */
    private static JsonElement convert(JsonElement v, String type) {
        String text = v.isJsonPrimitive() ? v.getAsString() : "";
        switch (type) {
            case "number": return JsonValues.validNumber(text) ? JsonValues.number(text) : new JsonPrimitive(0);
            case "boolean": return new JsonPrimitive("true".equals(text));
            case "string": return new JsonPrimitive(v.isJsonPrimitive() ? text : "");
            default: return ConfigEditor.newValue(type, "");
        }
    }

    private void changeType(Context context, Row row) {
        List<String> types = typesFor();
        String[] labels = new String[types.size()];
        for (int i = 0; i < labels.length; i++) labels[i] = typeLabel(context, types.get(i));
        new LauncherDialogBuilder(context)
                .setTitle(R.string.mod_config_change_type)
                .setItems(labels, (d, which) -> {
                    String type = types.get(which);
                    if (!type.equals(ConfigEditor.typeOf(row.value))) take(context, editor.set(row.path, convert(row.value, type)));
                })
                .setNegativeButton(R.string.dialog_negative_cancel, null)
                .show();
    }

    /** Asks for a new member of an object, or a new element of an array, and adds it. */
    private void addEntry(Context context, List<String> path, JsonElement container) {
        boolean member = container.isJsonObject();
        float d = context.getResources().getDisplayMetrics().density;
        LinearLayout form = new LinearLayout(context);
        form.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) (20 * d);
        form.setPadding(pad, (int) (8 * d), pad, 0);

        EditText name = new EditText(context);
        name.setSingleLine(true);
        name.setHint(R.string.mod_config_member_name);
        if (member) form.addView(name);

        List<String> types = typesFor();
        Spinner spinner = new Spinner(context);
        List<String> labels = new ArrayList<>();
        for (String t : types) labels.add(typeLabel(context, t));
        ArrayAdapter<String> labelAdapter = new ArrayAdapter<>(context, R.layout.spinner_item, labels);
        labelAdapter.setDropDownViewResource(R.layout.spinner_dropdown_item);
        spinner.setAdapter(labelAdapter);
        form.addView(spinner);

        EditText value = new EditText(context);
        value.setSingleLine(true);
        value.setHint(R.string.mod_config_value_hint);
        form.addView(value);
        Switch flag = new Switch(context);
        flag.setVisibility(View.GONE);
        form.addView(flag);

        spinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                String type = types.get(position);
                value.setVisibility(type.equals("string") || type.equals("number") ? View.VISIBLE : View.GONE);
                value.setInputType(type.equals("number")
                        ? InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL | InputType.TYPE_NUMBER_FLAG_SIGNED
                        : InputType.TYPE_CLASS_TEXT);
                flag.setVisibility(type.equals("boolean") ? View.VISIBLE : View.GONE);
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {
            }
        });

        new LauncherDialogBuilder(context)
                .setTitle(member ? R.string.mod_config_add_member : R.string.mod_config_add_item)
                .setView(form)
                .setPositiveButton(R.string.add, (dialog, which) -> {
                    String type = types.get(spinner.getSelectedItemPosition());
                    String text = type.equals("boolean") ? String.valueOf(flag.isChecked()) : value.getText().toString();
                    JsonElement created = ConfigEditor.newValue(type, text);
                    if (created == null) {
                        showMessage(context, context.getString(R.string.mod_config_change_rejected),
                                context.getString(R.string.mod_config_invalid_number, text));
                        return;
                    }
                    take(context, member
                            ? editor.addMember(path, name.getText().toString(), created)
                            : editor.addElement(path, created));
                })
                .setNegativeButton(R.string.dialog_negative_cancel, null)
                .show();
    }

    class ConfigViewHolder extends RecyclerView.ViewHolder {
        private final LinearLayout container;
        private final TextView title;
        private final TextView subtitle;
        private final TextView error;
        private final TextView meta;
        private final LinearLayout controls;

        ConfigViewHolder(@NonNull View itemView) {
            super(itemView);
            container = itemView.findViewById(R.id.node_container);
            title = itemView.findViewById(R.id.node_title);
            subtitle = itemView.findViewById(R.id.node_subtitle);
            error = itemView.findViewById(R.id.node_error);
            meta = itemView.findViewById(R.id.node_meta);
            controls = itemView.findViewById(R.id.node_controls);
        }

        void bind(Row row) {
            Context context = itemView.getContext();
            float density = context.getResources().getDisplayMetrics().density;
            container.setPadding((int) (4 * density) + row.depth * (int) (12 * density), (int) (8 * density),
                    (int) (4 * density), (int) (8 * density));
            ConfigReport report = editor.report();
            boolean container = row.value.isJsonObject() || row.value.isJsonArray();
            List<ConfigReport.Issue> own = report.at(row.pointer);
            boolean invalid = !own.isEmpty() || container && report.hasErrorBelow(row.pointer);

            String schemaTitle = report.titles.get(row.pointer);
            title.setText(schemaTitle != null ? schemaTitle : label(context, row));
            title.setTextColor(ContextCompat.getColor(context, invalid ? R.color.error : R.color.on_surface));
            String description = report.descriptions.get(row.pointer);
            subtitle.setText(description);
            subtitle.setVisibility(description == null ? View.GONE : View.VISIBLE);
            if (own.isEmpty()) {
                error.setVisibility(View.GONE);
            } else {
                error.setText(own.get(0).message);
                error.setVisibility(View.VISIBLE);
            }
            String metaText = meta(context, row, schemaTitle != null);
            meta.setText(metaText);
            meta.setVisibility(metaText.isEmpty() ? View.GONE : View.VISIBLE);
            controls.removeAllViews();

            PersonalizationManager pm = new PersonalizationManager(context);
            pm.applyGlassToView(itemView);
            pm.applyAccentToView(itemView, context);

            if (editor.isReadOnly(row.path)) {
                addValueText(row.value.isJsonPrimitive() ? row.value.getAsString() : row.value.toString());
                return;
            }
            JsonElement v = row.value;
            if (v.isJsonObject() || v.isJsonArray()) {
                addAddButton(row);
                addExpandButton(row);
            } else if (v.isJsonNull()) {
                addValueText("null");
            } else if (v.getAsJsonPrimitive().isBoolean()) {
                addSwitch(row);
            } else {
                addEditText(row, v.getAsJsonPrimitive().isNumber());
            }
            addMenu(row);
        }

        private String label(Context context, Row row) {
            if (row.path.isEmpty()) return context.getString(R.string.mod_config_value);
            if (row.parentIsArray()) return context.getString(R.string.mod_config_item_label, String.valueOf(Integer.parseInt(row.key) + 1));
            return row.key;
        }

        private String meta(Context context, Row row, boolean showKey) {
            StringBuilder b = new StringBuilder();
            if (showKey && !row.parentIsArray() && !row.path.isEmpty()) b.append(row.key);
            String count = null;
            if (row.value.isJsonArray()) {
                int n = row.value.getAsJsonArray().size();
                count = context.getResources().getQuantityString(R.plurals.mod_config_items_count, n, n);
            } else if (row.value.isJsonObject()) {
                int n = row.value.getAsJsonObject().size();
                count = context.getResources().getQuantityString(R.plurals.mod_config_items_count, n, n);
            }
            if (count != null) b.append(b.length() > 0 ? " · " : "").append(count);
            return b.toString();
        }

        private void addValueText(String text) {
            TextView value = new TextView(itemView.getContext());
            value.setText(text);
            value.setTextColor(ContextCompat.getColor(itemView.getContext(), R.color.text_secondary));
            value.setTextSize(13);
            controls.addView(value);
        }

        private void addExpandButton(Row row) {
            Context context = itemView.getContext();
            float density = context.getResources().getDisplayMetrics().density;
            boolean expanded = !collapsed.contains(row.pointer);
            ImageButton button = new ImageButton(context);
            button.setImageResource(R.drawable.ic_arrow_down);
            button.setColorFilter(ContextCompat.getColor(context, R.color.text_secondary));
            button.setBackgroundResource(android.R.drawable.list_selector_background);
            button.setRotation(expanded ? 0f : -90f);
            button.setContentDescription(context.getString(expanded ? R.string.mod_config_collapse : R.string.mod_config_expand));
            int size = (int) (32 * density);
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(size, size);
            params.setMarginStart((int) (4 * density));
            button.setLayoutParams(params);
            int pad = (int) (8 * density);
            button.setPadding(pad, pad, pad, pad);
            button.setOnClickListener(v -> {
                if (expanded) collapsed.add(row.pointer);
                else collapsed.remove(row.pointer);
                rebuild();
                notifyDataSetChanged();
            });
            controls.addView(button);
        }

        private void addAddButton(Row row) {
            Context context = itemView.getContext();
            float density = context.getResources().getDisplayMetrics().density;
            ImageButton button = new ImageButton(context);
            button.setImageResource(R.drawable.ic_add);
            button.setColorFilter(ContextCompat.getColor(context, R.color.text_secondary));
            button.setBackgroundResource(android.R.drawable.list_selector_background);
            button.setContentDescription(context.getString(R.string.add));
            int size = (int) (32 * density);
            button.setLayoutParams(new LinearLayout.LayoutParams(size, size));
            int pad = (int) (6 * density);
            button.setPadding(pad, pad, pad, pad);
            button.setOnClickListener(v -> addEntry(context, row.path, row.value));
            controls.addView(button);
        }

        private void addMenu(Row row) {
            Context context = itemView.getContext();
            float density = context.getResources().getDisplayMetrics().density;
            ImageButton button = new ImageButton(context);
            button.setImageResource(R.drawable.ic_more_vert);
            button.setColorFilter(ContextCompat.getColor(context, R.color.text_secondary));
            button.setBackgroundResource(android.R.drawable.list_selector_background);
            int size = (int) (32 * density);
            button.setLayoutParams(new LinearLayout.LayoutParams(size, size));
            int pad = (int) (6 * density);
            button.setPadding(pad, pad, pad, pad);
            button.setOnClickListener(v -> {
                PopupMenu menu = new PopupMenu(context, button);
                menu.getMenu().add(0, 1, 0, R.string.mod_config_change_type);
                if (!row.path.isEmpty()) menu.getMenu().add(0, 2, 1, R.string.remove);
                menu.setOnMenuItemClickListener(item -> {
                    if (item.getItemId() == 1) changeType(context, row);
                    else take(context, editor.remove(row.path));
                    return true;
                });
                menu.show();
            });
            controls.addView(button);
        }

        private void addSwitch(Row row) {
            Switch switchView = new Switch(itemView.getContext());
            switchView.setChecked(row.value.getAsBoolean());
            switchView.setOnCheckedChangeListener((view, checked) -> {
                if (checked != row.value.getAsBoolean()) take(itemView.getContext(), editor.set(row.path, new JsonPrimitive(checked)));
            });
            new PersonalizationManager(itemView.getContext()).applyAccentToView(switchView, itemView.getContext());
            controls.addView(switchView);
        }

        private void addEditText(Row row, boolean numeric) {
            Context context = itemView.getContext();
            float density = context.getResources().getDisplayMetrics().density;
            EditText editText = new EditText(context);
            editText.setSingleLine(true);
            editText.setMinWidth((int) (160 * density));
            editText.setMinHeight((int) (36 * density));
            editText.setTextSize(13);
            editText.setTextColor(ContextCompat.getColor(context, R.color.on_surface));
            editText.setBackgroundResource(R.drawable.bg_spinner_outline);
            int h = (int) (12 * density), v = (int) (4 * density);
            editText.setPadding(h, v, h, v);
            editText.setInputType(numeric
                    ? InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL | InputType.TYPE_NUMBER_FLAG_SIGNED
                    : InputType.TYPE_CLASS_TEXT);
            String current = row.value.getAsString();
            editText.setText(current);
            editText.setOnFocusChangeListener((view, hasFocus) -> {
                if (!hasFocus) commit(row, editText.getText().toString(), numeric, current);
            });
            editText.setOnEditorActionListener((view, actionId, event) -> {
                editText.clearFocus();
                return true;
            });
            controls.addView(editText);
        }

        private void commit(Row row, String text, boolean numeric, String current) {
            if (text.equals(current)) return;
            Context context = itemView.getContext();
            if (numeric) {
                if (!JsonValues.validNumber(text)) {
                    showMessage(context, context.getString(R.string.mod_config_change_rejected),
                            context.getString(R.string.mod_config_invalid_number, text));
                    notifyDataSetChanged();
                    return;
                }
                take(context, editor.set(row.path, JsonValues.number(text)));
            } else {
                take(context, editor.set(row.path, new JsonPrimitive(text)));
            }
        }
    }

    /** A line of the tree. */
    static final class Row {
        final List<String> path;
        final String pointer;
        final String key;
        final JsonElement value;
        final int depth;
        /** Whether the value is an element of an array, as its key is then an index. */
        final boolean inArray;

        Row(List<String> path, String key, JsonElement value, int depth, boolean inArray) {
            this.path = path;
            this.pointer = ConfigEditor.pointer(path);
            this.key = key;
            this.value = value;
            this.depth = depth;
            this.inArray = inArray;
        }

        boolean parentIsArray() {
            return inArray;
        }
    }
}
