package com.winfusion.feature.setting;

import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.os.Bundle;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.PopupWindow;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.button.MaterialButton;
import com.google.android.material.checkbox.MaterialCheckBox;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.divider.MaterialDivider;
import com.google.android.material.textview.MaterialTextView;
import com.winfusion.R;
import com.winfusion.core.env.EnvVars;
import com.winfusion.databinding.ActivityEnvVarsBinding;
import com.winfusion.databinding.ListItemEnvVarBinding;
import com.winfusion.dialog.WrappedDialogFragment;
import com.winfusion.feature.manager.Container;
import com.winfusion.feature.manager.ContainerManager;
import com.winfusion.feature.manager.Shortcut;
import com.winfusion.feature.manager.ShortcutManager;
import com.winfusion.feature.setting.dialog.EnvVarEditDialogFragment;
import com.winfusion.feature.setting.key.SettingWrapper;
import com.winfusion.utils.LaunchMode;
import com.winfusion.utils.TextUtils;
import com.winfusion.utils.UiUtils;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

public class EnvVarsActivity extends AppCompatActivity {

    public static final String EXTRA_MODE = "mode";
    public static final String EXTRA_UUID = "uuid";

    private static final String EDIT_DIALOG_TAG = "env_var_edit_dialog";

    /** 面板宽度上限：屏幕宽度的 2/3。 */
    private static final float PANEL_MAX_WIDTH_RATIO = 2f / 3f;
    /** 面板高度上限：屏幕高度的 45%，超出后内部滚动。 */
    private static final float PANEL_MAX_HEIGHT_RATIO = 0.45f;

    /**
     * 单个变量的预设配置。
     * <p>
     * 直接列出该变量的默认值与全部可选预设值，一目了然、便于维护；
     * 不要依赖布尔切换之类的隐式规则，新增/修改预设只需改动 {@link #PRESET_VALUES} 表。
     * </p>
     * <ul>
     *     <li>{@code multi=false}：单选，点击某个预设直接生效。</li>
     *     <li>{@code multi=true}：多选，可勾选多个预设，按 {@code separator} 拼接后确定生效。</li>
     * </ul>
     */
    private static final class EnvVarPreset {

        @NonNull
        private final String name;
        @NonNull
        private final String defaultValue;
        @NonNull
        private final List<String> values;
        /** 是否支持多选。 */
        private final boolean multi;
        /** 多选时的分隔符（单选时为空）。 */
        @NonNull
        private final String separator;

        EnvVarPreset(@NonNull String name, @NonNull String defaultValue,
                     @NonNull List<String> values, boolean multi, @NonNull String separator) {
            this.name = name;
            this.defaultValue = defaultValue;
            this.values = values;
            this.multi = multi;
            this.separator = separator;
        }
    }

    /** 代码中写死的预设配置表：每个变量的默认值与全部预设值。 */
    private static final List<EnvVarPreset> PRESET_VALUES = Arrays.asList(
            new EnvVarPreset("vblank_mode", "0", Arrays.asList("0", "1", "2", "3"), false, ""),
            new EnvVarPreset("WINEESYNC", "1", Arrays.asList("0", "1"), false, ""),
            new EnvVarPreset("WINEFSYNC", "0", Arrays.asList("0", "1"), false, ""),
            new EnvVarPreset("mesa_glthread", "true", Arrays.asList("true", "false"), false, ""),
            new EnvVarPreset("MESA_SHADER_CACHE_DISABLE", "false", Arrays.asList("false", "true"), false, ""),
            new EnvVarPreset("MESA_NO_ERROR", "1", Arrays.asList("1", "0"), false, ""),
            new EnvVarPreset("MANGOHUD", "1", Arrays.asList("1", "0"), false, ""),
            new EnvVarPreset("TU_DEBUG", "sysmem,noconform",
                    Arrays.asList("sysmem", "gmem", "nobin", "forcebin", "noubwc", "nolrz",
                            "flushall", "syncdraw", "rast_order", "noconform", "startup", "nir",
                            "nofsdt", "layout", "nomultipos", "nolrzfc", "perf", "perfcc",
                            "push_consts_per_stage", "unaligned_store", "log_skip_gmem_ops",
                            "dynamic", "bos", "3d_load", "fdm", "rd"),
                    true, ",")
    );

    private ActivityEnvVarsBinding binding;
    private EnvVarsAdapter adapter;
    private SettingWrapper settingWrapper;
    private Container container;
    private Shortcut shortcut;
    private boolean needSave = false;
    private PopupWindow presetPopup;

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        binding = ActivityEnvVarsBinding.inflate(getLayoutInflater());
        setContentView(binding.getRoot());
        UiUtils.setActivityNotFullscreen(this);

