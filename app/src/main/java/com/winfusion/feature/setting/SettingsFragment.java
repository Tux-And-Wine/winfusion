package com.winfusion.feature.setting;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.activity.OnBackPressedCallback;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.DialogFragment;
import androidx.fragment.app.Fragment;
import androidx.lifecycle.ViewModel;
import androidx.lifecycle.ViewModelProvider;
import androidx.navigation.NavDirections;
import androidx.navigation.fragment.NavHostFragment;
import androidx.recyclerview.widget.DefaultItemAnimator;
import androidx.recyclerview.widget.LinearLayoutManager;

import com.winfusion.R;
import com.winfusion.databinding.FragmentSettingsBinding;
import com.winfusion.feature.manager.Container;
import com.winfusion.feature.manager.ContainerManager;
import com.winfusion.feature.manager.Shortcut;
import com.winfusion.feature.manager.ShortcutManager;
import com.winfusion.feature.setting.adapter.SettingAdapter;
import com.winfusion.feature.setting.adapter.SettingAdapterAgent;
import com.winfusion.feature.setting.key.SettingWrapper;
import com.winfusion.feature.setting.provider.SettingsProvider;
import com.winfusion.utils.CardGroupDecoration;
import com.winfusion.utils.LaunchMode;

import java.util.Deque;
import java.util.LinkedList;

public abstract class SettingsFragment extends Fragment {

