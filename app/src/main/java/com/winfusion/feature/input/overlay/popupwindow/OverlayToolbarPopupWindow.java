package com.winfusion.feature.input.overlay.popupwindow;

import android.content.Context;
import android.view.LayoutInflater;
import android.view.View;

import androidx.annotation.NonNull;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.winfusion.R;
import com.winfusion.databinding.DialogGridSettingsBinding;
import com.winfusion.databinding.LayoutInputOverlayToolbarBinding;
import com.winfusion.feature.input.overlay.OverlayController;
import com.winfusion.feature.input.overlay.widget.WidgetProvider;
import com.winfusion.utils.NoFilterArrayAdapter;

public class OverlayToolbarPopupWindow extends FloatHeaderPopupWindow {

    private static final int DefaultAlpha = (int) (255 * 0.8f);

    private LayoutInputOverlayToolbarBinding binding;
    private String profileName;
    private Callback callback;
    private boolean editMode = true;
    private boolean gridEnabled = true;
    private boolean snapEnabled = true;
    private int gridDensityIndex = 2;
    private int maskAlpha = OverlayController.DEFAULT_MASK_ALPHA;

    public OverlayToolbarPopupWindow(@NonNull Context context) {
        super(context);
        setExpandBtnEnabled(true);
        setCloseBtnEnabled(false);
        setOutsideTouchable(false);
        setTitle(R.string.toolbar);
        setAlpha(DefaultAlpha);
    }

    public void setProfileName(@NonNull String profileName) {
        this.profileName = profileName;
        if (binding != null) {
            binding.textProfileName.setText(profileName);
            update();
        }
    }

    public void setToolbarCallback(@NonNull Callback callback) {
        this.callback = callback;
    }

    @NonNull
    @Override
    protected View onCreateView() {
        binding = LayoutInputOverlayToolbarBinding.inflate(LayoutInflater.from(getContext()));
        binding.textProfileName.setText(profileName == null ? "" : profileName);
        binding.buttonAdd.setOnClickListener(v -> {
            if (callback != null)
                callback.onCreatingWidget();
        });
        binding.buttonCopy.setOnClickListener(v -> {
            if (callback != null)
                callback.onCopyingSelectedWidget();
        });
        binding.buttonDelete.setOnClickListener(v -> {
            if (callback != null)
                callback.onDeletingSelectedWidget();
        });
        binding.buttonToggleStatus.setOnClickListener(v -> {
            WidgetProvider.Status status;
            editMode = !editMode;
            if (editMode) {
                status = WidgetProvider.Status.Edit;
                binding.buttonToggleStatus.setIconResource(R.drawable.ic_fullscreen);
                binding.buttonToggleStatus.setText(R.string.switch_to_preview);
            } else {
                status = WidgetProvider.Status.Preview;
                binding.buttonToggleStatus.setIconResource(R.drawable.ic_edit);
                binding.buttonToggleStatus.setText(R.string.switch_to_edit);
            }
            if (callback != null)
                callback.onStatusUpdate(status);
        });
        binding.buttonOpacity.setOnClickListener(v -> {
            if (callback != null)
                callback.onAdjustingOpacity();
        });
        binding.buttonGridSettings.setOnClickListener(v -> showGridSettingsDialog());
        binding.buttonFinish.setOnClickListener(v -> {
            if (callback != null)
                callback.onFinishEditing();
        });
        return binding.getRoot();
    }

    private void showGridSettingsDialog() {
        Context context = getContext();
        DialogGridSettingsBinding dialogBinding = DialogGridSettingsBinding.inflate(
                LayoutInflater.from(context));
        dialogBinding.switchGrid.setChecked(gridEnabled);
        dialogBinding.switchSnap.setChecked(snapEnabled);
        dialogBinding.switchSnap.setEnabled(gridEnabled);

        String[] entries = context.getResources().getStringArray(R.array.grid_density_entries);
        String[] values = context.getResources().getStringArray(R.array.grid_density_values);
        dialogBinding.autoTextGridDensity.setAdapter(new NoFilterArrayAdapter<>(
                context, android.R.layout.simple_dropdown_item_1line, entries));
        dialogBinding.autoTextGridDensity.setText(entries[gridDensityIndex], false);

        dialogBinding.switchGrid.setOnCheckedChangeListener((buttonView, isChecked) -> {
            if (!isChecked) {
                dialogBinding.switchSnap.setChecked(false);
                dialogBinding.switchSnap.setEnabled(false);
            } else {
                dialogBinding.switchSnap.setEnabled(true);
            }
        });
        int[] selectedIndex = {gridDensityIndex};
        dialogBinding.autoTextGridDensity.setOnItemClickListener((parent, view, position, id) ->
                selectedIndex[0] = position);

        int[] maskPercent = {maskAlpha * 100 / 255};
        dialogBinding.sliderMask.setValueFrom(0);
        dialogBinding.sliderMask.setValueTo(100);
        dialogBinding.sliderMask.setStepSize(1);
        dialogBinding.sliderMask.setValue(maskPercent[0]);
        dialogBinding.sliderMask.setLabelFormatter(value -> (int) value + "%");
        dialogBinding.sliderMask.addOnChangeListener((slider, value, fromUser) -> {
            maskPercent[0] = (int) value;
        });

        new MaterialAlertDialogBuilder(context)
                .setTitle(R.string.edit_settings)
                .setView(dialogBinding.getRoot())
                .setPositiveButton(android.R.string.ok, (dialog, which) -> {
                    gridEnabled = dialogBinding.switchGrid.isChecked();
                    snapEnabled = dialogBinding.switchSnap.isChecked();
                    gridDensityIndex = selectedIndex[0];
                    maskAlpha = maskPercent[0] * 255 / 100;
                    if (callback != null) {
                        callback.onGridEnabledChanged(gridEnabled);
                        callback.onSnapEnabledChanged(snapEnabled);
                        callback.onGridDensityChanged(Float.parseFloat(values[gridDensityIndex]));
                        callback.onMaskAlphaChanged(maskAlpha);
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .create()
                .show();
    }

    @Override
    protected void onDestroyView() {
        binding = null;
    }

    public interface Callback {

        void onCreatingWidget();

        /** 复制当前选中的控件。 */
        void onCopyingSelectedWidget();

        /** 调整整套方案的总透明度。 */
        void onAdjustingOpacity();

        void onDeletingSelectedWidget();

        void onStatusUpdate(@NonNull WidgetProvider.Status status);

        void onGridEnabledChanged(boolean enabled);

        void onSnapEnabledChanged(boolean enabled);

        void onGridDensityChanged(float dp);

        void onMaskAlphaChanged(int alpha);

        void onFinishEditing();
    }
}
