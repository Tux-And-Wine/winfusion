package com.winfusion.feature.setting;

import android.content.res.Configuration;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.activity.OnBackPressedCallback;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.fragment.app.DialogFragment;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.winfusion.R;
import com.winfusion.core.env.Drives;
import com.winfusion.databinding.ActivityDrivesBinding;
import com.winfusion.databinding.ListItemDriveBinding;
import com.winfusion.dialog.WrappedDialogFragment;
import com.winfusion.feature.manager.Container;
import com.winfusion.feature.manager.ContainerManager;
import com.winfusion.feature.manager.Shortcut;
import com.winfusion.feature.manager.ShortcutManager;
import com.winfusion.feature.setting.dialog.DriveEditDialogFragment;
import com.winfusion.feature.setting.key.SettingWrapper;
import com.winfusion.utils.LaunchMode;
import com.winfusion.utils.TextUtils;
import com.winfusion.utils.UiUtils;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

public class DrivesActivity extends AppCompatActivity {

    public static final String EXTRA_MODE = "mode";
    public static final String EXTRA_UUID = "uuid";

    private static final String EDIT_DIALOG_TAG = "drive_edit_dialog";

    private ActivityDrivesBinding binding;
    private DrivesAdapter adapter;
    private SettingWrapper settingWrapper;
    private Container container;
    private Shortcut shortcut;
    private boolean needSave = false;

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        binding = ActivityDrivesBinding.inflate(getLayoutInflater());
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
        binding.layoutAppbar.textTitle.setText(R.string.drives);
        binding.layoutAppbar.textDescription.setVisibility(View.GONE);
        binding.layoutAppbar.toolbar.setOnClickListener(v -> handleExit());
        binding.layoutAppbar.toolbar.inflateMenu(R.menu.menu_drives);
        binding.layoutAppbar.toolbar.setOnMenuItemClickListener(item -> {
            if (item.getItemId() == R.id.action_add) {
                addDrive();
                return true;
            }
            return false;
        });
    }

    private void addDrive() {
        if (binding == null || adapter == null || isEditDialogShowing())
            return;
        Set<String> usedLetters = adapter.getUsedLetters();
        DriveEditDialogFragment fragment = DriveEditDialogFragment.newInstance("", "", usedLetters);
        fragment.setDriveEditListener((letter, path) -> {
            if (adapter == null)
                return;
            if (!DriveEditDialogFragment.isLetterAllowed(letter)) {
                UiUtils.showShortToast(this, R.string.drive_letter_invalid);
                return;
            }
            if (adapter.getUsedLetters().contains(letter)) {
                UiUtils.showShortToast(this, R.string.drive_letter_duplicate);
                return;
            }
            adapter.add(letter, path);
            updateEmptyState();
        });
        fragment.show(getSupportFragmentManager(), EDIT_DIALOG_TAG);
    }

    private void openEditDialog(int position) {
        if (adapter == null || position < 0 || position >= adapter.getItemCount())
            return;
        String letter = adapter.getLetter(position);
        String path = adapter.getPath(position);
        DriveEditDialogFragment fragment =
                DriveEditDialogFragment.newInstance(letter, path, adapter.getUsedLetters());
        fragment.setDriveEditListener((newLetter, newPath) -> {
            if (adapter == null)
                return;
            adapter.update(position, newLetter, newPath);
        });
        fragment.show(getSupportFragmentManager(), EDIT_DIALOG_TAG);
    }

    private boolean isEditDialogShowing() {
        return getSupportFragmentManager().findFragmentByTag(EDIT_DIALOG_TAG) != null;
    }

    private void setupList() {
        adapter = new DrivesAdapter(new Drives(settingWrapper.getContainerDrives()));
        binding.listDrives.setAdapter(adapter);
        binding.listDrives.setLayoutManager(new LinearLayoutManager(this));
        updateEmptyState();
    }

    private void updateEmptyState() {
        if (binding == null || adapter == null)
            return;
        binding.textEmpty.setVisibility(adapter.getItemCount() == 0 ? View.VISIBLE : View.GONE);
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
                        .setMessage(R.string.drives_need_save_description)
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
                paths.add(TextUtils.collapseLineBreaks(drives.get(letter)));
            }
        }

        void add(@NonNull String letter, @NonNull String path) {
            if (letter.trim().isEmpty() && path.trim().isEmpty())
                return;
            letters.add(letter.trim().toUpperCase(Locale.ENGLISH));
            paths.add(TextUtils.collapseLineBreaks(path).trim());
            needSave = true;
            notifyItemInserted(letters.size() - 1);
        }

        void update(int position, @NonNull String letter, @NonNull String path) {
            if (position < 0 || position >= letters.size())
                return;
            String newLetter = letter.trim().toUpperCase(Locale.ENGLISH);
            String newPath = TextUtils.collapseLineBreaks(path).trim();
            if (letters.get(position).equals(newLetter) && paths.get(position).equals(newPath))
                return;
            if (!DriveEditDialogFragment.isLetterAllowed(newLetter)) {
                UiUtils.showShortToast(DrivesActivity.this, R.string.drive_letter_invalid);
                return;
            }
            if (!letters.get(position).equals(newLetter) && getUsedLetters().contains(newLetter)) {
                UiUtils.showShortToast(DrivesActivity.this, R.string.drive_letter_duplicate);
                return;
            }
            letters.set(position, newLetter);
            paths.set(position, newPath);
            needSave = true;
            notifyItemChanged(position);
        }

        void remove(int position) {
            if (position < 0 || position >= letters.size())
                return;
            letters.remove(position);
            paths.remove(position);
            needSave = true;
            notifyItemRemoved(position);
            notifyItemRangeChanged(position, getItemCount());
            updateEmptyState();
        }

        @NonNull
        String getLetter(int position) {
            return position >= 0 && position < letters.size() ? letters.get(position) : "";
        }

        @NonNull
        String getPath(int position) {
            return position >= 0 && position < paths.size() ? paths.get(position) : "";
        }

        @NonNull
        Set<String> getUsedLetters() {
            Set<String> used = new LinkedHashSet<>();
            for (String letter : letters) {
                if (!letter.isEmpty())
                    used.add(letter);
            }
            return used;
        }

        @NonNull
        Drives collect() {
            Drives drives = new Drives();
            for (int i = 0; i < letters.size(); i++) {
                String letter = letters.get(i).trim().toUpperCase(Locale.ENGLISH);
                String path = TextUtils.collapseLineBreaks(paths.get(i)).trim();
                if (letter.isEmpty() || path.isEmpty())
                    continue;
                if (!DriveEditDialogFragment.isLetterAllowed(letter))
                    continue;
                drives.put(letter, path);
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
                String letter = letters.get(position);
                itemBinding.textLetter.setText(letter + ":");
                itemBinding.textPath.setText(paths.get(position));
                itemBinding.buttonRemove.setOnClickListener(v -> {
                    int pos = getBindingAdapterPosition();
                    if (pos != RecyclerView.NO_POSITION)
                        remove(pos);
                });
                itemBinding.getRoot().setOnClickListener(v -> {
                    int pos = getBindingAdapterPosition();
                    if (pos != RecyclerView.NO_POSITION)
                        openEditDialog(pos);
                });
            }
        }
    }
}
