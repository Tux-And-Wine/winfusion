package com.winfusion.feature.gst;

import android.app.Dialog;
import android.os.Bundle;
import android.text.Editable;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.DialogFragment;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.winfusion.R;
import com.winfusion.databinding.DialogGstFeaturesBinding;
import com.winfusion.databinding.ListItemGstFeatureBinding;
import com.winfusion.utils.DialogSizeUtils;
import com.winfusion.utils.SimpleTextWatcher;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 单个插件的特性清单弹窗：列出该插件的全部特性（名称 + 描述），点任意一项就对它跑
 * {@code gst-inspect-1.0 <特性名>}，拿到 Factory Details、Pad Templates、
 * Element Properties 这类比插件级清单细得多的信息。
 * <p>
 * 之所以单独一个弹窗而不是把详情直接铺在列表行里：一个插件可能有四百多个特性
 * （{@code libgstlibav}），既要能搜、又要能逐条点进去。
 * </p>
 * <p>
 * 弹窗自己带搜索框，并以列表页当前的过滤词作为初始值。点击特性<b>不关闭</b>弹窗——
 * 输出弹窗会叠在它上面，关掉输出还能接着点下一个特性。
 * </p>
 */
public class GstFeatureDialogFragment extends DialogFragment {

    /**
     * 交互回调；弹窗重建（配置变更）后回调会丢失，此时只浏览、不执行命令。
     */
    public interface Listener {

        /**
         * 用户点了某个特性，要求查看它的详情。
         *
         * @param featureName 特性名，可直接作为 {@code gst-inspect-1.0} 的参数
         */
        void onFeatureSelected(@NonNull String featureName);

        /**
         * 用户要求查看插件级详情（{@code gst-inspect-1.0 <插件名>}）。
         */
        void onPluginDetailsRequested(@NonNull String pluginName);
    }

    private static final String ARG_PLUGIN = "plugin";
    private static final String ARG_FEATURE_NAMES = "feature_names";
    private static final String ARG_FEATURE_DESCRIPTIONS = "feature_descriptions";
    private static final String ARG_FILTER = "filter";

    /** 列表占屏幕高度的比例，其余留给标题与按钮。 */
    private static final float WINDOW_HEIGHT_RATIO = 0.8f;

    private DialogGstFeaturesBinding binding;
    private FeatureAdapter adapter;

    /** 页面上传下来的过滤词，作为弹窗内搜索框的初始值。 */
    private String initialFilter = "";

    /** 弹窗销毁后置空，避免重放时持有已销毁的 Activity。 */
    private Listener listener;

    private String pluginName = "";

    private final ArrayList<GstFeature> allFeatures = new ArrayList<>();
    private final ArrayList<GstFeature> visibleFeatures = new ArrayList<>();

    public GstFeatureDialogFragment() {
        super();
    }

    public GstFeatureDialogFragment(@NonNull Listener listener) {
        this.listener = listener;
    }

    /**
     * 创建弹窗。
     *
     * @param listener      交互回调
     * @param pluginName    插件名（弹窗标题）
     * @param features      该插件的全部特性
     * @param initialFilter 列表页当前的过滤词（可为空串）
     */
    @NonNull
    public static GstFeatureDialogFragment newInstance(@NonNull Listener listener,
                                                       @NonNull String pluginName,
                                                       @NonNull List<GstFeature> features,
                                                       @NonNull String initialFilter) {
        GstFeatureDialogFragment fragment = new GstFeatureDialogFragment(listener);
        Bundle args = new Bundle();
        args.putString(ARG_PLUGIN, pluginName);
        // 两个平行数组：GstFeature 不必为了过 Bundle 去实现 Parcelable/Serializable
        ArrayList<String> names = new ArrayList<>(features.size());
        ArrayList<String> descriptions = new ArrayList<>(features.size());
        for (GstFeature feature : features) {
            names.add(feature.getName());
            descriptions.add(feature.getDescription());
        }
        args.putStringArrayList(ARG_FEATURE_NAMES, names);
        args.putStringArrayList(ARG_FEATURE_DESCRIPTIONS, descriptions);
        args.putString(ARG_FILTER, initialFilter);
        fragment.setArguments(args);
        return fragment;
    }

