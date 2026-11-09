package com.winfusion.dialog;

import android.app.Dialog;
import android.os.Bundle;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TableLayout;
import android.widget.TableRow;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.StringRes;
import androidx.fragment.app.DialogFragment;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.textview.MaterialTextView;
import com.winfusion.R;
import com.winfusion.core.adrenotools.AdrenoToolsDriver;
import com.winfusion.core.soundfont.SoundFontInfo;
import com.winfusion.core.wfp.Wfp;
import com.winfusion.core.wfp.WfpType;
import com.winfusion.databinding.DialogContentDetailsBinding;
import com.winfusion.utils.DialogSizeUtils;
import com.winfusion.utils.TextUtils;
import com.winfusion.utils.UiUtils;

public class ContentDetailsDialogFragment extends DialogFragment {

    private DialogContentDetailsBinding binding;
    private ContentDetailsDialogFragmentArgs args;
    private SoundFontInfo sfi = null;
    private Wfp wfp = null;
    private WfpType builtinType = null;
    private String builtinName = null;
    private AdrenoToolsDriver.Meta adrenoTools = null;
    private Runnable positiveCallback = null;
    private Runnable negativeCallback = null;

    public ContentDetailsDialogFragment() {
        super();
    }

    public ContentDetailsDialogFragment(@NonNull SoundFontInfo sfi, @Nullable Runnable positiveCallback,
                                        @Nullable Runnable negativeCallback) {

        this.sfi = sfi;
        this.positiveCallback = positiveCallback;
        this.negativeCallback = negativeCallback;
    }

    public ContentDetailsDialogFragment(@NonNull Wfp wfp, @Nullable Runnable positiveCallback,
                                        @Nullable Runnable negativeCallback) {

        this.wfp = wfp;
        this.positiveCallback = positiveCallback;
        this.negativeCallback = negativeCallback;
    }

    /**
     * 内置组件（随 APK 打包，没有 info.json）的只读详情。
     */
    public ContentDetailsDialogFragment(@NonNull WfpType builtinType, @Nullable String builtinName,
                                        @Nullable Runnable positiveCallback,
                                        @Nullable Runnable negativeCallback) {

        this.builtinType = builtinType;
        this.builtinName = builtinName;
        this.positiveCallback = positiveCallback;
        this.negativeCallback = negativeCallback;
    }

    /**
     * 已导入的 adrenotools 驱动详情，内容取自包内 {@code meta.json}。
     */
    public ContentDetailsDialogFragment(@NonNull AdrenoToolsDriver.Meta meta,
                                        @Nullable Runnable positiveCallback,
                                        @Nullable Runnable negativeCallback) {

        this.adrenoTools = meta;
        this.positiveCallback = positiveCallback;
        this.negativeCallback = negativeCallback;
    }

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        args = ContentDetailsDialogFragmentArgs.fromBundle(getArguments());

