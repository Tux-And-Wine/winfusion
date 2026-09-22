package com.winfusion.feature.gst;

import static android.content.Context.MODE_PRIVATE;

import android.app.Dialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Bundle;
import android.os.Environment;
import android.provider.DocumentsContract;
import android.text.Editable;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.DialogFragment;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.textfield.TextInputEditText;
import com.google.android.material.textfield.TextInputLayout;
import com.winfusion.R;
import com.winfusion.databinding.DialogGstSelfTestBinding;
import com.winfusion.feature.launcher.Constants;
import com.winfusion.utils.DialogSizeUtils;
import com.winfusion.utils.SimpleTextWatcher;
import com.winfusion.utils.UiUtils;

import java.io.File;
import java.util.regex.Pattern;

/**
 * 解码自检输入弹窗：填写媒体文件路径（或从系统文件选择器挑选）、视频与音频解码器，
 * 以及需要时注入的 {@code GST_DEBUG} / {@code GST_PLUGIN_FEATURE_RANK}，
 * 确认后交给界面层执行 {@code gst-launch-1.0} 自检。
 * <p>
 * 路径必须是 App 进程能直接读到的设备路径——gst 命令以 App 的 uid 运行，
 * {@code content://} 之类的 URI 它读不了，所以从系统选择器选到的文件会先经
 * {@link #resolveFilePath} 还原成真实路径，还原不出来时提示手动填写。
 * </p>
 * <p>
 * 解码器与两个环境变量都会记住上次填写的值：调参通常要连着试好几轮，
 * 每次重填一遍是纯粹的消耗。
 * </p>
 */
public class GstSelfTestDialogFragment extends DialogFragment {

    /** 自检请求回调。 */
    public interface Listener {

        /**
         * 用户确认开始自检。
         *
         * @param request 自检参数（文件路径已确认存在）
         */
        void onSelfTestRequested(@NonNull GstSelfTestRequest request);
    }

    private DialogGstSelfTestBinding binding;

    /**
     * 元素名允许出现的字符。它会被拼进 {@code GST_PLUGIN_FEATURE_RANK} 的一项
     * （{@code 名字:档位}，多项以逗号分隔），带分隔符就会把整串切坏。
     */
    private static final String NAME_PATTERN = "[A-Za-z0-9_.+-]+";

    /** 解码器元素名。 */
    private static final Pattern DECODER_NAME = Pattern.compile(NAME_PATTERN);

    /**
     * {@code GST_PLUGIN_FEATURE_RANK} 的档位取值。
     * <p>
     * 与 gst 的 {@code parse_feature_rank()}（{@code gstpluginfeature.c}）一致：十进制数字，
     * 或 {@code NONE/MARGINAL/SECONDARY/PRIMARY/MAX} 五个名字。
     * </p>
     */
    private static final Pattern RANK_VALUE = Pattern.compile(
            "NONE|MARGINAL|SECONDARY|PRIMARY|MAX|\\d+", Pattern.CASE_INSENSITIVE);

    /** 界面销毁后会被置空，避免对话框重放时持有一个已销毁的 Activity。 */
    private Listener listener;

    public GstSelfTestDialogFragment() {
        super();
    }

    public GstSelfTestDialogFragment(@NonNull Listener listener) {
        this.listener = listener;
    }

    private final ActivityResultLauncher<String[]> filePickerLauncher = registerForActivityResult(
            new ActivityResultContracts.OpenDocument(),
            this::onFilePicked);

    @NonNull
    @Override
    public Dialog onCreateDialog(@Nullable Bundle savedInstanceState) {
        binding = DialogGstSelfTestBinding.inflate(getLayoutInflater());
        binding.editPath.setText(readPreference(Constants.KEY_GST_LAST_MEDIA_PATH, ""));
        binding.editVideoDecoder.setText(readPreference(Constants.KEY_GST_VIDEO_DECODER, ""));
        binding.editAudioDecoder.setText(readPreference(Constants.KEY_GST_AUDIO_DECODER, ""));
        binding.editDebug.setText(readPreference(Constants.KEY_GST_DEBUG, ""));
        binding.editRank.setText(readPreference(Constants.KEY_GST_FEATURE_RANK, ""));
        binding.textSinkNote.setText(GstCommands.hasDebugTestSinks()
                ? R.string.gst_self_test_sink_fake
                : R.string.gst_self_test_sink_fallback);
        clearErrorOnEdit(binding.editPath, binding.textLayoutPath);
        clearErrorOnEdit(binding.editVideoDecoder, binding.textLayoutVideoDecoder);
        clearErrorOnEdit(binding.editAudioDecoder, binding.textLayoutAudioDecoder);
        clearErrorOnEdit(binding.editDebug, binding.textLayoutDebug);
        clearErrorOnEdit(binding.editRank, binding.textLayoutRank);
        binding.buttonPick.setOnClickListener(v ->
                filePickerLauncher.launch(new String[]{"video/*", "audio/*"}));

        return new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.gst_self_test)
                .setView(binding.getRoot())
                .setPositiveButton(R.string.gst_self_test_start, (dialog, which) -> startSelfTest())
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

