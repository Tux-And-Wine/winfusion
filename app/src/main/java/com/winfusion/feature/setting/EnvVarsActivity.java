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

import com.winfusion.R;
import com.winfusion.core.env.EnvVars;
import com.winfusion.databinding.ActivityEnvVarsBinding;
import com.winfusion.databinding.ListItemEnvVarBinding;
import com.winfusion.feature.manager.Container;
import com.winfusion.feature.manager.ContainerManager;
import com.winfusion.feature.manager.Shortcut;
import com.winfusion.feature.manager.ShortcutManager;
import com.winfusion.feature.setting.key.SettingWrapper;
import com.winfusion.utils.LaunchMode;
import com.winfusion.utils.UiUtils;

import java.util.ArrayList;
import java.util.List;

public class EnvVarsActivity extends AppCompatActivity {

    public static final String EXTRA_MODE = "mode";
    public static final String EXTRA_UUID = "uuid";

    private ActivityEnvVarsBinding binding;
    private EnvVarsAdapter adapter;
    private SettingWrapper settingWrapper;
    private Container container;
    private Shortcut shortcut;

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
        binding.layoutAppbar.toolbar.setOnClickListener(v -> finish());
        binding.layoutAppbar.toolbar.inflateMenu(R.menu.menu_env_vars);
        binding.layoutAppbar.toolbar.setOnMenuItemClickListener(item -> {
            if (item.getItemId() == R.id.action_add) {
                adapter.add("", "");
                updateEmptyState();
                return true;
            }
            return false;
        });
    }

    private void setupList() {
        adapter = new EnvVarsAdapter(new EnvVars(settingWrapper.getContainerEnvVars()));
        binding.listEnvVars.setAdapter(adapter);
        binding.listEnvVars.setLayoutManager(new LinearLayoutManager(this));
        updateEmptyState();
    }

    private void updateEmptyState() {
        binding.textEmpty.setVisibility(adapter.getItemCount() == 0 ? View.VISIBLE : View.GONE);
    }

    @Override
    public void onBackPressed() {
        save();
        super.onBackPressed();
    }

    @Override
    protected void onStop() {
        super.onStop();
        save();
    }

    private void save() {
        if (settingWrapper == null)
            return;
        for (int i = 0; i < binding.listEnvVars.getChildCount(); i++) {
            View child = binding.listEnvVars.getChildAt(i);
            RecyclerView.ViewHolder viewHolder = binding.listEnvVars.getChildViewHolder(child);
            if (viewHolder instanceof EnvVarsAdapter.Holder holder)
                holder.commit();
        }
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
                names.add(name);
                values.add(envVars.get(name));
            }
        }

        void add(@NonNull String name, @NonNull String value) {
            names.add(name);
            values.add(value);
            notifyItemInserted(names.size() - 1);
        }

        @NonNull
        EnvVars collect() {
            EnvVars envVars = new EnvVars();
            for (int i = 0; i < names.size(); i++) {
                String name = names.get(i).trim();
                String value = values.get(i).trim();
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
                itemBinding.editName.setText(names.get(position));
                itemBinding.editValue.setText(values.get(position));
                itemBinding.editName.setOnFocusChangeListener((v, hasFocus) -> {
                    if (!hasFocus)
                        names.set(position, itemBinding.editName.getText().toString());
                });
                itemBinding.editValue.setOnFocusChangeListener((v, hasFocus) -> {
                    if (!hasFocus)
                        values.set(position, itemBinding.editValue.getText().toString());
                });
                itemBinding.buttonRemove.setOnClickListener(v -> {
                    names.remove(position);
                    values.remove(position);
                    notifyItemRemoved(position);
                    notifyItemRangeChanged(position, getItemCount());
                    updateEmptyState();
                });
            }

            void commit() {
                int position = getBindingAdapterPosition();
                if (position == RecyclerView.NO_POSITION)
                    return;
                names.set(position, itemBinding.editName.getText().toString());
                values.set(position, itemBinding.editValue.getText().toString());
            }
        }
    }
}
