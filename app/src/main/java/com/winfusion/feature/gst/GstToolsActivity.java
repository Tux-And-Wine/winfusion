package com.winfusion.feature.gst;

import android.content.Context;
import android.os.Bundle;
import android.text.Editable;
import android.util.Log;
import android.util.TypedValue;
import android.view.LayoutInflater;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.StringRes;
import androidx.appcompat.app.AppCompatActivity;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.textview.MaterialTextView;
import com.winfusion.R;
import com.winfusion.databinding.ActivityGstToolsBinding;
import com.winfusion.databinding.ListItemGstPluginBinding;
import com.winfusion.dialog.TextOutputDialogFragment;
import com.winfusion.utils.LifecycleUi;
import com.winfusion.utils.SimpleTextWatcher;
import com.winfusion.utils.UiUtils;

import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.Consumer;

/**
 * GStreamer 工具页：查看插件清单、查询单个插件详情、打印黑名单、做解码自检，
 * 以及勾选禁用不需要的插件。
 * <p>
 * 页面本身不依赖容器的运行状态：插件目录、GStreamer 二进制与环境变量都来自 rootfs
 * （HOME 用 App 私有目录，见 {@link GstEnvironment}），所以容器没启动也能用。
 * 所有 gst 命令都在一条串行队列上跑——它们共用同一个注册表缓存文件，并发执行没有意义。
 * </p>
 */
public class GstToolsActivity extends AppCompatActivity {

    private static final String TAG = "GstTools";

    /** 列表行里最多预览几个特性名，其余只显示总数（点进去看完整清单）。 */
    private static final int FEATURE_PREVIEW_COUNT = 3;

    private static final String OUTPUT_DIALOG_TAG = "GstToolsOutputDialog";
    private static final String SELF_TEST_DIALOG_TAG = "GstToolsSelfTestDialog";
    private static final String LIVE_DIALOG_TAG = "GstToolsLiveDialog";
    private static final String FEATURE_DIALOG_TAG = "GstToolsFeatureDialog";

    private ActivityGstToolsBinding binding;
    private PluginAdapter adapter;

    /** 正在跑（或刚跑完）的解码自检；页面销毁时结束它。 */
    @Nullable
    private GstSelfTestSession selfTestSession;

    /** 全部插件文件（未过滤）。 */
    private final ArrayList<GstPluginFile> allFiles = new ArrayList<>();

    /** 展示中的行（过滤后的插件 + 命中的特性预览），与适配器内容保持同步。 */
    private final ArrayList<RowItem> visibleRows = new ArrayList<>();

    /** 插件名 → 特性，来自最近一次 gst-inspect 的输出（或它的落盘缓存）。 */
    private final HashMap<String, List<GstFeature>> featuresByPlugin = new HashMap<>();

    /** 最近一次插件清单的统计，用于标题下方的概览。 */
    @Nullable
    private GstInspectParser.Catalogue catalogue;

