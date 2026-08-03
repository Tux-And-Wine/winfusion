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
import com.winfusion.core.env.Drives;
import com.winfusion.databinding.ActivityDrivesBinding;
import com.winfusion.databinding.ListItemDriveBinding;
import com.winfusion.feature.manager.Container;
import com.winfusion.feature.manager.ContainerManager;
import com.winfusion.feature.manager.Shortcut;
import com.winfusion.feature.manager.ShortcutManager;
import com.winfusion.feature.setting.key.SettingWrapper;
import com.winfusion.utils.LaunchMode;
import com.winfusion.utils.UiUtils;

import java.util.ArrayList;
import java.util.List;

public class DrivesActivity extends AppCompatActivity {

    public static final String EXTRA_MODE = "mode";
    public static final String EXTRA_UUID = "uuid";

    private ActivityDrivesBinding binding;
    private DrivesAdapter adapter;
    private SettingWrapper settingWrapper;
    private Container container;
    private Shortcut shortcut;

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        binding = ActivityDrivesBinding.inflate(getLayoutInflater());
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
        binding.layoutAppbar.textTitle.setText(R.string.drives);
        binding.layoutAppbar.textDescription.setVisibility(View.GONE);
        binding.layoutAppbar.toolbar.setOnClickListener(v -> finish());
        binding.layoutAppbar.toolbar.inflateMenu(R.menu.menu_drives);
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
        adapter = new DrivesAdapter(new Drives(settingWrapper.getContainerDrives()));
        binding.listDrives.setAdapter(adapter);
        binding.listDrives.setLayoutManager(new LinearLayoutManager(this));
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
        for (int i = 0; i < binding.listDrives.getChildCount(); i++) {
            View child = binding.listDrives.getChildAt(i);
            RecyclerView.ViewHolder viewHolder = binding.listDrives.getChildViewHolder(child);
            if (viewHolder instanceof DrivesAdapter.Holder holder)
                holder.commit();
        }
        settingWrapper.setContainerDrives(adapter.collect().toString());
        if (container != null)
            container.saveConfig();
        else if (shortcut != null)
            shortcut.saveConfig();
    }

    private class DrivesAdapter extends RecyclerView.Adapter<DrivesAdapter.Holder> {

        private final List<String> letters = new ArrayList<>();
        private final List<String> paths = new ArrayList<>();

        DrivesAdapter(@NonNull Drives drives) {
            for (String letter : drives) {
                letters.add(letter);
                paths.add(drives.get(letter));
            }
        }

        void add(@NonNull String letter, @NonNull String path) {
            letters.add(letter);
            paths.add(path);
            notifyItemInserted(letters.size() - 1);
        }

        @NonNull
        Drives collect() {
            Drives drives = new Drives();
            for (int i = 0; i < letters.size(); i++) {
                String letter = letters.get(i).trim();
                String path = paths.get(i).trim();
                if (letter.isEmpty() || path.isEmpty())
                    continue;
                drives.put(letter.toUpperCase(), path);
            }
            return drives;
        }

        @NonNull
        @Override
        public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            ListItemDriveBinding itemBinding = ListItemDriveBinding.inflate(
                    LayoutInflater.from(parent.getContext()), parent, false);
            return new Holder(itemBinding);
        }

        @Override
        public void onBindViewHolder(@NonNull Holder holder, int position) {
            holder.bind(position);
        }

        @Override
        public int getItemCount() {
            return letters.size();
        }

        private class Holder extends RecyclerView.ViewHolder {

            private final ListItemDriveBinding itemBinding;

            Holder(@NonNull ListItemDriveBinding itemBinding) {
                super(itemBinding.getRoot());
                this.itemBinding = itemBinding;
            }

            void bind(int position) {
                itemBinding.editLetter.setText(letters.get(position));
                itemBinding.editPath.setText(paths.get(position));
                itemBinding.editLetter.setOnFocusChangeListener((v, hasFocus) -> {
                    if (!hasFocus)
                        letters.set(position, itemBinding.editLetter.getText().toString());
                });
                itemBinding.editPath.setOnFocusChangeListener((v, hasFocus) -> {
                    if (!hasFocus)
                        paths.set(position, itemBinding.editPath.getText().toString());
                });
                itemBinding.buttonRemove.setOnClickListener(v -> {
                    letters.remove(position);
                    paths.remove(position);
                    notifyItemRemoved(position);
                    notifyItemRangeChanged(position, getItemCount());
                    updateEmptyState();
                });
            }

            void commit() {
                int position = getBindingAdapterPosition();
                if (position == RecyclerView.NO_POSITION)
                    return;
                letters.set(position, itemBinding.editLetter.getText().toString());
                paths.set(position, itemBinding.editPath.getText().toString());
            }
        }
    }
}