    @Override
    public void onDestroy() {
        super.onDestroy();
        listener = null;
    }

    /**
     * 校验各输入项后把任务交给界面层执行。
     */
    private void startSelfTest() {
        if (binding == null)
            return;
        String path = textOf(binding.editPath.getText()).trim();
        String videoDecoder = textOf(binding.editVideoDecoder.getText()).trim();
        String audioDecoder = textOf(binding.editAudioDecoder.getText()).trim();
        String debug = textOf(binding.editDebug.getText()).trim();
        String rank = textOf(binding.editRank.getText()).trim();

        if (!validatePath(path)
                || !validateDecoder(binding.textLayoutVideoDecoder, videoDecoder)
                || !validateDecoder(binding.textLayoutAudioDecoder, audioDecoder)
                || !validateDebug(debug)
                || !validateRank(rank))
            return;

        savePreference(Constants.KEY_GST_LAST_MEDIA_PATH, path);
        savePreference(Constants.KEY_GST_VIDEO_DECODER, videoDecoder);
        savePreference(Constants.KEY_GST_AUDIO_DECODER, audioDecoder);
        savePreference(Constants.KEY_GST_DEBUG, debug);
        savePreference(Constants.KEY_GST_FEATURE_RANK, rank);

        Listener callback = listener;
        dismissAllowingStateLoss();
        // 对话框重建后回调会丢失，此时只关闭弹窗、不执行命令
        if (callback != null)
            callback.onSelfTestRequested(new GstSelfTestRequest(path, videoDecoder, audioDecoder,
                    debug, rank));
    }

    /**
     * @return true 表示校验通过
     */
    private boolean validatePath(@NonNull String path) {
        int errorResId;
        if (path.isEmpty()) {
            errorResId = R.string.gst_self_test_no_path;
        } else {
            File file = new File(path);
            if (!file.isAbsolute())
                errorResId = R.string.gst_self_test_bad_path;
            else if (!file.exists())
                errorResId = R.string.gst_self_test_missing;
            else
                errorResId = 0;
        }
        if (errorResId == 0)
            return true;
        binding.textLayoutPath.setError(getString(errorResId));
        return false;
    }

    /**
     * 解码器只填元素名，且必须是「整段 RANK 串里安全的一段」：它会与
     * {@code :MAX} 拼成一项交给 {@code GST_PLUGIN_FEATURE_RANK}，出现分隔符
     * 会把这一串切坏，所以空格、逗号、冒号、等号、分号、叹号一律挡掉。
     * 留空表示交给 decodebin 自动挑选。
     */
    private boolean validateDecoder(@NonNull TextInputLayout layout, @NonNull String value) {
        if (value.isEmpty())
            return true;
        if (DECODER_NAME.matcher(value).matches())
            return true;
        layout.setError(getString(R.string.gst_self_test_decoder_bad));
        return false;
    }

    /**
     * {@code GST_DEBUG} 的取值由 gst 自己解析（级别或「分类:级别」列表），
     * 这里只挡掉明显写错的情况：含空格/等号/分号时 gst 会解析失败或误判。
     */
    private boolean validateDebug(@NonNull String value) {
        if (value.isEmpty())
            return true;
        if (value.indexOf(' ') < 0 && value.indexOf('=') < 0 && value.indexOf(';') < 0)
            return true;
        binding.textLayoutDebug.setError(getString(R.string.gst_self_test_debug_bad));
        return false;
    }

    /**
     * {@code GST_PLUGIN_FEATURE_RANK} 逐项校验。
     * <p>
     * gst 侧（{@code gstpluginfeature.c}）对不合法或查不到的项是<b>静默跳过</b>的，
     * 写错了不会有任何提示、只是「设置没生效」，在自检场景里很难查，所以在这里
     * 按 gst 的语法先挡一道：每项都是「元素名:档位」，按<b>第一个</b>冒号切分
     * （与 gst 的 {@code g_strsplit(*walk, ":", 2)} 一致），两侧的空白允许存在
     * （gst 自己会 {@code g_strstrip}）。
     * </p>
     */
    private boolean validateRank(@NonNull String value) {
        if (value.isEmpty())
            return true;
        for (String token : value.split(",")) {
            String item = token.trim();
            if (item.isEmpty())
                continue;
            int colon = item.indexOf(':');
            if (colon <= 0 || colon == item.length() - 1
                    || !DECODER_NAME.matcher(item.substring(0, colon).trim()).matches()
                    || !RANK_VALUE.matcher(item.substring(colon + 1).trim()).matches()) {
                binding.textLayoutRank.setError(getString(R.string.gst_self_test_rank_bad));
                return false;
            }
        }
        return true;
    }

