package com.winfusion.feature.setting.dialog;

import android.app.Activity;
import android.app.Dialog;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.widget.Button;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.fragment.app.DialogFragment;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.winfusion.R;
import com.winfusion.databinding.DialogDriveEditBinding;
import com.winfusion.utils.NoFilterArrayAdapter;
import com.winfusion.utils.TextUtils;
import com.winfusion.utils.UiUtils;
import com.winfusion.utils.UriUtils;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 挂载盘编辑对话框。
 * <p>
 * 通过 {@link #newInstance(String, String, Collection)} 传入待编辑的盘符、路径以及
 * 当前已占用的盘符集合。盘符仅允许在有限字母中选取（排除 A、B、C、X，且已占用盘符不可重复选择）；
 * 路径支持手动输入，也可通过系统文件管理器选择文件夹。
 * </p>
 * <p>
 * 点「确定」时先校验盘符与路径，不合法就把原因写在对应输入框下方并<b>保持对话框不关闭</b>。
 * 校验通过才回调 {@link DriveEditListener} 并关闭对话框 —— 校验与关闭分成两步，
 * 是为了避免「点了确定、对话框没了、什么都没变」这种看不出原因的结果。
 * </p>
 * <p>
 * 编辑结果通过 {@link DriveEditListener} 回调返回。回调与视图绑定在视图销毁时被置空，
 * 避免持有已销毁的页面引用造成内存泄漏。
 * </p>
 */
public class DriveEditDialogFragment extends DialogFragment {

    private static final String ARG_LETTER = "letter";
    private static final String ARG_PATH = "path";
    private static final String ARG_USED_LETTERS = "used_letters";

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

    /**
     * 从下拉里选中的盘符。
     * <p>
     * 与输入框里的文本分开记一份：暴露式下拉框在文本为空时会走
     * {@code AutoCompleteTextView} 的自动填充，那条路径在本项目里并不可靠
     * （对照 {@code AutoTextDialogFragment}，它同样是自己把值写回控件）。
     * 这里显式记下选中项，文本没跟上时也不至于读出一个空盘符。
     * </p>
     */
    @Nullable
    private String pickedLetter;
    /** 当前下拉候选，下标与下拉列表一一对应。 */
    private final List<String> letterOptions = new ArrayList<>();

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
            if (!letter.isEmpty()) {
                pickedLetter = letter.trim().toUpperCase(Locale.ENGLISH);
                binding.autoLetter.setText(pickedLetter, false);
            }
            binding.editPath.setText(path);
            setupLetterDropdown(args);
        }
        binding.textLayoutPath.setEndIconOnClickListener(v -> openFolderPicker());

        AlertDialog dialog = new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.drive_edit)
                // 监听器留空：按钮的默认行为是「点一下直接关掉对话框」，
                // 下面在 onShow 里换成自己的处理，校验不过就不关闭。
                .setPositiveButton(android.R.string.ok, null)
                .setNegativeButton(android.R.string.cancel, null)
                .setView(binding.getRoot())
                .create();
        dialog.setOnShowListener(ignored -> {
            Button positive = dialog.getButton(DialogInterface.BUTTON_POSITIVE);
            if (positive != null)
                positive.setOnClickListener(v -> submit(dialog));
        });
        return dialog;
    }

    /**
     * 校验输入并在通过后回调出去。
     *
     * @param dialog 当前对话框，校验通过时由这里关闭
     */
    private void submit(@NonNull AlertDialog dialog) {
        if (binding == null)
            return;

        String letter = getLetterInput();
        if (!isLetterAllowed(letter)) {
            binding.textLayoutLetter.setError(getString(letter.isEmpty()
                    ? R.string.drive_letter_required : R.string.drive_letter_invalid));
            return;
        }
        binding.textLayoutLetter.setError(null);

        String path = getPathInput();
        if (path.isEmpty()) {
            binding.textLayoutPath.setError(getString(R.string.drive_path_required));
            return;
        }
        /* 盘符软链的目标必须是绝对路径（WineConfigure#linkUserDrives 拿它直接建软链），
         * 相对路径会落到进程当前目录下，容器里就是一个指向别处的空盘。 */
        if (!path.startsWith("/")) {
            binding.textLayoutPath.setError(getString(R.string.drive_path_not_absolute));
            return;
        }
        binding.textLayoutPath.setError(null);

        if (listener != null)
            listener.onDriveEdited(letter, path);
        dialog.dismiss();
    }

    /**
     * 布置盘符下拉列表。
     * <p>
     * 候选是固定的二十几个字母，不需要按输入过滤，所以用 {@link NoFilterArrayAdapter}；
     * 选中项由这里显式写回输入框，不依赖自动填充。
     * </p>
     *
     * @param args 传入的参数包
     */
    private void setupLetterDropdown(@NonNull Bundle args) {
        String current = args.getString(ARG_LETTER, "").toUpperCase(Locale.ENGLISH);
        List<String> used = args.getStringArrayList(ARG_USED_LETTERS);
        Set<String> occupied = new LinkedHashSet<>();
        if (used != null)
            occupied.addAll(used);
        occupied.remove(current);

        letterOptions.clear();
        for (String letter : ALLOWED_LETTERS) {
            if (!occupied.contains(letter))
                letterOptions.add(letter);
        }

        NoFilterArrayAdapter<String> adapter = new NoFilterArrayAdapter<>(requireContext(),
                android.R.layout.simple_dropdown_item_1line, letterOptions);
        binding.autoLetter.setAdapter(adapter);
        binding.autoLetter.setThreshold(0);
        binding.autoLetter.setOnItemClickListener((parent, view, position, id) -> {
            if (position < 0 || position >= letterOptions.size())
                return;
            pickedLetter = letterOptions.get(position);
            binding.autoLetter.setText(pickedLetter, false);
            binding.autoLetter.dismissDropDown();
            binding.textLayoutLetter.setError(null);
        });
    }

    @NonNull
    private String getLetterInput() {
        if (binding != null) {
            CharSequence text = binding.autoLetter.getText();
            if (text != null) {
                String value = text.toString().trim().toUpperCase(Locale.ENGLISH);
                if (!value.isEmpty())
                    return value;
            }
        }
        return pickedLetter == null ? "" : pickedLetter;
    }

    @NonNull
    private String getPathInput() {
        if (binding == null || binding.editPath.getText() == null)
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
        String upper = letter.trim().toUpperCase(Locale.ENGLISH);
        return ALLOWED_LETTERS.contains(upper);
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        binding = null;
        listener = null;
    }
}
