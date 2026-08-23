package com.winfusion.feature.setting;

import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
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
import java.util.List;

public class EnvVarsActivity extends AppCompatActivity {

    public static final String EXTRA_MODE = "mode";
    public static final String EXTRA_UUID = "uuid";

    private static final String EDIT_DIALOG_TAG = "env_var_edit_dialog";

    private ActivityEnvVarsBinding binding;
    private EnvVarsAdapter adapter;
    private SettingWrapper settingWrapper;
    private Container container;
    private Shortcut shortcut;
    private boolean needSave = false;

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
                        openEditDialog(getBindingAdapterPosition()));
            }
        }
    }
}