    private void onFilePicked(@Nullable Uri uri) {
        if (uri == null || binding == null)
            return;
        String path = resolveFilePath(requireContext(), uri);
        if (path == null) {
            UiUtils.showShortToast(requireContext(), R.string.gst_self_test_resolve_failed);
            return;
        }
        binding.editPath.setText(path);
        binding.editPath.setSelection(path.length());
    }

    /**
     * 把选择器返回的 URI 还原成设备路径。
     * <p>
     * 只处理能可靠还原的几种来源：{@code file:} URI、外部存储的
     * {@code com.android.externalstorage.documents}（文档 id 形如
     * {@code primary:Download/a.mp4}）、应用自带的
     * {@code MTDataFilesProvider}；其余（云盘、第三方 provider）返回 null。
     * </p>
     */
    @Nullable
    private static String resolveFilePath(@NonNull Context context, @NonNull Uri uri) {
        if ("file".equalsIgnoreCase(uri.getScheme())) {
            String path = uri.getPath();
            return path == null || path.isEmpty() ? null : path;
        }

        String documentId;
        try {
            documentId = DocumentsContract.getDocumentId(uri);
        } catch (IllegalArgumentException e) {
            return null;
        }
        if (documentId == null || documentId.isEmpty())
            return null;

        String authority = uri.getAuthority();
        if (authority != null && authority.equals(context.getPackageName() + ".MTDataFilesProvider"))
            return resolveOwnProviderPath(context, documentId);

        int colon = documentId.indexOf(':');
        if (colon <= 0)
            return null;
        String volume = documentId.substring(0, colon);
        String relative = documentId.substring(colon + 1);
        if (relative.isEmpty())
            return null;

        if ("raw".equalsIgnoreCase(volume))
            return relative;
        String root = volumeRoot(volume);
        return root == null ? null : new File(root, relative).getAbsolutePath();
    }

    /**
     * 外部存储卷的挂载点。
     */
    @Nullable
    private static String volumeRoot(@NonNull String volume) {
        if ("primary".equalsIgnoreCase(volume)) {
            // 与 Constants.DEFAULT_DRIVES 使用的公共目录一致
            return Environment.getExternalStorageDirectory().getAbsolutePath();
        }
        File storage = new File("/storage");
        String[] names = storage.list();
        if (names == null)
            return null;
        for (String name : names) {
            if (name.equalsIgnoreCase(volume))
                return new File(storage, name).getAbsolutePath();
        }
        return null;
    }

    /**
     * 还原 {@code MTDataFilesProvider} 的文档 id（形如 {@code <包名>/data/files/a.mp4}）。
     */
    @Nullable
    private static String resolveOwnProviderPath(@NonNull Context context, @NonNull String documentId) {
        String path = documentId;
        if (path.startsWith(context.getPackageName()))
            path = path.substring(context.getPackageName().length());
        while (path.startsWith("/"))
            path = path.substring(1);

        int slash = path.indexOf('/');
        if (slash <= 0)
            return null;
        String type = path.substring(0, slash);
        String subPath = path.substring(slash + 1);
        if (subPath.isEmpty())
            return null;

        File base;
        if ("data".equalsIgnoreCase(type)) {
            base = context.getFilesDir().getParentFile();
        } else if ("android_data".equalsIgnoreCase(type)) {
            File external = context.getExternalFilesDir(null);
            base = external == null ? null : external.getParentFile();
        } else if ("android_obb".equalsIgnoreCase(type)) {
            base = context.getObbDir();
        } else if ("user_de_data".equalsIgnoreCase(type)) {
            File dataDir = context.getFilesDir().getParentFile();
            String absolute = dataDir == null ? "" : dataDir.getAbsolutePath();
            base = absolute.startsWith("/data/user/")
                    ? new File("/data/user_de/" + absolute.substring(11))
                    : null;
        } else {
            base = null;
        }
        return base == null ? null : new File(base, subPath).getAbsolutePath();
    }

    private static void clearErrorOnEdit(@NonNull TextInputEditText edit,
                                         @NonNull TextInputLayout layout) {
        edit.addTextChangedListener(new SimpleTextWatcher() {
            @Override
            public void afterTextChanged(@NonNull Editable s) {
                // 仅用于清除上一次校验的错误提示
                layout.setError(null);
            }
        });
    }

    @NonNull
    private SharedPreferences preferences() {
        return requireContext().getSharedPreferences(Constants.CONFIG_NAME, MODE_PRIVATE);
    }

    @NonNull
    private String readPreference(@NonNull String key, @NonNull String fallback) {
        String value = preferences().getString(key, fallback);
        return value == null ? fallback : value;
    }

    private void savePreference(@NonNull String key, @NonNull String value) {
        preferences().edit().putString(key, value).apply();
    }

    @NonNull
    private static String textOf(@Nullable Editable editable) {
        return editable == null ? "" : editable.toString();
    }
}
