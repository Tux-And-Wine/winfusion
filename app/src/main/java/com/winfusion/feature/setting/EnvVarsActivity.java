package com.winfusion.feature.setting;

import android.content.res.Configuration;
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
import androidx.fragment.app.DialogFragment;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.checkbox.MaterialCheckBox;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.divider.MaterialDivider;
import com.google.android.material.textview.MaterialTextView;
import com.winfusion.R;
import com.winfusion.core.env.EnvVars;
import com.winfusion.core.env.EnvVarPresets;
import com.winfusion.databinding.ActivityEnvVarsBinding;
import com.winfusion.databinding.ListItemEnvVarBinding;
import com.winfusion.dialog.WrappedDialogFragment;
import com.winfusion.feature.manager.Container;
import com.winfusion.feature.manager.ContainerManager;
import com.winfusion.feature.manager.Shortcut;
import com.winfusion.feature.manager.ShortcutManager;
import com.winfusion.feature.setting.dialog.EnvVarEditDialogFragment;
import com.winfusion.feature.setting.dialog.EnvVarImportDialogFragment;
import com.winfusion.feature.setting.key.SettingWrapper;
import com.winfusion.utils.LaunchMode;
import com.winfusion.utils.TextUtils;
import com.winfusion.utils.UiUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

public class EnvVarsActivity extends AppCompatActivity {

    public static final String EXTRA_MODE = "mode";
    public static final String EXTRA_UUID = "uuid";

    private static final String EDIT_DIALOG_TAG = "env_var_edit_dialog";
    private static final String IMPORT_DIALOG_TAG = "env_var_import";

    /** 面板宽度上限：屏幕宽度的 2/3。 */
    private static final float PANEL_MAX_WIDTH_RATIO = 2f / 3f;
    /** 面板高度上限：屏幕高度的 45%，超出后内部滚动。 */
    private static final float PANEL_MAX_HEIGHT_RATIO = 0.45f;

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

