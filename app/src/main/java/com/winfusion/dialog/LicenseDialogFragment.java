package com.winfusion.dialog;

import android.app.Dialog;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.DialogFragment;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.winfusion.R;
import com.winfusion.databinding.DialogLicenseBinding;
import com.winfusion.utils.DialogSizeUtils;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

/**
 * 开源协议弹窗。
 * <p>
 * 展示项目采用的 GNU General Public License v3.0 全文。
 * </p>
 */
public class LicenseDialogFragment extends DialogFragment {

    private DialogLicenseBinding binding;

    @NonNull
    @Override
    public Dialog onCreateDialog(@Nullable Bundle savedInstanceState) {
        binding = DialogLicenseBinding.inflate(getLayoutInflater());

        StringBuilder builder = new StringBuilder();
        try (InputStream input = getResources().openRawResource(R.raw.gpl3);
             BufferedReader reader = new BufferedReader(
                     new InputStreamReader(input, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                builder.append(line).append('\n');
            }
        } catch (Exception ignored) {
        }
        binding.textLicense.setText(builder.toString());

        return new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.about_license)
                .setView(binding.getRoot())
                .setNegativeButton(android.R.string.cancel, null)
                .create();
    }

    @Override
    public void onStart() {
        super.onStart();
        DialogSizeUtils.fitToScreen(this);
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        binding = null;
    }
}