    /** 命令串行执行；daemon 线程，进程退出不会因为它在跑 gst 而挂住。 */
    private final ExecutorService executor = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "gst-tools");
        thread.setDaemon(true);
        return thread;
    });

    /** 在跑的后台任务，onDestroy 时统一取消。 */
    private final Set<Future<?>> activeTasks = new CopyOnWriteArraySet<>();

    /** 过滤关键字（小写去空格）。 */
    private String filter = "";

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        binding = ActivityGstToolsBinding.inflate(getLayoutInflater());
        setContentView(binding.getRoot());
        UiUtils.setActivityNotFullscreen(this);

        setupAppBar();
        setupSearch();
        setupList();
        reloadPlugins(false);
    }

    @Override
    protected void onDestroy() {
        // 先收起弹窗：super.onDestroy() 之后 FragmentManager 已进入销毁流程，
        // 此时再提交事务是未定义行为
        dismissOutput();
        dismissFeaturePicker();
        dismissLiveOutput();
        // 自检是被这个页面拉起来的：页面没了就结束进程、关掉日志文件
        closeSelfTest();
        for (Future<?> task : activeTasks)
            task.cancel(true);
        activeTasks.clear();
        executor.shutdownNow();
        binding = null;
        adapter = null;
        super.onDestroy();
    }

    private void setupAppBar() {
        binding.layoutAppbar.textTitle.setText(R.string.gst_tools);
        // 标题栏高度固定为一档 actionBarSize：正文型说明（概览/提示）塞进去会被裁掉，
        // 统一改放在列表上方（text_summary / text_hint）。
        binding.layoutAppbar.textDescription.setVisibility(View.GONE);
        binding.layoutAppbar.toolbar.setOnClickListener(v ->
                getOnBackPressedDispatcher().onBackPressed());
        binding.layoutAppbar.toolbar.inflateMenu(R.menu.menu_gst_tools);
        binding.layoutAppbar.toolbar.setOnMenuItemClickListener(this::onMenuItemSelected);
    }

    private boolean onMenuItemSelected(@NonNull MenuItem item) {
        int id = item.getItemId();
        if (id == R.id.action_refresh) {
            reloadPlugins(true);
            return true;
        }
        if (id == R.id.action_self_test) {
            showSelfTestDialog();
            return true;
        }
        if (id == R.id.action_full_list) {
            showFullPluginList();
            return true;
        }
        if (id == R.id.action_blacklist) {
            showBlacklist();
            return true;
        }
        return false;
    }

    private void setupSearch() {
        binding.editSearch.addTextChangedListener(new SimpleTextWatcher() {
            @Override
            public void afterTextChanged(@NonNull Editable s) {
                filter = s.toString().trim().toLowerCase(Locale.ROOT);
                renderFiles();
            }
        });
    }

    private void setupList() {
        adapter = new PluginAdapter();
        binding.listPlugins.setLayoutManager(new LinearLayoutManager(this));
        binding.listPlugins.setAdapter(adapter);
    }

    // ------------------------------------------------------------------ 数据加载

    /**
     * 刷新插件列表。
     * <p>
     * 分两步：先用上次落盘的清单缓存把页面渲染出来（毫秒级），再跑
     * {@code gst-inspect-1.0} 取最新清单并回写缓存。两步都在同一条串行队列上，
     * 先后顺序有保证。「重新扫描」跳过缓存，并先删掉注册表缓存强制全量重扫。
     * </p>
     *
     * @param rebuildRegistry true 表示先删掉注册表缓存强制全量重扫（「重新扫描」菜单）
     */
    private void reloadPlugins(boolean rebuildRegistry) {
        setLoading(true);
        if (!rebuildRegistry)
            showCachedCatalogue();
        refreshCatalogue(rebuildRegistry);
    }

    /**
     * 第一步：目录扫描（很便宜）+ 上次的清单缓存，先让页面有内容可看。
     */
    private void showCachedCatalogue() {
        runTask(() -> new PluginData(GstPluginManager.scan(this),
                GstCatalogueCache.load(this), null), this::applyPluginData);
    }

    /**
     * 第二步：跑 gst-inspect 拿最新清单，成功后回写缓存。
     */
    private void refreshCatalogue(boolean rebuildRegistry) {
        runTask(() -> {
            if (rebuildRegistry)
                deleteRegistryCache();

            GstPluginManager.Snapshot snapshot = GstPluginManager.scan(this);
            GstInspectParser.Catalogue parsed = null;
            GstCommandRunner.Result result = null;
            if (snapshot.available() && GstEnvironment.isAvailable()) {
                result = GstCommandRunner.run(this, GstCommands.TIMEOUT_LIST_MS,
                        GstCommands.listPlugins());
                if (result.isSuccess() || !result.lines().isEmpty())
                    parsed = GstInspectParser.parseFeatures(result.lines());
                if (parsed != null)
                    GstCatalogueCache.save(this, parsed);
            }
            return new PluginData(snapshot, parsed, result);
        }, data -> {
            setLoading(false);
            if (data == null) {
                UiUtils.showShortToast(this, R.string.gst_command_failed);
                return;
            }
            GstCommandRunner.Result result = data.result();
            if (result != null && !result.isSuccess())
                showFailedCommand(result);
            applyPluginData(data);
        });
    }

    /**
     * 把一次加载的产物铺到界面上。
     * <p>
     * 缓存那一趟没有命令结果（{@code result} 为 null），此时不清空已有清单，
     * 免得概览在「未能读取插件清单」与真实数字之间闪一下；带命令结果的那一趟
     * 以它为准（哪怕解析失败，也要把过期的清单清掉）。
     * </p>
     */
    private void applyPluginData(@Nullable PluginData data) {
        if (data == null || binding == null)
            return;
        boolean authoritative = data.result() != null;
        if (data.catalogue() != null || authoritative) {
            featuresByPlugin.clear();
            if (data.catalogue() != null)
                featuresByPlugin.putAll(data.catalogue().featuresByPlugin());
            catalogue = data.catalogue();
        }
        applySnapshot(data.snapshot());
    }

    /**
     * 命令没跑成功（缺库、权限、超时等）时把输出摊开，避免只看到「0 个插件」这种结果。
     */
    private void showFailedCommand(@NonNull GstCommandRunner.Result result) {
        ArrayList<String> lines = new ArrayList<>();
        lines.add(result.commandLine());
        lines.add("");
        if (result.timedOut())
            lines.add(getString(R.string.gst_command_timeout));
        lines.addAll(result.lines());
        if (result.lines().isEmpty())
            lines.add(getString(R.string.gst_no_output));
        showOutput(R.string.gst_full_list, lines);
    }

    /**
     * 用快照重建列表，特性信息沿用内存里的映射（禁用操作不需要重跑 gst-inspect）。
     */
    private void applySnapshot(@NonNull GstPluginManager.Snapshot snapshot) {
        allFiles.clear();
        for (GstPluginFile file : snapshot.files()) {
            List<GstFeature> features = featuresByPlugin.get(file.getPluginName());
            allFiles.add(file.withFeatures(features == null
                    ? Collections.emptyList() : features));
        }
        renderFiles();
    }

    private void renderFiles() {
        if (binding == null)
            return;

        boolean filtering = !filter.isEmpty();
        int hitFeatureCount = 0;

        visibleRows.clear();
        for (GstPluginFile file : allFiles) {
            List<GstFeature> preview;
            int hits = 0;
            if (filtering) {
                // 过滤时先看特性是否命中；一个插件可能有几百个特性，只留前几个做预览
                ArrayList<GstFeature> matched = null;
                for (GstFeature feature : file.getFeatures()) {
                    if (!feature.matches(filter))
                        continue;
                    hits++;
                    if (matched == null)
                        matched = new ArrayList<>(FEATURE_PREVIEW_COUNT);
                    if (matched.size() < FEATURE_PREVIEW_COUNT)
                        matched.add(feature);
                }
                // 特性没命中时，插件名/文件名仍然可以命中
                if (hits == 0 && !file.matchesName(filter))
                    continue;
                preview = matched == null ? Collections.emptyList() : matched;
            } else {
                List<GstFeature> features = file.getFeatures();
                preview = features.subList(0, Math.min(features.size(), FEATURE_PREVIEW_COUNT));
            }
            hitFeatureCount += hits;
            visibleRows.add(new RowItem(file, preview, hits));
        }

        if (adapter != null)
            adapter.submit(visibleRows);

        updateSummary(filtering, hitFeatureCount);
        updateEmptyState();
    }

    private void updateSummary(boolean filtering, int hitFeatureCount) {
        if (binding == null)
            return;
        boolean available = GstEnvironment.isAvailable();
        // 工具不可用时由列表中央的空状态统一说明，这里的概览与操作提示不再重复一遍
        binding.textSummary.setVisibility(available ? View.VISIBLE : View.GONE);
        binding.textHint.setVisibility(available ? View.VISIBLE : View.GONE);
        if (!available)
            return;

        if (filtering) {
            // 搜索时最想知道的是「命中了多少」：插件数、特性数，以及总文件数作参照
            binding.textSummary.setText(getString(R.string.gst_summary_filtered,
                    visibleRows.size(), hitFeatureCount, allFiles.size()));
            return;
        }

        int disabledCount = 0;
        for (GstPluginFile file : allFiles) {
            if (file.isDisabledOnDisk())
                disabledCount++;
        }
        GstInspectParser.Catalogue current = catalogue;
        if (current == null) {
            binding.textSummary.setText(
                    getString(R.string.gst_summary_no_inspect, allFiles.size(), disabledCount));
            return;
        }
        binding.textSummary.setText(getString(R.string.gst_summary,
                allFiles.size(), disabledCount, current.pluginCount(), current.featureCount()));
    }

    private void updateEmptyState() {
        if (binding == null)
            return;
        boolean show;
        int messageResId;
        if (!GstEnvironment.isAvailable()) {
            show = true;
            messageResId = R.string.gst_plugins_unavailable;
        } else if (allFiles.isEmpty()) {
            show = true;
            messageResId = R.string.gst_plugins_empty;
        } else if (visibleRows.isEmpty()) {
            show = true;
            messageResId = R.string.gst_plugin_no_match;
        } else {
            show = false;
            messageResId = 0;
        }
        binding.textEmpty.setVisibility(show ? View.VISIBLE : View.GONE);
        if (show)
            binding.textEmpty.setText(messageResId);
    }

    private void setLoading(boolean loading) {
        if (binding == null)
            return;
        binding.progress.setVisibility(loading ? View.VISIBLE : View.GONE);
    }

    // ------------------------------------------------------------------ 菜单动作

    /**
     * 展示 gst-inspect 的原始插件清单（菜单里「全部插件信息」）。
     */
    private void showFullPluginList() {
        if (!checkToolAvailable())
            return;
        ArrayList<String> header = new ArrayList<>();
        header.add(GstCommandRunner.displayCommand(GstCommands.listPlugins()));
        header.add("");
        runCommand(R.string.gst_full_list, GstCommands.listPlugins(), header,
                GstCommands.TIMEOUT_LIST_MS);
    }

    /**
     * 打印插件黑名单。
     */
    private void showBlacklist() {
        if (!checkToolAvailable())
            return;
        ArrayList<String> header = new ArrayList<>();
        header.add(GstCommandRunner.displayCommand(GstCommands.printBlacklist()));
        header.add("");
        runCommand(R.string.gst_blacklist, GstCommands.printBlacklist(), header,
                GstCommands.TIMEOUT_BLACKLIST_MS);
    }

    /**
     * 查询单个插件的详细信息（长按列表行，或特性弹窗里的「插件详情」）。
     */
    private void showPluginDetails(@NonNull GstPluginFile file) {
        inspectPlugin(file.getPluginName(), R.string.gst_plugin_details,
                file.isDisabledOnDisk());
    }

    /**
     * 查看单个特性的详情：{@code gst-inspect-1.0 <特性名>}。
     * <p>
     * 比插件级清单细得多——Factory Details、Pad Templates、Caps、
     * Element Properties 都在这一层，用来判断某个元素能不能用。
     * </p>
     */
    private void showFeatureDetails(@NonNull String featureName) {
        inspectPlugin(featureName, R.string.gst_feature_details, false);
    }

    /**
     * 打开插件的特性清单弹窗；清单缺失（插件禁用中，或 gst-inspect 没列出它）时
     * 直接退回插件详情，避免弹出一个空列表。
     */
    private void showPluginFeatures(@NonNull GstPluginFile file) {
        if (!checkToolAvailable())
            return;
        List<GstFeature> features = file.getFeatures();
        if (features.isEmpty()) {
            showPluginDetails(file);
            return;
        }
        dismissFeaturePicker();
        GstFeatureDialogFragment.newInstance(new FeaturePickerListener(), file.getPluginName(),
                        features, filter)
                .show(getSupportFragmentManager(), FEATURE_DIALOG_TAG);
    }

    /**
     * 跑 {@code gst-inspect-1.0 <名字>} 并按名字类型给出标题。
     *
     * @param name        插件名或特性名
     * @param titleResId  输出弹窗标题
     * @param disabledNote 是否附加「该插件处于禁用状态」的说明
     */
    private void inspectPlugin(@NonNull String name, @StringRes int titleResId,
                               boolean disabledNote) {
        if (!checkToolAvailable())
            return;
        ArrayList<String> header = new ArrayList<>();
        header.add(GstCommandRunner.displayCommand(GstCommands.inspect(name)));
        header.add("");
        if (disabledNote)
            header.add(getString(R.string.gst_plugin_details_disabled));
        runCommand(titleResId, GstCommands.inspect(name), header,
                GstCommands.TIMEOUT_INSPECT_MS);
    }

    private void runCommand(@StringRes int titleResId, @NonNull List<String> command,
                            @NonNull List<String> header, long timeoutMs) {
        setLoading(true);
        runTask(() -> GstCommandRunner.run(this, timeoutMs, command), result -> {
            setLoading(false);
            ArrayList<String> lines = new ArrayList<>(header);
            if (result == null) {
                lines.add(getString(R.string.gst_command_failed));
            } else {
                if (result.timedOut())
                    lines.add(getString(R.string.gst_command_timeout));
                lines.addAll(result.lines());
                if (result.lines().isEmpty())
                    lines.add(getString(R.string.gst_no_output));
            }
            showOutput(titleResId, lines);
        });
    }

    /**
     * 解码自检入口：上一次还在跑时直接切回实时输出窗口，
     * 否则弹出参数输入框（媒体文件、视频/音频解码器、GST_DEBUG 等）。
     */
    private void showSelfTestDialog() {
        if (!checkToolAvailable())
            return;
        GstSelfTestSession current = selfTestSession;
        if (current != null && current.state() == GstSelfTestSession.State.RUNNING) {
            UiUtils.showShortToast(this, R.string.gst_live_reopened);
            showLiveOutput(current);
            return;
        }
        GstSelfTestDialogFragment dialog = new GstSelfTestDialogFragment(this::runSelfTest);
        dialog.show(getSupportFragmentManager(), SELF_TEST_DIALOG_TAG);
    }

    /**
     * 解码自检：立即开始播放，并当场把输出实时显示出来。
     * <p>
     * 不经过任何加载动画——进程一起来就有输出，界面直接进实时弹窗；
     * 输出同时完整写入 {@code /sdcard/Download/WinFusion/gst_debug.txt}。
     * </p>
     */
    private void runSelfTest(@NonNull GstSelfTestRequest request) {
        closeSelfTest();
        GstSelfTestSession session = GstSelfTestSession.start(getApplicationContext(), request);
        selfTestSession = session;
        showLiveOutput(session);
    }

    /**
     * 结束上一次自检：停进程并等日志文件收尾，避免两次自检同时写同一个文件。
     */
    private void closeSelfTest() {
        GstSelfTestSession current = selfTestSession;
        selfTestSession = null;
        if (current != null)
            current.close();
    }

    /**
     * 勾选/取消勾选：先把选择写进配置，再做一次幂等同步并刷新列表。
     */
    private void onPluginToggled(@NonNull GstPluginFile file, boolean disabled) {
        setLoading(true);
        runTask(() -> {
            GstPluginManager.updateDisabled(this, file.getFileName(), disabled);
            GstPluginManager.SyncResult syncResult = GstPluginManager.sync(this);
            return new ToggleOutcome(syncResult, GstPluginManager.scan(this));
        }, outcome -> {
            setLoading(false);
            if (outcome == null) {
                UiUtils.showShortToast(this, R.string.gst_plugin_operation_failed);
                reloadPlugins(false);
                return;
            }
            applySnapshot(outcome.snapshot());
            if (outcome.syncResult().hasFailure()) {
                UiUtils.showShortToast(this, R.string.gst_plugin_operation_failed);
            } else {
                UiUtils.showShortToast(this, getString(disabled
                        ? R.string.gst_plugin_disabled_toast : R.string.gst_plugin_enabled_toast,
                        file.getPluginName()));
            }
        });
    }

    private boolean checkToolAvailable() {
        if (GstEnvironment.isAvailable())
            return true;
        UiUtils.showShortToast(this, R.string.gst_plugins_unavailable);
        return false;
    }

    private void deleteRegistryCache() {
        try {
            Files.deleteIfExists(GstEnvironment.getRegistryFile(this));
        } catch (IOException e) {
            Log.w(TAG, "Failed to delete the GStreamer registry cache.", e);
        }
    }

    // ------------------------------------------------------------------ 后台任务

    /**
     * 在后台执行任务，完成后切回主线程回调；页面销毁后回调直接丢弃。
     */
    private <T> void runTask(@NonNull Callable<T> task, @NonNull Consumer<T> onResult) {
        FutureTask<Void> future = new FutureTask<>(() -> {
            T value;
            try {
                value = task.call();
            } catch (Throwable t) {
                Log.e(TAG, "Background task failed.", t);
                value = null;
            }
            final T result = value;
            LifecycleUi.post(this, () -> {
                // owner 的生命周期由 LifecycleUi 把关，这里只需挡住「视图先于页面释放」的情况
                if (binding == null)
                    return;
                onResult.accept(result);
            });
            return null;
        }) {
            @Override
            protected void done() {
                activeTasks.remove(this);
            }
        };
        activeTasks.add(future);
        try {
            executor.execute(future);
        } catch (RejectedExecutionException e) {
            // 页面销毁后线程池已关闭，任务直接丢弃
            activeTasks.remove(future);
            setLoading(false);
        }
    }

    private void showOutput(@StringRes int titleResId, @NonNull List<String> lines) {
        dismissOutput();
        TextOutputDialogFragment.newInstance(titleResId, lines)
                .show(getSupportFragmentManager(), OUTPUT_DIALOG_TAG);
    }

    private void dismissOutput() {
        TextOutputDialogFragment dialog = (TextOutputDialogFragment) getSupportFragmentManager()
                .findFragmentByTag(OUTPUT_DIALOG_TAG);
        if (dialog != null)
            dialog.dismissAllowingStateLoss();
    }

    private void showLiveOutput(@NonNull GstSelfTestSession session) {
        dismissLiveOutput();
        new GstLiveOutputDialogFragment(session).show(getSupportFragmentManager(),
                LIVE_DIALOG_TAG);
    }

    private void dismissLiveOutput() {
        GstLiveOutputDialogFragment dialog = (GstLiveOutputDialogFragment)
                getSupportFragmentManager().findFragmentByTag(LIVE_DIALOG_TAG);
        if (dialog != null)
            dialog.dismissAllowingStateLoss();
    }

    private void dismissFeaturePicker() {
        GstFeatureDialogFragment dialog = (GstFeatureDialogFragment) getSupportFragmentManager()
                .findFragmentByTag(FEATURE_DIALOG_TAG);
        if (dialog != null)
            dialog.dismissAllowingStateLoss();
    }

    /**
     * 特性弹窗的回调。点特性只跑命令、不关弹窗：输出弹窗叠在它上面，
     * 关掉输出还能接着点下一个特性。
     */
    private final class FeaturePickerListener implements GstFeatureDialogFragment.Listener {

        @Override
        public void onFeatureSelected(@NonNull String featureName) {
            showFeatureDetails(featureName);
        }

        @Override
        public void onPluginDetailsRequested(@NonNull String pluginName) {
            inspectPlugin(pluginName, R.string.gst_plugin_details, false);
        }
    }

    /** 列表行：插件文件 + 行内要展示的特性预览。 */
    private record RowItem(@NonNull GstPluginFile file,
                           @NonNull List<GstFeature> preview,
                           int hitCount) {
    }

    /** 插件清单一次加载的全部产物。 */
    private record PluginData(@NonNull GstPluginManager.Snapshot snapshot,
                              @Nullable GstInspectParser.Catalogue catalogue,
                              @Nullable GstCommandRunner.Result result) {
    }

    /** 一次禁用/启用操作的结果。 */
    private record ToggleOutcome(@NonNull GstPluginManager.SyncResult syncResult,
                                 @NonNull GstPluginManager.Snapshot snapshot) {
    }

    // ------------------------------------------------------------------ 列表

    private class PluginAdapter extends RecyclerView.Adapter<PluginAdapter.Holder> {

        private final ArrayList<RowItem> items = new ArrayList<>();

        void submit(@NonNull List<RowItem> rows) {
            items.clear();
            items.addAll(rows);
            notifyDataSetChanged();
        }

        @NonNull
        @Override
        public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            return new Holder(ListItemGstPluginBinding.inflate(
                    LayoutInflater.from(parent.getContext()), parent, false));
        }

        @Override
        public void onBindViewHolder(@NonNull Holder holder, int position) {
            holder.bind(position);
        }

        @Override
        public int getItemCount() {
            return items.size();
        }

        private class Holder extends RecyclerView.ViewHolder {

            private final ListItemGstPluginBinding itemBinding;

            Holder(@NonNull ListItemGstPluginBinding itemBinding) {
                super(itemBinding.getRoot());
                this.itemBinding = itemBinding;
            }

            void bind(int position) {
                if (position < 0 || position >= items.size())
                    return;
                RowItem row = items.get(position);
                GstPluginFile file = row.file();

                itemBinding.textFileName.setText(file.getDisplayFileName());
                itemBinding.textDetail.setText(buildDetail(row));
                bindState(itemBinding.textState, file.isDisabledOnDisk());

                // 先摘掉监听再设置状态，避免复用行时把绑定过程当成用户操作
                itemBinding.checkboxPlugin.setOnCheckedChangeListener(null);
                itemBinding.checkboxPlugin.setChecked(file.isDisabledOnDisk());
                itemBinding.checkboxPlugin.setOnCheckedChangeListener(
                        (button, checked) -> onPluginToggled(file, checked));

                itemBinding.getRoot().setOnClickListener(v -> showPluginFeatures(file));
                itemBinding.getRoot().setOnLongClickListener(v -> {
                    // 长按直接看插件级详情，省一次点击
                    showPluginDetails(file);
                    return true;
                });
            }

            @NonNull
            private String buildDetail(@NonNull RowItem row) {
                GstPluginFile file = row.file();
                String names = joinNames(row.preview());

                if (row.hitCount() > 0) {
                    // 搜索命中的是特性：直接把这几个特性摆出来，用户找的就是它们
                    return file.getPluginName() + " · " + (row.preview().size() < row.hitCount()
                            ? getString(R.string.gst_plugin_features_matched_preview,
                            row.hitCount(), file.getFeatureCount(), names)
                            : getString(R.string.gst_plugin_features_matched,
                            row.hitCount(), file.getFeatureCount(), names));
                }

                List<GstFeature> features = file.getFeatures();
                if (features.isEmpty())
                    return file.getPluginName() + " · " + getString(R.string.gst_plugin_no_features);
                // 只预览前几个：libav 这类插件有 400+ 个特性，整串拼出来既撑高行也白白拖慢绑定
                return file.getPluginName() + " · " + (row.preview().size() < features.size()
                        ? getString(R.string.gst_plugin_features_preview, features.size(), names)
                        : getString(R.string.gst_plugin_features, features.size(), names));
            }

            @NonNull
            private String joinNames(@NonNull List<GstFeature> features) {
                StringBuilder builder = new StringBuilder();
                for (GstFeature feature : features) {
                    if (builder.length() > 0)
                        builder.append(", ");
                    builder.append(feature.getName());
                }
                return builder.toString();
            }

            private void bindState(@NonNull MaterialTextView view, boolean disabled) {
                Context context = view.getContext();
                if (disabled) {
                    view.setText(R.string.gst_plugin_state_disabled);
                    view.setBackgroundResource(R.drawable.bg_status_not_installed);
                    view.setTextColor(resolveColor(context,
                            com.google.android.material.R.attr.colorOnTertiaryContainer));
                } else {
                    view.setText(R.string.gst_plugin_state_enabled);
                    view.setBackgroundResource(R.drawable.bg_status_installed);
                    view.setTextColor(resolveColor(context,
                            com.google.android.material.R.attr.colorOnPrimaryContainer));
                }
            }
        }
    }

    /**
     * 从主题里取颜色，取不到时退回深灰，避免出现全透明文字。
     */
    private static int resolveColor(@NonNull Context context, int attr) {
        TypedValue value = new TypedValue();
        if (context.getTheme().resolveAttribute(attr, value, true))
            return value.data;
        return 0xFF1A1A1A;
    }
}
