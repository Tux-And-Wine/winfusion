package com.winfusion.activity;

import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.text.Editable;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.EditText;
import android.widget.ScrollView;

import androidx.activity.OnBackPressedCallback;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.winfusion.R;
import com.winfusion.core.box64.Box64RcManager;
import com.winfusion.core.box64.Box64RcSection;
import com.winfusion.core.box64.Box64RunControlFile;
import com.winfusion.core.box64.Box64RunControlFileParser;
import com.winfusion.core.box64.EnvItem;
import com.winfusion.core.box64.exception.Box64ProfileBadFormatException;
import com.winfusion.databinding.ActivityBox64RcEditorBinding;
import com.winfusion.databinding.ItemBox64RcParamBinding;
import com.winfusion.databinding.ItemBox64RcSectionBinding;
import com.winfusion.utils.FileUtils;
import com.winfusion.utils.SimpleTextWatcher;
import com.winfusion.utils.UiUtils;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Box64 配置文件（box64rc）编辑页。
 *
 * <p>页面上按顺序列出程序段，每段一个段名和若干参数行。参数名带有 {@code box64_env_vars.json}
 * 里的候选，只负责填名字，值由用户自己输入。保存时按规范 INI 写回，文件名称在创建或导入时
 * 已经确定，这里只读显示。</p>
 */
public class Box64RcEditorActivity extends AppCompatActivity {

    private static final String EXTRA_NAME = "name";

    private ActivityBox64RcEditorBinding binding;
    private final List<SectionViews> sections = new ArrayList<>();
    private String[] knownKeys = new String[0];
    private String fileName = "";
    private boolean dirty;
    private boolean initializing;

    private final SimpleTextWatcher dirtyWatcher = new SimpleTextWatcher() {
        @Override
        public void afterTextChanged(@NonNull Editable s) {
            markDirty();
        }
    };

    /**
     * 创建进入编辑页的 Intent。
     *
     * @param context 上下文
     * @param name    配置文件名称；已存在则读取并编辑，不存在则按新建处理
     * @return Intent
     */
    @NonNull
    public static Intent createIntent(@NonNull Context context, @NonNull String name) {
        Intent intent = new Intent(context, Box64RcEditorActivity.class);
        intent.putExtra(EXTRA_NAME, name);
        return intent;
    }

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        fileName = getIntent().getStringExtra(EXTRA_NAME);
        if (fileName == null || fileName.trim().isEmpty()) {
            finish();
            return;
        }
        Box64RcManager.Entry entry = Box64RcManager.find(this, fileName);
        String content = entry == null ? "" : entry.content();

        binding = ActivityBox64RcEditorBinding.inflate(getLayoutInflater());
        setContentView(binding.getRoot());
        UiUtils.setActivityNotFullscreen(this);

        setupAppbar();
        setupBackPress();
        knownKeys = loadKnownKeys();

