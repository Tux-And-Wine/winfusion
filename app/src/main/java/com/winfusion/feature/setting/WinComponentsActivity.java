package com.winfusion.feature.setting;

import android.content.res.Configuration;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;

import androidx.activity.OnBackPressedCallback;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.StringRes;
import androidx.appcompat.app.AppCompatActivity;
import androidx.fragment.app.DialogFragment;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.winfusion.R;
import com.winfusion.core.env.WinComponentsSelection;
import com.winfusion.core.registry.WinComponents;
import com.winfusion.core.registry.WinComponentsParser;
import com.winfusion.core.registry.exception.RegistryException;
import com.winfusion.databinding.ActivityWinComponentsBinding;
import com.winfusion.databinding.ListItemWinComponentBinding;
import com.winfusion.databinding.ListItemWinComponentSectionBinding;
import com.winfusion.dialog.WrappedDialogFragment;
import com.winfusion.feature.launcher.Constants;
import com.winfusion.feature.manager.Container;
import com.winfusion.feature.manager.ContainerManager;
import com.winfusion.feature.manager.Shortcut;
import com.winfusion.feature.manager.ShortcutManager;
import com.winfusion.feature.setting.key.SettingWrapper;
import com.winfusion.utils.LaunchMode;
import com.winfusion.utils.UiUtils;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * Wine 函数库设置页。
 * <p>
 * 逐个列出组件，按加载顺序选择（内建(Wine)、原装(Windows)、内建先于原装、原装先于内建）。
 * 选项只写进配置，实际的 DLL 解压/还原与注册表改写由启动流程的
 * {@link com.winfusion.feature.launcher.configure.WinComponentsConfigure} 在容器启动时完成。
 * </p>
 * <p>
 * 组件清单从 assets 里的 wincomponents.json 读取（顺序即显示顺序），按名称前缀分为
 * DirectX 与 General 两组。
 * </p>
 */
public class WinComponentsActivity extends AppCompatActivity {

    public static final String EXTRA_MODE = "mode";
    public static final String EXTRA_UUID = "uuid";

    private ActivityWinComponentsBinding binding;
    private WinComponentsAdapter adapter;
    private SettingWrapper settingWrapper;
    private Container container;
    private Shortcut shortcut;
    private boolean needSave = false;

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        binding = ActivityWinComponentsBinding.inflate(getLayoutInflater());
        setContentView(binding.getRoot());
        UiUtils.setActivityNotFullscreen(this);