    private FragmentSettingsBinding binding;
    private SettingsFragmentViewModel viewModel;
    private SettingAdapter adapter;
    private SettingAdapterAgent agent;
    private LinearLayoutManager layoutManager;
    /** 分组圆角装饰器。重建列表时要先摘掉它，否则会一层层叠上去。 */
    private CardGroupDecoration cardDecoration;
    protected Container container;
    protected Shortcut shortcut;

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        viewModel = new ViewModelProvider(requireActivity()).get(SettingsFragmentViewModel.class);
        if (viewModel.backStack == null)
            viewModel.backStack = new LinkedList<>();
        switch (getMode()) {
            case Container ->
                    container = ContainerManager.getInstance().getContainerByUUID(getUUID());
            case Shortcut -> shortcut = ShortcutManager.getInstance().getShortcutByUUID(getUUID());
            case Standalone -> {
                // do nothing
            }
        }
        setupAgent();
    }

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container,
                             @Nullable Bundle savedInstanceState) {

        binding = FragmentSettingsBinding.inflate(inflater, container, false);
        setupSettingList();
        setupBackPress();
        setupAppbar();
        return binding.getRoot();
    }

    @Override
    public void onResume() {
        super.onResume();
        // 整表重绑，而不是只刷离开前点的那一项。
        // 设置项的值不是一对一独立的：Vulkan 驱动与 OpenGL 驱动指向同一份 mesa 包、
        // DirectX 8-11 与 12 共用前缀里的 DLL，改一处往往有两三行要跟着变；
        // 而列表是 ListAdapter + AsyncListDiffer，子页切进切出时 submitList 过的
        // position 与点击时记录的未必对得上，只刷单项会出现「选完了还显示旧值」。
        // 设置页的项数是几十级，整表重绑的代价可以忽略。
        if (adapter != null)
            adapter.notifyAllItemsChanged();
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        binding = null;
        adapter = null;
        layoutManager = null;
        cardDecoration = null;
    }

    @Override
    public void onDetach() {
        super.onDetach();
        if (isSaveOnDetached()) {
            switch (getMode()) {
                case Container -> {
                    // 手柄 API 搬进设置项之后，环境变量列表里升级前留下的那一行就是第二份
                    // 真相；设置项一旦存过值就把它删掉（没存过时删了会丢掉用户原来的选择，
                    // 所以由 wrapper 自己判断）。
                    //
                    // 存盘一律用管理器里**当前**那个对象：本页面 onCreate 时拿到的是当时的
                    // 实例，之后容器页每次 resume 都会刷新缓存。万一实例被换过，读旧对象再
                    // 整份写回就会把别处（例如组件管理页）刚存进去的改动覆盖掉，所以这里
                    // 现取一次，取不到才退回手里这个。
                    Container live = ContainerManager.getInstance().getContainerByUUID(getUUID());
                    Container target = live != null ? live : container;
                    SettingWrapper wrapper = new SettingWrapper(target.getConfig());
                    wrapper.pruneGamepadApiEnvVar();
                    wrapper.pruneWineSyncEnvVars();
                    target.saveConfig();
                    // 改名、换图标都在这个页面改，写完盘要让容器页立刻看到新样子：容器页在
                    // ViewPager2 里一直是 resumed 的，退回去不会触发 onResume，只靠生命周期
                    // 回调它永远不刷新。
                    ContainerManager.getInstance().notifyContainersChanged();
                }
                case Shortcut -> shortcut.saveConfig();
                case Standalone -> {
                    // do nothing
                }
            }
        }
        viewModel.lastItemPosition = 0;
        viewModel.backStack = null;
    }

    protected Config getConfig() {
        return switch (getMode()) {
            case Container -> container.getConfig();
            case Shortcut -> shortcut.getConfig();
            case Standalone -> throw new IllegalArgumentException("Not support standalone.");
        };
    }

    @NonNull
    protected abstract SettingsProvider getProvider();

    @NonNull
    protected SettingAdapter getAdapter() {
        if (adapter == null)
            throw new IllegalStateException("Adapter has not been created.");
        return adapter;
    }

    @NonNull
    protected abstract String getUUID();

    @NonNull
    protected abstract LaunchMode getMode();

    protected abstract boolean isSaveOnDetached();

    private void setupBackPress() {
        requireActivity().getOnBackPressedDispatcher().addCallback(
                getViewLifecycleOwner(),
                new OnBackPressedCallback(true) {

                    @Override
                    public void handleOnBackPressed() {
                        if (!adapter.onBackPressed()) {
                            setEnabled(false);
                            NavHostFragment
                                    .findNavController(SettingsFragment.this)
                                    .popBackStack();
                        }
                    }
                }
        );
    }

    private void setupAgent() {
        agent = new SettingAdapterAgent() {
            @NonNull
            @Override
            public Deque<SettingAdapter.BackModel> getBackStack() {
                return viewModel.backStack;
            }

            @NonNull
            @Override
            public ViewPosition getViewPosition() {
                int position = layoutManager.findFirstVisibleItemPosition();
                View firstVisbleView = layoutManager.findViewByPosition(position);
                return new ViewPosition(position, firstVisbleView == null ? 0 : firstVisbleView.getTop());
            }

            @Override
            public void setViewPosition(@NonNull ViewPosition position) {
                layoutManager.scrollToPositionWithOffset(position.position(), position.offset());
            }

            @Override
            public void showDialogFragment(@NonNull DialogFragment dialog) {
                dialog.show(getParentFragmentManager(), null);
            }

            @Override
            public void toActivity(@NonNull Class<? extends Activity> activityClass,
                                   @NonNull Bundle bundle, int adapterPosition) {

                viewModel.lastItemPosition = adapterPosition;
                Intent intent = new Intent(requireActivity(), activityClass);
                intent.putExtras(bundle);
                startActivity(intent);
            }

            @Override
            public void toDirection(@NonNull NavDirections directions, int adapterPosition) {
                NavHostFragment.findNavController(SettingsFragment.this)
                        .navigate(directions);
            }

            @Override
            public void toFragment(int fragmentId, @Nullable Bundle bundle, int adapterPosition) {
                NavHostFragment.findNavController(SettingsFragment.this)
                        .navigate(fragmentId, bundle);
            }

            @Override
            public void updateTitle(int titleId) {
                binding.layoutAppbar.textTitle.setText(titleId);
            }
        };
    }

    /**
     * 进入设置页时直接打开的页面（组）键；默认打开根页面。
     * 子类（如容器设置）可重写以从容器属性页定位到具体分组。
     */
    @Nullable
    protected String getInitialPageKey() {
        return null;
    }

    private void setupSettingList() {
        layoutManager = new LinearLayoutManager(getContext());
        layoutManager.setOrientation(LinearLayoutManager.VERTICAL);
        binding.listSettings.setLayoutManager(layoutManager);
        adapter = new SettingAdapter(getProvider().models(), getProvider().root().getLabelKey(),
                agent, getInitialPageKey());
        binding.listSettings.setAdapter(adapter);

        // 插入/删除照旧播动画，只把「位移」的时长压到 0。
        // 动态页（图形、模拟设置）切换一项就会重排整套行：同一个键的行可能从上一段挪到
        // 下一段，默认的位移动画会把它从旧位置一路滑过去，看起来像卡片穿过别的分组。
        // 位移本身没有信息量，落地即可；新增与删除的淡入淡出是有的。
        DefaultItemAnimator itemAnimator = new DefaultItemAnimator();
        itemAnimator.setMoveDuration(0);
        binding.listSettings.setItemAnimator(itemAnimator);

        // 每行都是卡片，分组首/中/末的圆角由装饰器按「相邻行是不是分组标题」自动设置。
        // 分组标题本身不是卡片，夹在两组之间，天然把上面的卡片块和下面的分开。
        int outerRadius = getResources().getDimensionPixelSize(R.dimen.radius_card_outer);
        int innerRadius = getResources().getDimensionPixelSize(R.dimen.radius_card_inner);
        /* 先摘掉上一份：rebuildSettingList() 会重新走一遍这里，装饰器是加在
         * RecyclerView 上的，不清掉就变成两层、三层，圆角与间距会算重复。 */
        if (cardDecoration != null)
            binding.listSettings.removeItemDecoration(cardDecoration);
        cardDecoration = new CardGroupDecoration(outerRadius, innerRadius,
                position -> adapter.getItemViewType(position) == SettingAdapter.VIEW_TYPE_LABEL);
        binding.listSettings.addItemDecoration(cardDecoration);

        onSettingAdapterCreated();
    }

    /**
     * 重建设置列表（重新创建适配器与提供器）。
     * 用于 Wine 架构（x86_64 / ARM64EC）等结构性变化后刷新组结构。
     */
    protected void rebuildSettingList() {
        if (binding == null)
            return;
        setupSettingList();
    }

    /**
     * 设置项列表 adapter 创建完成后的钩子。
     * 子类可在此为提供器注入刷新回调等。
     */
    protected void onSettingAdapterCreated() {
    }

    private void setupAppbar() {
        String description = switch (getMode()) {
            case Container -> {
                if (container == null)
                    throw new IllegalArgumentException("Invalid container: " + getUUID());
                yield new SettingWrapper(container.getConfig()).getContainerInfoName();
            }
            case Shortcut -> {
                if (shortcut == null)
                    throw new IllegalArgumentException("Invalid shortcut: " + getUUID());
                yield new SettingWrapper(shortcut.getConfig()).getShortcutInfoName();

            }
            case Standalone -> "";
        };

        binding.layoutAppbar.toolbar.setOnClickListener(v ->
                requireActivity().getOnBackPressedDispatcher().onBackPressed());
        binding.layoutAppbar.textDescription.setText(description);
    }

    public static class SettingsFragmentViewModel extends ViewModel {

        private Deque<SettingAdapter.BackModel> backStack;
        private int lastItemPosition;
    }
}