        initializing = true;
        if (!showContent(content)) {
            initializing = false;
            return;
        }
        initializing = false;
        dirty = false;
    }

    private void setupAppbar() {
        binding.layoutAppbar.textTitle.setText(R.string.box64_rc_edit);
        binding.layoutAppbar.textDescription.setText(fileName);
        binding.layoutAppbar.toolbar.setNavigationOnClickListener(v -> handleBack());
        binding.layoutAppbar.toolbar.inflateMenu(R.menu.menu_box64_rc_editor);
        binding.layoutAppbar.toolbar.setOnMenuItemClickListener(item -> {
            if (item.getItemId() == R.id.action_save) {
                save();
                return true;
            }
            return false;
        });
        binding.buttonAddSection.setOnClickListener(v -> addNewSection());
    }

    private void setupBackPress() {
        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                handleBack();
            }
        });
    }

    private boolean showContent(@NonNull String content) {
        Box64RunControlFile rcfile;
        try {
            rcfile = Box64RunControlFileParser.parse(content);
        } catch (Box64ProfileBadFormatException e) {
            UiUtils.showShortToast(this, R.string.box64_rc_read_failed);
            finish();
            return false;
        }
        List<Box64RcSection> parsed = rcfile.getSections();
        if (parsed.isEmpty()) {
            // 新建文件给一个最常见的 [*] 段和一个空参数行，直接就能填。
            addSectionView(new Box64RcSection("*"), true);
        } else {
            for (Box64RcSection section : parsed)
                addSectionView(section, section.getItems().isEmpty());
        }
        return true;
    }

    @NonNull
    private String[] loadKnownKeys() {
        try {
            String json = FileUtils.readTextFromAssets(this, "builtin/box64_env_vars.json");
            JSONArray array = new JSONArray(json);
            List<String> keys = new ArrayList<>();
            for (int i = 0; i < array.length(); i++) {
                JSONObject object = array.getJSONObject(i);
                String name = object.optString("name", "");
                if (!name.isEmpty())
                    keys.add(name);
            }
            return keys.toArray(new String[0]);
        } catch (IOException | JSONException | RuntimeException e) {
            return new String[0];
        }
    }

    @NonNull
    private SectionViews addSectionView(@NonNull Box64RcSection section,
                                        boolean prefillFirstParam) {
        ItemBox64RcSectionBinding sectionBinding = ItemBox64RcSectionBinding.inflate(
                LayoutInflater.from(this), binding.layoutSections, false);
        sectionBinding.editSectionName.setText(section.getName());
        sectionBinding.editSectionName.addTextChangedListener(dirtyWatcher);

        SectionViews views = new SectionViews(sectionBinding, section.getComment());
        sections.add(views);
        binding.layoutSections.addView(sectionBinding.getRoot());

        sectionBinding.buttonRemoveSection.setOnClickListener(v -> removeSection(views));
        sectionBinding.buttonAddParam.setOnClickListener(v -> {
            addParamView(views, null, true);
            markDirty();
        });

        for (EnvItem item : section.getItems())
            addParamView(views, item, false);
        if (section.getItems().isEmpty() && prefillFirstParam)
            addParamView(views, null, false);
        return views;
    }

    private void addNewSection() {
        Box64RcSection section = new Box64RcSection("");
        SectionViews views = addSectionView(section, true);
        markDirty();
        views.binding.editSectionName.requestFocus();
        scrollToBottom();
    }

    private void addParamView(@NonNull SectionViews section, @Nullable EnvItem item,
                              boolean focusKey) {
        ItemBox64RcParamBinding paramBinding = ItemBox64RcParamBinding.inflate(
                LayoutInflater.from(this), section.binding.layoutParams, false);
        if (knownKeys.length > 0)
            paramBinding.editParamKey.setSimpleItems(knownKeys);
        if (item != null) {
            paramBinding.editParamKey.setText(item.getKey());
            paramBinding.editParamValue.setText(item.getValue());
        }
        paramBinding.editParamKey.addTextChangedListener(dirtyWatcher);
        paramBinding.editParamValue.addTextChangedListener(dirtyWatcher);

        ParamViews param = new ParamViews(paramBinding, item == null ? "" : item.getComment());
        section.params.add(param);
        section.binding.layoutParams.addView(paramBinding.getRoot());
        paramBinding.buttonRemoveParam.setOnClickListener(v -> removeParam(section, param));
        if (focusKey)
            paramBinding.editParamKey.requestFocus();
    }

    private void removeSection(@NonNull SectionViews section) {
        binding.layoutSections.removeView(section.binding.getRoot());
        sections.remove(section);
        markDirty();
    }

    private void removeParam(@NonNull SectionViews section, @NonNull ParamViews param) {
        section.binding.layoutParams.removeView(param.binding.getRoot());
        section.params.remove(param);
        markDirty();
    }

    private void markDirty() {
        if (!initializing)
            dirty = true;
    }

    private void scrollToBottom() {
        if (binding == null)
            return;
        ScrollView scroll = binding.scrollContent;
        scroll.post(() -> scroll.fullScroll(View.FOCUS_DOWN));
    }

    private void handleBack() {
        if (!dirty) {
            finish();
            return;
        }
        new MaterialAlertDialogBuilder(this)
                .setMessage(R.string.box64_rc_need_save)
                .setPositiveButton(R.string.save, (dialog, which) -> save())
                .setNegativeButton(R.string.box64_rc_discard,
                        (dialog, which) -> {
                            dirty = false;
                            finish();
                        })
                .setNeutralButton(android.R.string.cancel, null)
                .show();
    }

    private void save() {
        if (binding == null)
            return;
        Box64RunControlFile rcfile = collect();
        if (rcfile == null)
            return;
        String content = Box64RunControlFileParser.format(rcfile);
        try {
            Box64RcManager.save(this, fileName, content);
            dirty = false;
            UiUtils.showShortToast(this, R.string.box64_rc_saved);
            finish();
        } catch (IOException | RuntimeException e) {
            UiUtils.showShortToast(this, R.string.box64_rc_save_failed);
        }
    }

    /**
     * 从界面收集模型并校验。
     *
     * @return 校验通过的模型；校验失败时已提示并返回 null
     */
    @Nullable
    private Box64RunControlFile collect() {
        Box64RunControlFile rcfile = new Box64RunControlFile();
        Set<String> sectionNames = new HashSet<>();

        for (SectionViews section : sections) {
            String sectionName = textOf(section.binding.editSectionName).trim();
            // 用户习惯按 box64rc 的写法带上方括号；这里收掉外层括号，存的是段名本身。
            if (sectionName.length() >= 2 && sectionName.startsWith("[")
                    && sectionName.endsWith("]"))
                sectionName = sectionName.substring(1, sectionName.length() - 1).trim();
            if (sectionName.isEmpty()) {
                UiUtils.showShortToast(this, R.string.box64_rc_section_required);
                section.binding.editSectionName.requestFocus();
                return null;
            }
            if (sectionName.indexOf(']') >= 0 || sectionName.indexOf('#') >= 0
                    || sectionName.indexOf('\n') >= 0 || sectionName.indexOf('\r') >= 0) {
                UiUtils.showShortToast(this, R.string.box64_rc_section_invalid);
                section.binding.editSectionName.requestFocus();
                return null;
            }
            if (!sectionNames.add(sectionName.toLowerCase(Locale.ENGLISH))) {
                UiUtils.showShortToast(this,
                        getString(R.string.box64_rc_section_duplicate, sectionName));
                section.binding.editSectionName.requestFocus();
                return null;
            }

            Box64RcSection modelSection = new Box64RcSection(sectionName);
            modelSection.setComment(section.comment);
            Set<String> keys = new HashSet<>();

            for (ParamViews param : section.params) {
                String key = textOf(param.binding.editParamKey).trim();
                String value = textOf(param.binding.editParamValue).trim();
                if (key.isEmpty() && value.isEmpty())
                    continue;
                if (key.isEmpty()) {
                    UiUtils.showShortToast(this, R.string.box64_rc_key_required);
                    param.binding.editParamKey.requestFocus();
                    return null;
                }
                if (!isValidKey(key)) {
                    UiUtils.showShortToast(this, R.string.box64_rc_key_invalid);
                    param.binding.editParamKey.requestFocus();
                    return null;
                }
                if (value.indexOf('#') >= 0 || value.indexOf('\n') >= 0
                        || value.indexOf('\r') >= 0) {
                    UiUtils.showShortToast(this, R.string.box64_rc_value_invalid);
                    param.binding.editParamValue.requestFocus();
                    return null;
                }
                if (!keys.add(key)) {
                    UiUtils.showShortToast(this,
                            getString(R.string.box64_rc_key_duplicate, key));
                    param.binding.editParamKey.requestFocus();
                    return null;
                }
                EnvItem item = new EnvItem(key, value);
                item.setComment(param.comment);
                modelSection.addItem(item);
            }

            if (!modelSection.getItems().isEmpty())
                rcfile.addSection(modelSection);
        }

        if (rcfile.getSections().isEmpty()) {
            UiUtils.showShortToast(this, R.string.box64_rc_empty_error);
            return null;
        }
        return rcfile;
    }

    private static boolean isValidKey(@NonNull String key) {
        for (int i = 0; i < key.length(); i++) {
            char c = key.charAt(i);
            if (Character.isWhitespace(c) || c == '=' || c == '#')
                return false;
        }
        return true;
    }

    @NonNull
    private static String textOf(@NonNull EditText editText) {
        Editable text = editText.getText();
        return text == null ? "" : text.toString();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        binding = null;
        sections.clear();
    }

    private static final class SectionViews {
        final ItemBox64RcSectionBinding binding;
        final String comment;
        final List<ParamViews> params = new ArrayList<>();

        SectionViews(@NonNull ItemBox64RcSectionBinding binding, @NonNull String comment) {
            this.binding = binding;
            this.comment = comment;
        }
    }

    private static final class ParamViews {
        final ItemBox64RcParamBinding binding;
        final String comment;

        ParamViews(@NonNull ItemBox64RcParamBinding binding, @NonNull String comment) {
            this.binding = binding;
            this.comment = comment;
        }
    }
}