        if (!setupConfig())
            return;

        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                handleExit();
            }
        });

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
        binding.layoutAppbar.textTitle.setText(R.string.win_components);
        binding.layoutAppbar.textDescription.setVisibility(View.GONE);
        binding.layoutAppbar.toolbar.setOnClickListener(v -> handleExit());
    }

    private void setupList() {
        WinComponents winComponents;
        try {
            winComponents = WinComponentsParser.parseFromAssets(
                    Constants.WINCOMPONENTS_CONFIG_ASSET, this);
        } catch (IOException | RegistryException e) {
            UiUtils.showShortToast(this, R.string.win_components_load_failed);
            finish();
            return;
        }

        adapter = new WinComponentsAdapter(winComponents,
                settingWrapper.getContainerWinComponentsSelection());
        binding.listWinComponents.setAdapter(adapter);
        binding.listWinComponents.setLayoutManager(new LinearLayoutManager(this));
    }

    @Override
    public void onConfigurationChanged(@NonNull Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        for (androidx.fragment.app.Fragment fragment : getSupportFragmentManager().getFragments()) {
            if (fragment instanceof DialogFragment dialogFragment)
                dialogFragment.dismissAllowingStateLoss();
        }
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
                        .setMessage(R.string.win_components_need_save_description)
                        .setPositiveButton(R.string.yes, (dialog, which) -> {
                            if (isFinishing())
                                return;
                            save();
                            finish();
                        })
                        .setNegativeButton(R.string.no, (dialog, which) -> {
                            if (!isFinishing())
                                finish();
                        })
                        .setNeutralButton(android.R.string.cancel, null)
                        .create()
        ).show(getSupportFragmentManager(), null);
    }

    private void save() {
        if (settingWrapper == null || adapter == null)
            return;
        settingWrapper.setContainerWinComponents(adapter.collect().toString());
        if (container != null)
            container.saveConfig();
        else if (shortcut != null)
            shortcut.saveConfig();
    }

    /** 列表行：分组标题或一个组件。 */
    private static final class Row {

        private final boolean section;
        @StringRes
        private final int titleRes;
        @Nullable
        private final String identifier;

        private Row(boolean section, int titleRes, @Nullable String identifier) {
            this.section = section;
            this.titleRes = titleRes;
            this.identifier = identifier;
        }

        @NonNull
        static Row section(@StringRes int titleRes) {
            return new Row(true, titleRes, null);
        }

        @NonNull
        static Row component(@NonNull String identifier, @StringRes int titleRes) {
            return new Row(false, titleRes, identifier);
        }
    }

    private class WinComponentsAdapter extends RecyclerView.Adapter<RecyclerView.ViewHolder> {

        private static final int TYPE_SECTION = 0;
        private static final int TYPE_COMPONENT = 1;

        private final List<Row> rows = new ArrayList<>();
        private final WinComponentsSelection selection;
        private final String[] entries;

        WinComponentsAdapter(@NonNull WinComponents winComponents,
                             @NonNull WinComponentsSelection selection) {
            this.selection = selection;
            // 下拉项按加载顺序排列（命名与 winecfg 一致）：内建(Wine)、原装(Windows)、
            // 内建先于原装、原装先于内建。中文命名见 values-zh；默认语言直接显示写入值。
            // 其中“内建先于原装”不写注册表项，等效 Wine 默认顺序，故照此命名。
            this.entries = new String[]{
                    getString(R.string.builtin_only),
                    getString(R.string.native_only),
                    getString(R.string.builtin_native),
                    getString(R.string.native_builtin)
            };

            // 与参考实现相同的分组方式：direct / x 开头的组件归 DirectX，其余归 General
            List<String> directx = new ArrayList<>();
            List<String> general = new ArrayList<>();
            for (String identifier : winComponents.getIdentifiers()) {
                if (identifier.startsWith("direct") || identifier.startsWith("x"))
                    directx.add(identifier);
                else
                    general.add(identifier);
            }

            if (!directx.isEmpty()) {
                rows.add(Row.section(R.string.directx));
                for (String identifier : directx)
                    rows.add(Row.component(identifier, getComponentTitleRes(identifier)));
            }
            if (!general.isEmpty()) {
                rows.add(Row.section(R.string.general));
                for (String identifier : general)
                    rows.add(Row.component(identifier, getComponentTitleRes(identifier)));
            }
        }

        /**
         * 按行顺序收集选择结果。清单里的组件会全部写出（未改动过的按当前显示值写）。
         */
        @NonNull
        WinComponentsSelection collect() {
            WinComponentsSelection result = new WinComponentsSelection();
            for (Row row : rows) {
                if (row.section || row.identifier == null)
                    continue;
                result.put(row.identifier, selection.getMode(row.identifier));
            }
            return result;
        }

        private void select(@NonNull String identifier,
                            @NonNull WinComponentsSelection.Mode mode) {
            if (selection.getMode(identifier) == mode)
                return;
            selection.put(identifier, mode);
            needSave = true;
        }

        @Override
        public int getItemViewType(int position) {
            return rows.get(position).section ? TYPE_SECTION : TYPE_COMPONENT;
        }

        @NonNull
        @Override
        public RecyclerView.ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            LayoutInflater inflater = LayoutInflater.from(parent.getContext());
            if (viewType == TYPE_SECTION) {
                return new SectionHolder(ListItemWinComponentSectionBinding.inflate(
                        inflater, parent, false));
            }
            return new ComponentHolder(ListItemWinComponentBinding.inflate(
                    inflater, parent, false));
        }

        @Override
        public void onBindViewHolder(@NonNull RecyclerView.ViewHolder holder, int position) {
            Row row = rows.get(position);
            if (holder instanceof SectionHolder sectionHolder)
                sectionHolder.bind(row);
            else if (holder instanceof ComponentHolder componentHolder)
                componentHolder.bind(row);
        }

        @Override
        public int getItemCount() {
            return rows.size();
        }

        private class SectionHolder extends RecyclerView.ViewHolder {

            private final ListItemWinComponentSectionBinding itemBinding;

            SectionHolder(@NonNull ListItemWinComponentSectionBinding itemBinding) {
                super(itemBinding.getRoot());
                this.itemBinding = itemBinding;
            }

            void bind(@NonNull Row row) {
                itemBinding.textSection.setText(row.titleRes);
            }
        }

        private class ComponentHolder extends RecyclerView.ViewHolder {

            private final ListItemWinComponentBinding itemBinding;

            ComponentHolder(@NonNull ListItemWinComponentBinding itemBinding) {
                super(itemBinding.getRoot());
                this.itemBinding = itemBinding;
                // 候选项固定为四种取值，适配器只设一次
                itemBinding.autoValue.setAdapter(new ArrayAdapter<>(
                        WinComponentsActivity.this, android.R.layout.simple_list_item_1, entries));
                itemBinding.autoValue.setOnItemClickListener((parent, view, position, id) -> {
                    int pos = getBindingAdapterPosition();
                    if (pos == RecyclerView.NO_POSITION)
                        return;
                    Row row = rows.get(pos);
                    if (row.section || row.identifier == null)
                        return;
                    if (position < 0 || position >= entries.length)
                        return;
                    itemBinding.autoValue.setText(entries[position], false);
                    select(row.identifier, modeOf(position));
                });
            }

            void bind(@NonNull Row row) {
                if (row.identifier == null)
                    return;
                itemBinding.textLayoutValue.setHint(row.titleRes);
                itemBinding.autoValue.setText(
                        entries[positionOf(selection.getMode(row.identifier))], false);
            }
        }
    }

    /**
     * 下拉项下标对应的实现选择（与下拉项 entries 的顺序一致）。
     */
    @NonNull
    private static WinComponentsSelection.Mode modeOf(int position) {
        return switch (position) {
            case 1 -> WinComponentsSelection.Mode.GAME;
            case 2 -> WinComponentsSelection.Mode.BUILTIN;
            case 3 -> WinComponentsSelection.Mode.NATIVE;
            default -> WinComponentsSelection.Mode.BUILTIN_ONLY;
        };
    }

    /**
     * 实现选择在下拉项中的下标（与下拉项 entries 的顺序一致）。
     */
    private static int positionOf(@NonNull WinComponentsSelection.Mode mode) {
        return switch (mode) {
            case GAME -> 1;
            case BUILTIN -> 2;
            case NATIVE -> 3;
            default -> 0;
        };
    }

    /**
     * 组件标识对应的显示名。
     */
    @StringRes
    private static int getComponentTitleRes(@NonNull String identifier) {
        return switch (identifier) {
            case "direct3d" -> R.string.direct3d;
            case "directsound" -> R.string.directsound;
            case "directmusic" -> R.string.directmusic;
            case "directshow" -> R.string.directshow;
            case "directplay" -> R.string.directplay;
            case "xaudio" -> R.string.xaudio;
            case "vcrun2005" -> R.string.vcrun2005;
            case "vcrun2010" -> R.string.vcrun2010;
            case "wmdecoder" -> R.string.wmdecoder;
            case "wfgamepad" -> R.string.wfgamepad;
            default -> android.R.string.unknownName;
        };
    }
}
