package com.winfusion.fragment;

import static android.view.View.GONE;
import static android.view.View.VISIBLE;

import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.navigation.Navigation;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.LinearLayoutManager;

import com.winfusion.R;
import com.winfusion.adapter.ContainerAdapter;
import com.winfusion.databinding.FragmentContainersBinding;
import com.winfusion.dialog.EditTextDialogFragment;
import com.winfusion.dialog.EditTextDialogFragmentArgs;
import com.winfusion.feature.manager.Container;
import com.winfusion.feature.setting.GlobalSettingsConfig;
import com.winfusion.feature.setting.key.SettingOptions;
import com.winfusion.feature.setting.key.SettingWrapper;
import com.winfusion.feature.manager.ContainerManager;
import com.winfusion.model.ContainerModel;
import com.winfusion.utils.LaunchMode;
import com.winfusion.utils.UiUtils;

import java.util.ArrayList;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class ContainersFragment extends Fragment implements ContainerManager.Listener {

    /**
     * 默认命名的容器：中文「容器 N」（旧版本曾生成不带空格的「容器N」），英文「Container N」。
     * 前缀与文案保持一致，匹配时允许前缀与数字之间有无空白，避免文案调整后递增失效。
     */
    private static final Pattern DEFAULT_CONTAINER_NAME_PATTERN =
            Pattern.compile("(?:容器|Container)\\s*(\\d+)");

    private FragmentContainersBinding binding;
    private ContainerAdapter containerAdapter;
    private boolean listMode;

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container,
                             @Nullable Bundle savedInstanceState) {

        binding = FragmentContainersBinding.inflate(inflater, container, false);

        setupContainerList();
        binding.swipeRefresh.setOnRefreshListener(() -> {
            updateList();
            binding.swipeRefresh.setRefreshing(false);
        });
        binding.buttonCreate.setOnClickListener(v -> showCreateContainerDialog());
        applyLayoutMode(
                GlobalSettingsConfig.getInstance().getContainerLayout()
                        == SettingOptions.ContainerLayout.List,
                false);

        return binding.getRoot();
    }

    /**
     * 当前是否处于列表视图。
     *
     * <p>供 MainActivity 决定顶栏「切换视图」按钮该显示哪个图标。</p>
     */
    public boolean isListMode() {
        return listMode;
    }

    /**
     * 切换图标 / 列表视图，并把选择写进全局设置。
     *
     * <p>入口在顶栏（MainActivity 的 {@code action_view_mode}），
     * 由 Activity 转发到这里，不再由页面内的悬浮按钮触发。</p>
     */
    public void toggleLayoutMode() {
        applyLayoutMode(!listMode, true);
    }

    @Override
    public void onStart() {
        super.onStart();
        ContainerManager.getInstance().addListener(this);
    }

    @Override
    public void onStop() {
        ContainerManager.getInstance().removeListener(this);
        super.onStop();
    }

    @Override
    public void onResume() {
        super.onResume();
        // 从容器里退回来时会走到这里（那时整个 Activity 停过一轮）；在同一 Activity 里
        // 进出子页面则不会 —— 那种情况由 onContainersChanged 兜住。
        updateList();
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        binding = null;
        containerAdapter = null;
    }

    /**
     * 容器集合变了（新建 / 删除 / 复制 / 改名）。
     *
     * <p>这个页面在 {@code ViewPager2} 里一直是 resumed 的，从属性页退回来不会触发
     * {@link #onResume()}，所以「删完容器列表里还在」只能靠这条回调修掉。
     * </p>
     */
    @Override
    public void onContainersChanged() {
        if (binding != null)
            updateList();
    }

    private void setupContainerList() {
        binding.listContainers.setLayoutManager(new GridLayoutManager(requireContext(),
                getResources().getInteger(R.integer.container_list_grid_columns)));
        containerAdapter = new ContainerAdapter(new ArrayList<>(), new ContainerAdapter.ContainerCallback() {
            @Override
            public void startContainer(@NonNull ContainerModel model) {
                Bundle args = new Bundle();
                args.putString("mode", LaunchMode.Container.name());
                args.putString("uuid", model.getContainer().getUUID());
                Navigation.findNavController(requireActivity(), R.id.fragment_container)
                        .navigate(R.id.activity_wine, args);
            }

            @Override
            public void editContainer(@NonNull ContainerModel model) {
                Bundle args = new Bundle();
                args.putString("container_uuid", model.getContainer().getUUID());
                Navigation.findNavController(requireActivity(), R.id.fragment_container)
                        .navigate(R.id.nav_container_properties, args);
            }
        });
        binding.listContainers.setAdapter(containerAdapter);
        UiUtils.hideExtendedFloatingActionButtonOnScroll(binding.listContainers, binding.buttonCreate);
    }

    /**
     * 切换图标视图 / 列表视图。
     *
     * <p>两种视图的差异全在排布与行布局上：网格用 {@link GridLayoutManager}，列表用单列的
     * {@link LinearLayoutManager}；行布局由适配器按模式自己选。
     * </p>
     *
     * @param list     true 为列表视图
     * @param persist  是否把选择写进全局设置（用户点了才写，初始化时不要写）
     */
    private void applyLayoutMode(boolean list, boolean persist) {
        if (binding == null || containerAdapter == null)
            return;
        listMode = list;
        binding.listContainers.setLayoutManager(list
                ? new LinearLayoutManager(requireContext())
                : new GridLayoutManager(requireContext(),
                getResources().getInteger(R.integer.container_list_grid_columns)));
        containerAdapter.setListMode(list);
        if (persist) {
            GlobalSettingsConfig.getInstance().setContainerLayout(list
                    ? SettingOptions.ContainerLayout.List
                    : SettingOptions.ContainerLayout.Grid);
        }
    }

    private void updateList() {
        if (binding == null || containerAdapter == null)
            return;
        ContainerManager.getInstance().refreshContainers();
        ArrayList<ContainerModel> models = new ArrayList<>();
        for (Container container : ContainerManager.getInstance().getContainers())
            models.add(new ContainerModel(container));

        // 「上次使用」标记：启动链路每次拉起容器都会把 UUID 写进全局设置，这里只负责显示。
        containerAdapter.setLastUsedUuid(GlobalSettingsConfig.getInstance().getLastContainerUUID());
        containerAdapter.replaceList(models);
        if (models.isEmpty()) {
            binding.textNotice.setVisibility(VISIBLE);
            binding.listContainers.setVisibility(GONE);
        } else {
            binding.textNotice.setVisibility(GONE);
            binding.listContainers.setVisibility(VISIBLE);
        }
    }

    private void showCreateContainerDialog() {
        EditTextDialogFragment dialogFragment = new EditTextDialogFragment(
                result -> {
                    if (binding == null)
                        return;
                    binding.swipeRefresh.setRefreshing(true);
                    ContainerManager.getInstance().createContainer(result);
                    // 列表由 ContainerManager 的变化通知刷新，这里不用再调 updateList()
                    binding.swipeRefresh.setRefreshing(false);
                }, null);

        dialogFragment.setArguments(new EditTextDialogFragmentArgs.Builder(R.string.container_name,
                nextContainerName()).build().toBundle());

        dialogFragment.show(getParentFragmentManager(), null);
    }

    private String nextContainerName() {
        int max = 0;
        for (Container container : ContainerManager.getInstance().getContainers()) {
            String name = new SettingWrapper(container.getConfig()).getContainerInfoName();
            if (name == null)
                continue;
            Matcher matcher = DEFAULT_CONTAINER_NAME_PATTERN.matcher(name.trim());
            if (!matcher.matches())
                continue;
            try {
                max = Math.max(max, Integer.parseInt(matcher.group(1)));
            } catch (NumberFormatException ignored) {
            }
        }
        return getString(R.string.container_default_name, max + 1);
    }
}