        getOnBackPressedDispatcher().addCallback(this, new androidx.activity.OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                handleExit();
            }
        });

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
            if (item.getItemId() == R.id.action_import) {
                pickImportSource();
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
            // 同名变量再加一遍会变成两行，而保存时 EnvVars 是 LinkedHashMap，
            // 只有最后一条能留下 —— 界面上看着加成功了，实际前面那条被悄悄吃掉。
            if (adapter.hasName(name, -1)) {
                UiUtils.showShortToast(this, getString(R.string.env_var_exists));
                return;
            }
            adapter.add(name, value);
            updateEmptyState();
        });
        fragment.show(getSupportFragmentManager(), EDIT_DIALOG_TAG);
    }

    private boolean isEditDialogShowing() {
        return getSupportFragmentManager().findFragmentByTag(EDIT_DIALOG_TAG) != null;
    }

    /**
     * 选择要导入的容器。
     * <p>
     * 列出除自己以外的全部容器。快捷方式那一侧没有「自己的容器」可排除，就列全部。
     * </p>
     */
    private void pickImportSource() {
        if (binding == null || adapter == null || isEditDialogShowing()
                || isImportDialogShowing())
            return;

        String selfUuid = container == null ? null : container.getUUID();
        List<Container> sources = new ArrayList<>();
        for (Container candidate : ContainerManager.getInstance().getContainers()) {
            if (selfUuid != null && selfUuid.equals(candidate.getUUID()))
                continue;
            sources.add(candidate);
        }
        if (sources.isEmpty()) {
            UiUtils.showShortToast(this, getString(R.string.env_var_import_no_container));
            return;
        }

        // 显示容器名而不是 UUID：这页只有用户自己分得清哪台是哪台。
        CharSequence[] labels = new CharSequence[sources.size()];
        for (int i = 0; i < sources.size(); i++)
            labels[i] = containerDisplayName(sources.get(i));

        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.env_var_import_source)
                .setItems(labels, (dialog, which) -> importFrom(sources.get(which)))
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private boolean isImportDialogShowing() {
        return getSupportFragmentManager().findFragmentByTag(IMPORT_DIALOG_TAG) != null;
    }

    /**
     * 把来源容器的变量合并进来。
     * <p>
     * 不重名的直接加进来；重名的先列出来让用户决定用哪一边的值 —— 直接覆盖会把
     * 用户在当前容器里调好的参数抹掉，直接跳过又让人以为导入成功了。
     * </p>
     *
     * @param source 来源容器
     */
    private void importFrom(@NonNull Container source) {
        if (adapter == null)
            return;

        EnvVars incoming = new EnvVars(
                new SettingWrapper(source.getConfig()).getContainerEnvVars());
        if (incoming.isEmpty()) {
            UiUtils.showShortToast(this, getString(R.string.env_var_import_empty));
            return;
        }

        List<String> newNames = new ArrayList<>();
        List<String> newValues = new ArrayList<>();
        List<String> conflictNames = new ArrayList<>();
        List<String> currentValues = new ArrayList<>();
        List<String> incomingValues = new ArrayList<>();

        for (String name : incoming) {
            String value = incoming.get(name);
            int index = adapter.indexOf(name);
            if (index >= 0) {
                conflictNames.add(name);
                currentValues.add(adapter.getValue(index));
                incomingValues.add(value);
            } else {
                newNames.add(name);
                newValues.add(value);
            }
        }

        // 先给清单再落改动：新增的也列出来。只列冲突、其余悄悄加进去的话，
        // 用户点完确定回到列表才发现多了几条，反而更困惑。
        EnvVarImportDialogFragment dialog = EnvVarImportDialogFragment.newInstance(
                containerDisplayName(source), newNames, newValues,
                conflictNames, currentValues, incomingValues);
        dialog.setOnImportListener(overwriteNames ->
                applyImport(newNames, newValues, conflictNames, incomingValues, overwriteNames));
        dialog.show(getSupportFragmentManager(), IMPORT_DIALOG_TAG);
    }

    /**
     * 把预览里确认过的变量写进列表。
     *
     * @param newNames       新增的变量名
     * @param newValues      与 newNames 一一对应的值
     * @param conflictNames  两边都有的变量名
     * @param incomingValues 与 conflictNames 一一对应的来源值
     * @param overwriteNames 用户选择覆盖的变量名
     */
    private void applyImport(@NonNull List<String> newNames, @NonNull List<String> newValues,
                             @NonNull List<String> conflictNames,
                             @NonNull List<String> incomingValues,
                             @NonNull Set<String> overwriteNames) {
        if (adapter == null)
            return;

        int applied = 0;
        for (int i = 0; i < newNames.size(); i++) {
            adapter.add(newNames.get(i), newValues.get(i));
            applied++;
        }
        for (int i = 0; i < conflictNames.size(); i++) {
            if (!overwriteNames.contains(conflictNames.get(i)))
                continue;
            int index = adapter.indexOf(conflictNames.get(i));
            if (index < 0)
                continue;
            adapter.update(index, conflictNames.get(i), incomingValues.get(i));
            applied++;
        }
        updateEmptyState();
        UiUtils.showShortToast(this, getString(R.string.env_var_import_done, applied));
    }

    /**
     * 容器在选择列表与对话框标题里的显示名。
     * <p>
     * 名字为空（配置被手改过）时退回 UUID 前 8 位，免得出现一行空白。
     * </p>
     */
    @NonNull
    private static String containerDisplayName(@NonNull Container container) {
        String name = new SettingWrapper(container.getConfig()).getContainerInfoName();
        if (!name.isEmpty())
            return name;
        String uuid = container.getUUID();
        return uuid.substring(0, Math.min(8, uuid.length()));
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
        fragment.setEnvVarEditListener((newName, newValue) -> {
            // 改名撞上另一行同样是重复：那条会被这一条覆盖掉。
            if (adapter.hasName(newName, position)) {
                UiUtils.showShortToast(this, getString(R.string.env_var_exists));
                return;
            }
            adapter.update(position, newName.trim(), newValue.trim());
        });
        fragment.show(getSupportFragmentManager(), EDIT_DIALOG_TAG);
    }

    private void showPresetPanel(int position, @NonNull View anchor) {
        if (binding == null || adapter == null || isEditDialogShowing() || isPresetPopupShowing())
            return;
        if (position < 0 || position >= adapter.getItemCount())
            return;
        String name = adapter.getName(position);
        String value = adapter.getValue(position);
        EnvVarPresets.Preset preset = EnvVarPresets.find(name);
        if (preset == null || preset.values.isEmpty()) {
            openEditDialog(position);
            return;
        }

        View content = getLayoutInflater().inflate(R.layout.popup_env_var_presets, null);
        LinearLayout container = content.findViewById(R.id.container_presets);

        if (preset.multi) {
            addMultiOptions(container, position, name, value, preset);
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

    private void addMultiOptions(@NonNull LinearLayout container, int position,
                                 @NonNull String name, @NonNull String value,
                                 @NonNull EnvVarPresets.Preset preset) {
        List<String> selected = splitPresetValue(value, preset.separator);
        List<MaterialCheckBox> boxes = new ArrayList<>();
        for (String optionValue : preset.values) {
            View row = getLayoutInflater()
                    .inflate(R.layout.list_item_preset_option_multi, container, false);
            MaterialCheckBox checkBox = row.findViewById(R.id.checkbox_option);
            MaterialTextView text = row.findViewById(R.id.text_option);
            text.setText(optionValue);
            checkBox.setChecked(selected.contains(optionValue));
            checkBox.setOnCheckedChangeListener((button, isChecked) ->
                    applyMultiSelection(position, name, preset, boxes));
            row.setOnClickListener(v -> checkBox.toggle());
            boxes.add(checkBox);
            container.addView(row);
        }
    }

    /**
     * 勾选状态变化时立即生效：收集所有勾选项，按分隔符拼接后写回列表，
     * 无需额外的确认按钮：勾选即生效。
     */
    private void applyMultiSelection(int position, @NonNull String name,
                                     @NonNull EnvVarPresets.Preset preset,
                                     @NonNull List<MaterialCheckBox> boxes) {
        List<String> checked = new ArrayList<>();
        for (int i = 0; i < boxes.size(); i++) {
            if (boxes.get(i).isChecked())
                checked.add(preset.values.get(i));
        }
        String joined = checked.isEmpty() ? "" : String.join(preset.separator, checked);
        adapter.update(position, name, joined);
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

        int screenWidth = getResources().getDisplayMetrics().widthPixels;
        int screenHeight = getResources().getDisplayMetrics().heightPixels;
        int panelWidth = Math.min(naturalWidth, (int) (screenWidth * PANEL_MAX_WIDTH_RATIO));
        int maxHeight = (int) (screenHeight * PANEL_MAX_HEIGHT_RATIO);

        // 以 maxHeight 为 AT_MOST 约束重新测量，让 ScrollView 收缩并在内部滚动，
        // 避免选项内容超过面板高度时被截断。
        content.measure(
                View.MeasureSpec.makeMeasureSpec(panelWidth, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(maxHeight, View.MeasureSpec.AT_MOST));
        int panelHeight = content.getMeasuredHeight();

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

    @Override
    public void onConfigurationChanged(@NonNull Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        dismissPresetPopup();
        for (androidx.fragment.app.Fragment fragment : getSupportFragmentManager().getFragments()) {
            if (fragment instanceof DialogFragment dialogFragment)
                dialogFragment.dismissAllowingStateLoss();
        }
    }

    private void updateEmptyState() {
        if (binding == null || adapter == null)
            return;
        binding.textEmpty.setVisibility(adapter.getItemCount() == 0 ? View.VISIBLE : View.GONE);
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

        /**
         * 判断某个变量名是否已经在列表里。
         *
         * <p>按原名比较（区分大小写）：容器里的环境变量名本来就区分大小写，
         * 预设表里 {@code mesa_glthread} 与小写的 {@code vblank_mode} 都是正式名字。
         * </p>
         *
         * @param name 待查的变量名
         * @param ignorePosition 忽略这一行（编辑时排除它自己），没有则传 -1
         * @return 已存在返回 true
         */
        boolean hasName(@NonNull String name, int ignorePosition) {
            int index = indexOf(name);
            return index >= 0 && index != ignorePosition;
        }

        /**
         * 按变量名找行号（区分大小写）。
         *
         * @param name 变量名
         * @return 行号；不存在返回 -1
         */
        int indexOf(@NonNull String name) {
            String target = TextUtils.collapseLineBreaks(name).trim();
            if (target.isEmpty())
                return -1;
            for (int i = 0; i < names.size(); i++) {
                if (names.get(i).equals(target))
                    return i;
            }
            return -1;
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