        if (!setupConfig())
            return;

        setupToolbar();
        setupList();
    }

    private boolean setupConfig() {
        Bundle extras = getIntent().getExtras();
        if (extras == null)
            return false;
        LaunchMode mode = LaunchMode.valueOf(extras.getString(EXTRA_MODE));
        String uuid = extras.getString(EXTRA_UUID);
        if (uuid == null)
            return false;
        if (mode == LaunchMode.Container) {
            container = ContainerManager.getInstance().getContainerByUUID(uuid);
            if (container == null)
                return false;
            settingWrapper = new SettingWrapper(container.getConfig());
        } else if (mode == LaunchMode.Shortcut) {
            shortcut = ShortcutManager.getInstance().getShortcutByUUID(uuid);
            if (shortcut == null)
                return false;
            settingWrapper = new SettingWrapper(shortcut.getConfig());
        } else {
            return false;
        }
        return true;
    }

    private void setupToolbar() {
        binding.layoutAppbar.textTitle.setText(R.string.env_vars);
        binding.layoutAppbar.textDescription.setVisibility(View.GONE);
        binding.layoutAppbar.toolbar.setOnClickListener(v -> handleExit());
        binding.layoutAppbar.toolbar.inflateMenu(R.menu.menu_env_vars);
        binding.layoutAppbar.toolbar.setOnMenuItemClickListener(item -> {
            if (item.getItemId() == R.id.action_add) {
                addEnvVar();
                return true;
            }
            return false;
        });
    }

    private void addEnvVar() {
        if (binding == null || adapter == null || isEditDialogShowing())
            return;
        EnvVarEditDialogFragment fragment = EnvVarEditDialogFragment.newInstance("", "");
        fragment.setEnvVarEditListener((name, value) -> {
            if (adapter == null)
                return;
            adapter.add(name, value);
            updateEmptyState();
        });
        fragment.show(getSupportFragmentManager(), EDIT_DIALOG_TAG);
    }

    private boolean isEditDialogShowing() {
        return getSupportFragmentManager().findFragmentByTag(EDIT_DIALOG_TAG) != null;
    }

    private void setupList() {
        adapter = new EnvVarsAdapter(new EnvVars(settingWrapper.getContainerEnvVars()));
        binding.listEnvVars.setAdapter(adapter);
        binding.listEnvVars.setLayoutManager(new LinearLayoutManager(this));
        binding.listEnvVars.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override
            public void onScrollStateChanged(@NonNull RecyclerView recyclerView, int newState) {
                super.onScrollStateChanged(recyclerView, newState);
                dismissPresetPopup();
            }
        });
        updateEmptyState();
    }

    private void openEditDialog(int position) {
        if (adapter == null || position < 0 || position >= adapter.getItemCount())
            return;
        String name = adapter.getName(position);
        String value = adapter.getValue(position);
        EnvVarEditDialogFragment fragment =
                EnvVarEditDialogFragment.newInstance(name, value);
        fragment.setEnvVarEditListener((newName, newValue) ->
                adapter.update(position, newName.trim(), newValue.trim()));
        fragment.show(getSupportFragmentManager(), EDIT_DIALOG_TAG);
    }

    /**
     * 在 {@link #PRESET_VALUES} 表中查找变量的预设配置（不区分大小写）。
     * <p>
     * 变量未在表中登记时返回 null，此时点击该变量直接进入常规编辑对话框。
     * </p>
     */
    @Nullable
    private static EnvVarPreset findPreset(@NonNull String name) {
        for (EnvVarPreset preset : PRESET_VALUES) {
            if (preset.name.equalsIgnoreCase(name.trim()))
                return preset;
        }
        return null;
    }

    private void showPresetPanel(int position, @NonNull View anchor) {
        if (binding == null || adapter == null || isEditDialogShowing() || isPresetPopupShowing())
            return;
        if (position < 0 || position >= adapter.getItemCount())
            return;
        String name = adapter.getName(position);
        String value = adapter.getValue(position);
        EnvVarPreset preset = findPreset(name);
        if (preset == null) {
            openEditDialog(position);
            return;
        }

        View content = getLayoutInflater().inflate(R.layout.popup_env_var_presets, null);
        LinearLayout container = content.findViewById(R.id.container_presets);
        MaterialButton confirm = content.findViewById(R.id.button_confirm);

        if (preset.multi) {
            addMultiOptions(container, confirm, position, name, value, preset);
        } else {
            addSingleOptions(container, position, name, preset.values);
        }

        container.addView(new MaterialDivider(this));
        TextView custom = (TextView) getLayoutInflater()
                .inflate(R.layout.list_item_preset_option, container, false);
        custom.setText(R.string.preset_custom);
        custom.setOnClickListener(v -> {
            dismissPresetPopup();
            openEditDialog(position);
        });
        container.addView(custom);

        showPresetPopup(anchor, content);
    }

    private void addSingleOptions(@NonNull LinearLayout container, int position,
                                  @NonNull String name, @NonNull List<String> values) {
        for (String value : values) {
            TextView option = (TextView) getLayoutInflater()
                    .inflate(R.layout.list_item_preset_option, container, false);
            option.setText(value);
            option.setOnClickListener(v -> {
                dismissPresetPopup();
                adapter.update(position, name, value);
            });
            container.addView(option);
        }
    }

    private void addMultiOptions(@NonNull LinearLayout container, @NonNull MaterialButton confirm,
                                 int position, @NonNull String name, @NonNull String value,
                                 @NonNull EnvVarPreset preset) {
        List<String> selected = splitPresetValue(value, preset.separator);
        List<MaterialCheckBox> boxes = new ArrayList<>();
        for (String optionValue : preset.values) {
            View row = getLayoutInflater()
                    .inflate(R.layout.list_item_preset_option_multi, container, false);
            MaterialCheckBox checkBox = row.findViewById(R.id.checkbox_option);
            MaterialTextView text = row.findViewById(R.id.text_option);
            text.setText(optionValue);
            checkBox.setChecked(selected.contains(optionValue));
            row.setOnClickListener(v -> checkBox.toggle());
            boxes.add(checkBox);
            container.addView(row);
        }
        confirm.setVisibility(View.VISIBLE);
        confirm.setOnClickListener(v -> {
            List<String> checked = new ArrayList<>();
            for (int i = 0; i < boxes.size(); i++) {
                if (boxes.get(i).isChecked())
                    checked.add(preset.values.get(i));
            }
            String joined = checked.isEmpty() ? "" : String.join(preset.separator, checked);
            dismissPresetPopup();
            adapter.update(position, name, joined);
        });
    }

    /**
     * 按变量的分隔符拆分当前值，返回去空白的片段列表。
     *
     * @param value     当前值
     * @param separator 分隔符
     * @return 拆分后的片段
     */
    @NonNull
    private static List<String> splitPresetValue(@NonNull String value, @NonNull String separator) {
        List<String> parts = new ArrayList<>();
        if (value.isEmpty() || separator.isEmpty())
            return parts;
        for (String part : value.split(java.util.regex.Pattern.quote(separator))) {
            String trimmed = part.trim();
            if (!trimmed.isEmpty())
                parts.add(trimmed);
        }
        return parts;
    }

    private void showPresetPopup(@NonNull View anchor, @NonNull View content) {
        int unspecW = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED);
        int unspecH = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED);
        content.measure(unspecW, unspecH);
        int naturalWidth = content.getMeasuredWidth();
        int naturalHeight = content.getMeasuredHeight();

        int screenWidth = getResources().getDisplayMetrics().widthPixels;
        int screenHeight = getResources().getDisplayMetrics().heightPixels;
        int panelWidth = Math.min(naturalWidth, (int) (screenWidth * PANEL_MAX_WIDTH_RATIO));

        content.measure(View.MeasureSpec.makeMeasureSpec(panelWidth, View.MeasureSpec.EXACTLY), unspecH);
        int wrappedHeight = content.getMeasuredHeight();

        int maxHeight = (int) (screenHeight * PANEL_MAX_HEIGHT_RATIO);
        int panelHeight = Math.min(wrappedHeight, maxHeight);

        PopupWindow popup = new PopupWindow(content, panelWidth, panelHeight, true);
        popup.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        popup.setOutsideTouchable(true);
        popup.setOnDismissListener(() -> presetPopup = null);
        presetPopup = popup;

        int[] loc = new int[2];
        anchor.getLocationInWindow(loc);
        int decorWidth = getWindow().getDecorView().getWidth();
        int decorHeight = getWindow().getDecorView().getHeight();
        int x = Math.max(0, Math.min(loc[0], decorWidth - panelWidth));
        int y = loc[1] + panelHeight <= decorHeight ? loc[1] : Math.max(0, loc[1] - panelHeight);

        popup.showAtLocation(anchor, Gravity.NO_GRAVITY, x, y);
    }

    private boolean isPresetPopupShowing() {
        return presetPopup != null && presetPopup.isShowing();
    }

    private void dismissPresetPopup() {
        if (presetPopup != null) {
            presetPopup.dismiss();
            presetPopup = null;
        }
    }

    @Override
    protected void onDestroy() {
        dismissPresetPopup();
        super.onDestroy();
    }

    private void updateEmptyState() {
        if (binding == null || adapter == null)
            return;
        binding.textEmpty.setVisibility(adapter.getItemCount() == 0 ? View.VISIBLE : View.GONE);
    }

    @Override
    public void onBackPressed() {
        handleExit();
    }

    private void handleExit() {
        if (binding == null)
            return;
        if (needSave) {
            showSaveDialog();
        } else {
            finish();
        }
    }

    private void showSaveDialog() {
        if (binding == null)
            return;
        new WrappedDialogFragment(
                new MaterialAlertDialogBuilder(this)
                        .setTitle(R.string.save)
                        .setMessage(R.string.env_vars_need_save_description)
                        .setPositiveButton(R.string.yes, (dialog, which) -> {
                            save();
                            finish();
                        })
                        .setNegativeButton(R.string.no, (dialog, which) -> finish())
                        .setNeutralButton(android.R.string.cancel, null)
                        .create()
        ).show(getSupportFragmentManager(), null);
    }

    private void save() {
        if (settingWrapper == null || adapter == null)
            return;
        settingWrapper.setContainerEnvVars(adapter.collect().toString());
        if (container != null)
            container.saveConfig();
        else if (shortcut != null)
            shortcut.saveConfig();
    }

    private class EnvVarsAdapter extends RecyclerView.Adapter<EnvVarsAdapter.Holder> {

        private final List<String> names = new ArrayList<>();
        private final List<String> values = new ArrayList<>();

        EnvVarsAdapter(@NonNull EnvVars envVars) {
            for (String name : envVars) {
                names.add(TextUtils.collapseLineBreaks(name));
                values.add(TextUtils.collapseLineBreaks(envVars.get(name)));
            }
        }

        void add(@NonNull String name, @NonNull String value) {
            if (name.trim().isEmpty() && value.trim().isEmpty())
                return;
            names.add(TextUtils.collapseLineBreaks(name).trim());
            values.add(TextUtils.collapseLineBreaks(value).trim());
            needSave = true;
            notifyItemInserted(names.size() - 1);
        }

        void update(int position, @NonNull String name, @NonNull String value) {
            if (position < 0 || position >= names.size())
                return;
            String newName = TextUtils.collapseLineBreaks(name).trim();
            String newValue = TextUtils.collapseLineBreaks(value).trim();
            if (names.get(position).equals(newName) && values.get(position).equals(newValue))
                return;
            names.set(position, newName);
            values.set(position, newValue);
            needSave = true;
            notifyItemChanged(position);
        }

        void remove(int position) {
            if (position < 0 || position >= names.size())
                return;
            names.remove(position);
            values.remove(position);
            needSave = true;
            notifyItemRemoved(position);
            notifyItemRangeChanged(position, getItemCount());
            updateEmptyState();
        }

        @NonNull
        String getName(int position) {
            return position >= 0 && position < names.size() ? names.get(position) : "";
        }

        @NonNull
        String getValue(int position) {
            return position >= 0 && position < values.size() ? values.get(position) : "";
        }

        @NonNull
        EnvVars collect() {
            EnvVars envVars = new EnvVars();
            for (int i = 0; i < names.size(); i++) {
                String name = TextUtils.collapseLineBreaks(names.get(i)).trim();
                String value = TextUtils.collapseLineBreaks(values.get(i)).trim();
                if (name.isEmpty() || value.isEmpty())
                    continue;
                envVars.put(name, value);
            }
            return envVars;
        }

        @NonNull
        @Override
        public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            ListItemEnvVarBinding itemBinding = ListItemEnvVarBinding.inflate(
                    LayoutInflater.from(parent.getContext()), parent, false);
            return new Holder(itemBinding);
        }

        @Override
        public void onBindViewHolder(@NonNull Holder holder, int position) {
            holder.bind(position);
        }

        @Override
        public int getItemCount() {
            return names.size();
        }

        private class Holder extends RecyclerView.ViewHolder {

            private final ListItemEnvVarBinding itemBinding;

            Holder(@NonNull ListItemEnvVarBinding itemBinding) {
                super(itemBinding.getRoot());
                this.itemBinding = itemBinding;
            }

            void bind(int position) {
                itemBinding.textName.setText(names.get(position));
                itemBinding.textValue.setText(values.get(position));
                itemBinding.buttonRemove.setOnClickListener(v ->
                        remove(getBindingAdapterPosition()));
                itemBinding.getRoot().setOnClickListener(v ->
                        showPresetPanel(getBindingAdapterPosition(), itemBinding.textValue));
            }
        }
    }
}
