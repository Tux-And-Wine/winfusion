package com.winfusion.feature.setting.dialog;

import android.app.Activity;
import android.app.Dialog;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.view.WindowManager;
import android.widget.ArrayAdapter;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.DialogFragment;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.winfusion.R;
import com.winfusion.databinding.DialogDriveEditBinding;
import com.winfusion.utils.TextUtils;
import com.winfusion.utils.UiUtils;
import com.winfusion.utils.UriUtils;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 挂载盘编辑对话框。
 * <p>
 * 通过 {@link #newInstance(String, String, Collection)} 传入待编辑的盘符、路径以及
 * 当前已占用的盘符集合。盘符仅允许在有限字母中选取（排除 A、B、C、X，且已占用盘符不可重复选择）；
 * 路径支持手动输入，也可通过系统文件管理器选择文件夹。
 * 编辑结果通过 {@link DriveEditListener} 回调返回。回调与视图绑定在视图销毁时被置空，
 * 避免持有已销毁的页面引用造成内存泄漏。
 * </p>
 */
public class DriveEditDialogFragment extends DialogFragment {

    private static final String ARG_LETTER = "letter";
    private static final String ARG_PATH = "path";
    private static final String ARG_USED_LETTERS = "used_letters";
    private static final int MAX_DIALOG_WIDTH_DP = 560;

    /** 不允许作为挂载盘盘符的字母。 */
    private static final Set<String> EXCLUDED_LETTERS =
            Collections.unmodifiableSet(new LinkedHashSet<>(Arrays.asList("A", "B", "C", "X")));

    /** 允许选择的全部盘符：26 个字母中排除 A、B、C、X。 */
    public static final List<String> ALLOWED_LETTERS = createAllowedLetters();

    public interface DriveEditListener {
        void onDriveEdited(@NonNull String letter, @NonNull String path);
    }

    @Nullable
    private DriveEditListener listener;
    private DialogDriveEditBinding binding;

    private final ActivityResultLauncher<Intent> folderPickerLauncher = registerForActivityResult(
            new ActivityResultContracts.StartActivityForResult(),
            result -> {
                if (binding == null)
                    return;
                if (result.getResultCode() != Activity.RESULT_OK || result.getData() == null)
                    return;
                Uri uri = result.getData().getData();
                if (uri == null)
                    return;
                Context context = getContext();
                if (context == null)
                    return;
                String path = UriUtils.getRealPathFromUri(context, uri);
                if (path == null || path.isEmpty()) {
                    UiUtils.showShortToast(context, R.string.drive_path_resolve_failed);
                    return;
                }
                binding.editPath.setText(path);
            });

    public DriveEditDialogFragment() {
        super();
    }

    @NonNull
    public static DriveEditDialogFragment newInstance(@NonNull String letter, @NonNull String path,
                                                      @NonNull Collection<String> usedLetters) {
        DriveEditDialogFragment fragment = new DriveEditDialogFragment();
        Bundle args = new Bundle();
        args.putString(ARG_LETTER, letter);
        args.putString(ARG_PATH, path);
        args.putStringArrayList(ARG_USED_LETTERS, new ArrayList<>(usedLetters));
        fragment.setArguments(args);
        return fragment;
    }

    public void setDriveEditListener(@Nullable DriveEditListener listener) {
        this.listener = listener;
    }

    @NonNull
    @Override
    public Dialog onCreateDialog(@Nullable Bundle savedInstanceState) {
        binding = DialogDriveEditBinding.inflate(getLayoutInflater());
        Bundle args = getArguments();
        if (args != null) {
            String letter = args.getString(ARG_LETTER, "");
            String path = args.getString(ARG_PATH, "");
            if (!letter.isEmpty())
                binding.autoLetter.setText(letter.toUpperCase(), false);
            binding.editPath.setText(path);
            setupLetterAdapter(args);
        }
        binding.textLayoutPath.setEndIconOnClickListener(v -> openFolderPicker());

        return new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.drive_edit)
                .setPositiveButton(android.R.string.ok, (dialog, which) -> {
                    if (listener == null || binding == null)
                        return;
                    listener.onDriveEdited(getLetterInput(), getPathInput());
                })
                .setNegativeButton(android.R.string.cancel, null)
                .setView(binding.getRoot())
                .create();
    }

    private void setupLetterAdapter(@NonNull Bundle args) {
        String current = args.getString(ARG_LETTER, "").toUpperCase();
        List<String> used = args.getStringArrayList(ARG_USED_LETTERS);
        Set<String> occupied = new LinkedHashSet<>();
        if (used != null)
            occupied.addAll(used);
        occupied.remove(current);

        List<String> available = new ArrayList<>();
        for (String letter : ALLOWED_LETTERS) {
            if (!occupied.contains(letter))
                available.add(letter);
        }
        ArrayAdapter<String> adapter = new ArrayAdapter<>(requireContext(),
                android.R.layout.simple_list_item_1, available);
        binding.autoLetter.setAdapter(adapter);
    }

    @NonNull
    private String getLetterInput() {
        if (binding.autoLetter.getText() == null)
            return "";
        return binding.autoLetter.getText().toString().trim().toUpperCase();
    }

    @NonNull
    private String getPathInput() {
        if (binding.editPath.getText() == null)
            return "";
        return TextUtils.collapseLineBreaks(binding.editPath.getText().toString()).trim();
    }

    private void openFolderPicker() {
        Context context = getContext();
        if (context == null)
            return;
        try {
            Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
            folderPickerLauncher.launch(intent);
        } catch (ActivityNotFoundException e) {
            UiUtils.showShortToast(context, R.string.file_picker_unavailable);
        }
    }

    @NonNull
    private static List<String> createAllowedLetters() {
        List<String> letters = new ArrayList<>();
        for (char c = 'A'; c <= 'Z'; c++) {
            String letter = String.valueOf(c);
            if (!EXCLUDED_LETTERS.contains(letter))
                letters.add(letter);
        }
        return Collections.unmodifiableList(letters);
    }

    /**
     * 判断字母是否允许作为挂载盘盘符。
     *
     * @param letter 待判断的字母
     * @return 允许则返回 true
     */
    public static boolean isLetterAllowed(@NonNull String letter) {
        String upper = letter.trim().toUpperCase();
        return ALLOWED_LETTERS.contains(upper);
    }

    @Override
    public void onStart() {
        super.onStart();
        adaptDialogWidth();
    }

    private void adaptDialogWidth() {
        Dialog dialog = getDialog();
        if (dialog == null || dialog.getWindow() == null)
            return;
        Context context = getContext();
        if (context == null)
            return;
        int screenWidth = context.getResources().getDisplayMetrics().widthPixels;
        int horizontalMargin = UiUtils.dpToPx(context, 48f);
        int maxWidth = UiUtils.dpToPx(context, MAX_DIALOG_WIDTH_DP);
        int width = Math.min(screenWidth - horizontalMargin, maxWidth);
        if (width <= 0)
            return;
        dialog.getWindow().setLayout(width, WindowManager.LayoutParams.WRAP_CONTENT);
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        binding = null;
        listener = null;
    }
}