    @NonNull
    @Override
    public Dialog onCreateDialog(@Nullable Bundle savedInstanceState) {
        binding = DialogGstFeaturesBinding.inflate(getLayoutInflater());
        readArguments();
        adapter = new FeatureAdapter();
        binding.listFeatures.setAdapter(adapter);

        if (!initialFilter.isEmpty()) {
            binding.editSearch.setText(initialFilter);
            binding.editSearch.setSelection(initialFilter.length());
        }
        applyFilter(initialFilter);
        binding.editSearch.addTextChangedListener(new SimpleTextWatcher() {
            @Override
            public void afterTextChanged(@NonNull Editable s) {
                applyFilter(s.toString());
            }
        });

        return new MaterialAlertDialogBuilder(requireContext())
                .setTitle(pluginName)
                .setView(binding.getRoot())
                .setPositiveButton(R.string.close, null)
                .setNeutralButton(R.string.gst_plugin_details, (dialog, which) ->
                        requestPluginDetails())
                .create();
    }

    @Override
    public void onStart() {
        super.onStart();
        DialogSizeUtils.fitToScreen(this);

        Dialog dialog = getDialog();
        if (dialog == null || dialog.getWindow() == null)
            return;
        // fitToScreen 只定了宽度，高度是 WRAP_CONTENT；而布局里的列表靠 weight 撑开，
        // 需要一个确定的高度才有意义，否则会被量成 0
        int screenHeight = requireContext().getResources().getDisplayMetrics().heightPixels;
        WindowManager.LayoutParams params = dialog.getWindow().getAttributes();
        params.height = Math.round(screenHeight * WINDOW_HEIGHT_RATIO);
        dialog.getWindow().setAttributes(params);
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        binding = null;
        adapter = null;
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        listener = null;
    }

    private void readArguments() {
        Bundle args = getArguments();
        if (args == null)
            return;
        pluginName = orEmpty(args.getString(ARG_PLUGIN));
        initialFilter = orEmpty(args.getString(ARG_FILTER));
        ArrayList<String> names = args.getStringArrayList(ARG_FEATURE_NAMES);
        ArrayList<String> descriptions = args.getStringArrayList(ARG_FEATURE_DESCRIPTIONS);
        if (names == null)
            return;

        allFeatures.clear();
        for (int i = 0; i < names.size(); i++) {
            String name = orEmpty(names.get(i));
            if (name.isEmpty())
                continue;
            String description = descriptions != null && i < descriptions.size()
                    ? orEmpty(descriptions.get(i)) : "";
            allFeatures.add(new GstFeature(name, description));
        }
    }

    private void applyFilter(@NonNull String query) {
        if (binding == null)
            return;
        String lower = query.trim().toLowerCase(Locale.ROOT);
        visibleFeatures.clear();
        for (GstFeature feature : allFeatures) {
            if (lower.isEmpty() || feature.matches(lower))
                visibleFeatures.add(feature);
        }
        if (adapter != null)
            adapter.notifyDataSetChanged();
        binding.textSummary.setText(getString(R.string.gst_feature_dialog_summary,
                allFeatures.size(), visibleFeatures.size()));
        binding.textEmpty.setVisibility(visibleFeatures.isEmpty() ? View.VISIBLE : View.GONE);
    }

    private void requestPluginDetails() {
        Listener callback = listener;
        if (callback != null)
            callback.onPluginDetailsRequested(pluginName);
    }

    private void requestFeature(@NonNull GstFeature feature) {
        Listener callback = listener;
        if (callback != null)
            callback.onFeatureSelected(feature.getName());
    }

    @NonNull
    private static String orEmpty(@Nullable String text) {
        return text == null ? "" : text;
    }

    // ------------------------------------------------------------------ 列表

    private final class FeatureAdapter
            extends RecyclerView.Adapter<FeatureAdapter.FeatureViewHolder> {

        @NonNull
        @Override
        public FeatureViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            return new FeatureViewHolder(ListItemGstFeatureBinding.inflate(
                    LayoutInflater.from(parent.getContext()), parent, false));
        }

        @Override
        public void onBindViewHolder(@NonNull FeatureViewHolder holder, int position) {
            holder.bind(position);
        }

        @Override
        public int getItemCount() {
            return visibleFeatures.size();
        }

        private final class FeatureViewHolder extends RecyclerView.ViewHolder {

            private final ListItemGstFeatureBinding itemBinding;

            FeatureViewHolder(@NonNull ListItemGstFeatureBinding itemBinding) {
                super(itemBinding.getRoot());
                this.itemBinding = itemBinding;
            }

            void bind(int position) {
                if (position < 0 || position >= visibleFeatures.size())
                    return;
                GstFeature feature = visibleFeatures.get(position);

                itemBinding.textFeatureName.setText(feature.getName());
                String description = feature.getDescription();
                itemBinding.textFeatureDescription.setText(description);
                itemBinding.textFeatureDescription.setVisibility(
                        description.isEmpty() ? View.GONE : View.VISIBLE);
                itemBinding.getRoot().setOnClickListener(v -> requestFeature(feature));
            }
        }
    }
}