        if (sfi == null && wfp == null && builtinType == null && adrenoTools == null)
            dismissAllowingStateLoss();
    }

    @NonNull
    @Override
    public Dialog onCreateDialog(@Nullable Bundle savedInstanceState) {
        binding = DialogContentDetailsBinding.inflate(getLayoutInflater());

        MaterialAlertDialogBuilder builder = new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.details)
                .setView(binding.getRoot());

        int positiveBtn = args.getPositiveBtn() == -1 ? android.R.string.ok : args.getPositiveBtn();
        int negativeBtn = args.getNegativeBtn() == -1 ? android.R.string.cancel : args.getNegativeBtn();

        builder.setPositiveButton(positiveBtn, (dialog, which) -> {
            if (positiveCallback != null)
                positiveCallback.run();
        });

        if (negativeCallback != null) {
            builder.setNegativeButton(negativeBtn, (dialog, which) -> negativeCallback.run());
            builder.setCancelable(false);
            setCancelable(false);
        }

        return builder.create();
    }

    @Override
    public void onStart() {
        super.onStart();
        DialogSizeUtils.fitToScreen(this);
    }

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container,
                             @Nullable Bundle savedInstanceState) {

        if (sfi != null)
            setupSoundfontUi();
        else if (wfp != null)
            setupWfpUi();
        else if (builtinType != null)
            setupBuiltinUi();
        else if (adrenoTools != null)
            setupAdrenoToolsUi();

        return binding.getRoot();
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        binding = null;
        sfi = null;
        wfp = null;
        builtinType = null;
        builtinName = null;
        adrenoTools = null;
    }

    private void setupSoundfontUi() {
        addRow(R.string.name, sfi.getName());
        addRow(R.string.sound_engine, sfi.getSoundEngine());
        addRow(R.string.version, version(sfi.getVersionMajor(), sfi.getVersionMinor()));
        addRow(R.string.rom_name, sfi.getRomName());
        addRow(R.string.rom_version, version(sfi.getROMVersionMajor(), sfi.getROMVersionMinor()));
        addRow(R.string.creation_date, sfi.getCreationDate());
        addRow(R.string.engineer, sfi.getEngineer());
        addRow(R.string.product, sfi.getProduct());
        addRow(R.string.copyright, sfi.getCopyright());
        addRow(R.string.comment, sfi.getComment());
        addRow(R.string.software, sfi.getSoftware());
    }

    private void setupWfpUi() {
        addRow(R.string.type, wfp.getWfpType().name());
        addRow(R.string.name, wfp.getName());
        if (wfp.getBy() != null)
            addRow(R.string.by, wfp.getBy());
        if (wfp.getUrl() != null)
            addRow(R.string.url, wfp.getUrl());
        addRow(R.string.details, wfp.getDetails());
    }

    private void setupBuiltinUi() {
        addRow(R.string.type, builtinType.name());
        addRow(R.string.name, builtinName);
    }

    /**
     * adrenotools 驱动的详情，全部来自包里的 {@code meta.json}。
     * <p>
     * 把它单独列出来而不是塞进 wfp 那套：这类包没有 {@code info.json}，
     * 强行套只会显示一堆空行。{@code vendor} 与 {@code driverVersion} 在清单里是可选的，
     * 缺失时整行不显示，留给用户的是「包里确实没写」而不是一个空值。
     * </p>
     */
    private void setupAdrenoToolsUi() {
        addRow(R.string.type, "AdrenoTools");
        addRow(R.string.name, adrenoTools.name);
        if (adrenoTools.vendor != null)
            addRow(R.string.vendor, adrenoTools.vendor);
        if (adrenoTools.driverVersion != null)
            addRow(R.string.version, adrenoTools.driverVersion);
        addRow(R.string.driver_file, adrenoTools.libraryName);
        addRow(R.string.id, adrenoTools.id);
        addRow(R.string.path, AdrenoToolsDriver.getDriverDir(adrenoTools.id).toString());
    }

    @Nullable
    private String version(@NonNull int... array) {
        try {
            StringBuilder builder = new StringBuilder();
            for (int i : array)
                builder.append(i).append(".");
            builder.deleteCharAt(builder.length() - 1);
            return builder.toString();
        } catch (Exception e) {
            return null;
        }
    }

    private void addRow(@StringRes int resId, @Nullable String str) {
        addRow(getString(resId), str);
    }

    private void addRow(@NonNull String str1, @Nullable String str2) {
        int margin = UiUtils.dpToPx(requireContext(), 4f);
        int paddingStart = UiUtils.dpToPx(requireContext(), 16f);

        TableRow.LayoutParams layoutParams1 = new TableRow.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
        );
        layoutParams1.setMargins(margin, 0, margin, 0);
        MaterialTextView view1 = new MaterialTextView(requireContext(), null,
                com.google.android.material.R.attr.textAppearanceTitleMedium);
        view1.setLayoutParams(layoutParams1);
        view1.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        view1.setText(str1);

        TableRow.LayoutParams layoutParams2 = new TableRow.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
        );
        layoutParams2.setMargins(0, margin, 0, margin);
        MaterialTextView view2 = new MaterialTextView(requireContext(), null,
                com.google.android.material.R.attr.textAppearanceBodyMedium);
        view2.setLayoutParams(layoutParams2);
        view2.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        if (getResources().getConfiguration().getLayoutDirection() == View.LAYOUT_DIRECTION_LTR)
            view2.setPadding(paddingStart, 0, 0, 0);
        else
            view2.setPadding(0, 0, paddingStart, 0);
        if (str2 == null)
            view2.setText(R.string.null_data);
        else
            view2.setText(str2);

        TableLayout.LayoutParams tableLayoutParams = new TableLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
        );
        TableRow row1 = new TableRow(requireContext());
        tableLayoutParams.setMargins(0, margin, 0, margin);
        row1.setLayoutParams(tableLayoutParams);
        row1.addView(view1);

        TableRow row2 = new TableRow(requireContext());
        row2.setLayoutParams(tableLayoutParams);
        row2.addView(view2);
        row2.setOnLongClickListener(v -> {
            TextUtils.copyTextToClipboard(requireContext(), view2.getText().toString());
            return true;
        });

        binding.tableDetails.addView(row1);
        binding.tableDetails.addView(row2);
    }
}
