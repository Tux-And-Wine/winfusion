package com.winfusion.activity;

import android.net.Uri;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.winfusion.R;
import com.winfusion.core.box64.Box64RcManager;
import com.winfusion.core.box64.Box64RunControlFile;
import com.winfusion.core.box64.Box64RunControlFileParser;
import com.winfusion.core.box64.exception.Box64ProfileBadFormatException;
import com.winfusion.databinding.ActivityBox64RcManagerBinding;
import com.winfusion.databinding.ListItemBox64RcBinding;
import com.winfusion.dialog.Box64RcNameDialog;
import com.winfusion.utils.UiUtils;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * Box64 配置文件（box64rc）管理页。
 *
 * <p>只列出用户导入或新建的自定义文件；内置选项不在这里，容器设置里的选择行负责选。
 * 行点击进入编辑，行尾提供导出与删除；顶部提供导入与新建。</p>
 */
public class Box64RcManagerActivity extends AppCompatActivity {

    private ActivityBox64RcManagerBinding binding;
    private FileAdapter adapter;

    private final ActivityResultLauncher<String[]> importLauncher = registerForActivityResult(
            new ActivityResultContracts.OpenDocument(), this::onImportResult);

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        binding = ActivityBox64RcManagerBinding.inflate(getLayoutInflater());
        setContentView(binding.getRoot());
        UiUtils.setActivityNotFullscreen(this);

        setupAppbar();
        setupList();
    }

    private void setupAppbar() {
        binding.layoutAppbar.textTitle.setText(R.string.manage_box64_rc);
        binding.layoutAppbar.textDescription.setVisibility(View.GONE);
        binding.layoutAppbar.toolbar.setNavigationOnClickListener(v -> finish());
        binding.layoutAppbar.toolbar.inflateMenu(R.menu.menu_box64_rc_manager);
        binding.layoutAppbar.toolbar.setOnMenuItemClickListener(item -> {
            if (item.getItemId() == R.id.action_import) {
                importLauncher.launch(new String[]{"*/*"});
                return true;
            }
            if (item.getItemId() == R.id.action_new) {
                createNew();
                return true;
            }
            return false;
        });
    }

    private void setupList() {
        adapter = new FileAdapter();
        binding.listFiles.setLayoutManager(new LinearLayoutManager(this));
        binding.listFiles.setAdapter(adapter);
    }

    @Override
    protected void onResume() {
        super.onResume();
        refresh();
    }

    private void refresh() {
        if (binding == null || adapter == null)
            return;
        List<Box64RcManager.Entry> entries = Box64RcManager.list(this);
        adapter.setEntries(entries);
        binding.textEmpty.setVisibility(entries.isEmpty() ? View.VISIBLE : View.GONE);
        binding.listFiles.setVisibility(entries.isEmpty() ? View.GONE : View.VISIBLE);
    }

    private void createNew() {
        Box64RcNameDialog.promptForName(this, "", name -> startActivity(
                Box64RcEditorActivity.createIntent(this, name)));
    }

    private void openEditor(@NonNull Box64RcManager.Entry entry) {
        startActivity(Box64RcEditorActivity.createIntent(this, entry.name()));
    }

    private void onImportResult(@Nullable Uri uri) {
        if (uri == null)
            return;
        Box64RcManager.Entry entry;
        try {
            entry = Box64RcManager.readFromUri(this, uri);
        } catch (IOException | Box64ProfileBadFormatException e) {
            UiUtils.showShortToast(this, R.string.box64_rc_import_failed);
            return;
        }
        Box64RcNameDialog.confirmAndRenameIfConflict(this, entry.name(), finalName -> {
            try {
                Box64RcManager.save(this, finalName, entry.content());
                refresh();
                UiUtils.showShortToast(this, R.string.box64_rc_imported);
            } catch (IOException e) {
                UiUtils.showShortToast(this, R.string.box64_rc_import_failed);
            }
        });
    }

    private void export(@NonNull Box64RcManager.Entry entry) {
        try {
            Uri uri = Box64RcManager.export(this, entry);
            UiUtils.showShortToast(this, getString(R.string.box64_rc_exported)
                    + " " + uri.getPath());
        } catch (IOException e) {
            UiUtils.showShortToast(this, R.string.box64_rc_export_failed);
        }
    }

    private void confirmDelete(@NonNull Box64RcManager.Entry entry) {
        new MaterialAlertDialogBuilder(this)
                .setMessage(getString(R.string.box64_rc_delete_confirm, entry.name()))
                .setPositiveButton(R.string.delete, (dialog, which) -> {
                    try {
                        Box64RcManager.delete(this, entry.name());
                        refresh();
                    } catch (IOException e) {
                        UiUtils.showShortToast(this, R.string.box64_rc_delete_failed);
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    @NonNull
    private String summaryOf(@NonNull Box64RcManager.Entry entry) {
        try {
            Box64RunControlFile rcfile = Box64RunControlFileParser.parse(entry.content());
            return getString(R.string.box64_rc_section_count, rcfile.getSections().size());
        } catch (Box64ProfileBadFormatException e) {
            return getString(R.string.box64_rc_section_count, 0);
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        binding = null;
        adapter = null;
    }

    private final class FileAdapter extends RecyclerView.Adapter<FileAdapter.Holder> {

        private final List<Box64RcManager.Entry> entries = new ArrayList<>();

        void setEntries(@NonNull List<Box64RcManager.Entry> list) {
            entries.clear();
            entries.addAll(list);
            notifyDataSetChanged();
        }

        @NonNull
        @Override
        public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            return new Holder(ListItemBox64RcBinding.inflate(
                    LayoutInflater.from(parent.getContext()), parent, false));
        }

        @Override
        public void onBindViewHolder(@NonNull Holder holder, int position) {
            holder.bind(entries.get(position));
        }

        @Override
        public int getItemCount() {
            return entries.size();
        }

        private final class Holder extends RecyclerView.ViewHolder {

            private final ListItemBox64RcBinding itemBinding;

            Holder(@NonNull ListItemBox64RcBinding itemBinding) {
                super(itemBinding.getRoot());
                this.itemBinding = itemBinding;
            }

            void bind(@NonNull Box64RcManager.Entry entry) {
                itemBinding.textName.setText(entry.name());
                itemBinding.textSummary.setText(summaryOf(entry));
                itemBinding.getRoot().setOnClickListener(v -> openEditor(entry));
                itemBinding.buttonExport.setOnClickListener(v -> export(entry));
                itemBinding.buttonDelete.setOnClickListener(v -> confirmDelete(entry));
            }
        }
    }
}
