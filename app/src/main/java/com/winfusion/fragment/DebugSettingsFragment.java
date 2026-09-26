package com.winfusion.fragment;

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
import androidx.fragment.app.FragmentManager;
import androidx.lifecycle.ViewModelProvider;
import androidx.navigation.NavDirections;
import androidx.navigation.fragment.NavHostFragment;
import androidx.recyclerview.widget.LinearLayoutManager;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.winfusion.R;
import com.winfusion.databinding.FragmentSettingsBinding;
import com.winfusion.dialog.EnvironmentProgressDialogFragment;
import com.winfusion.feature.setting.DebugSettingsConfig;
import com.winfusion.feature.setting.adapter.SettingAdapter;
import com.winfusion.feature.setting.adapter.SettingAdapterAgent;
import com.winfusion.feature.setting.provider.DebugSettingsProvider;
import com.winfusion.feature.setting.provider.SettingsProvider;
import com.winfusion.model.EnvironmentInstallViewModel;

import java.util.Deque;
import java.util.LinkedList;

/**
 * 全局调试设置页。
 * 提供 Wine 调试、Box64 日志、日志文件写入等全局调试设置，
 * 以及“重装 Rootfs”这一不必改版本号即可换 rootfs 的入口。
 */
public class DebugSettingsFragment extends Fragment {

    private FragmentSettingsBinding binding;
    private SettingAdapter adapter;
    private LinearLayoutManager layoutManager;
    private final Deque<SettingAdapter.BackModel> backStack = new LinkedList<>();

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
    public void onDestroyView() {
        super.onDestroyView();
        binding = null;
        adapter = null;
        layoutManager = null;
    }

    @Override
    public void onDetach() {
        super.onDetach();
        DebugSettingsConfig.getInstance().save();
        backStack.clear();
    }

    private void setupBackPress() {
        requireActivity().getOnBackPressedDispatcher().addCallback(
                getViewLifecycleOwner(),
                new OnBackPressedCallback(true) {

                    @Override
                    public void handleOnBackPressed() {
                        if (!adapter.onBackPressed()) {
                            setEnabled(false);
                            NavHostFragment
                                    .findNavController(DebugSettingsFragment.this)
                                    .popBackStack();
                        }
                    }
                }
        );
    }

    private void setupSettingList() {
        layoutManager = new LinearLayoutManager(getContext());
        layoutManager.setOrientation(LinearLayoutManager.VERTICAL);
        binding.listSettings.setLayoutManager(layoutManager);
        SettingsProvider provider = new DebugSettingsProvider(requireContext(),
                this::confirmRootfsReinstall, this::confirmWineReinstall);
        adapter = new SettingAdapter(provider.models(), provider.root().getLabelKey(),
                createAgent());
        binding.listSettings.setAdapter(adapter);
    }

    /**
     * 确认后重装 Rootfs。
     * <p>
     * 重装只清 rootfs 中 {@code home} 之外的内容——用户容器与 Wine prefix 都会保留，
     * 但位于 {@code rootfs/opt/wine} 的内置 wine 需要跟着重新解压，耗时较长，
     * 所以先让用户确认。
     * </p>
     */
    private void confirmRootfsReinstall() {
        new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.reinstall_rootfs)
                .setMessage(R.string.reinstall_rootfs_confirm_message)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(android.R.string.ok, (dialog, which) -> startRootfsReinstall())
                .show();
    }

    /**
     * 发起重装并弹出进度对话框。
     * <p>
     * 进度更新与结束关闭都由 {@code MainActivity} 上同一份
     * {@link EnvironmentInstallViewModel} 的回调统一处理：对话框刻意挂在 Activity 的
     * FragmentManager 上并使用 {@link EnvironmentInstallViewModel#PROGRESS_DIALOG_TAG}，
     * 正是为了让那个结束回调能关掉这里弹出的对话框。
     * </p>
     */
    private void startRootfsReinstall() {
        if (isInstallDialogShowing())
            return;

        EnvironmentInstallViewModel viewModel = new ViewModelProvider(requireActivity())
                .get(EnvironmentInstallViewModel.class);
        if (!viewModel.reinstallRootfs())
            return;

        showInstallProgressDialog();
    }

    /**
     * 确认后重装内置 wine。
     * <p>
     * 只删 {@code rootfs/opt/wine} 再解压内置 wine 包，不动 rootfs 本体与容器数据，
     * 所以比「重装 Rootfs」快得多。仍然要先确认：重装期间容器不能正常使用。
     * </p>
     */
    private void confirmWineReinstall() {
        new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.reinstall_wine)
                .setMessage(R.string.reinstall_wine_confirm_message)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(android.R.string.ok, (dialog, which) -> startWineReinstall())
                .show();
    }

    /**
     * 发起重装 wine 并弹出进度对话框。
     */
    private void startWineReinstall() {
        if (isInstallDialogShowing())
            return;

        EnvironmentInstallViewModel viewModel = new ViewModelProvider(requireActivity())
                .get(EnvironmentInstallViewModel.class);
        if (!viewModel.reinstallWine())
            return;

        showInstallProgressDialog();
    }

    /**
     * 首次启动的自动安装、或上一次重装仍在进行时，进度对话框已在展示 —— 忽略重复触发。
     */
    private boolean isInstallDialogShowing() {
        return requireActivity().getSupportFragmentManager()
                .findFragmentByTag(EnvironmentInstallViewModel.PROGRESS_DIALOG_TAG) != null;
    }

    /**
     * 弹出环境安装进度对话框。
     * <p>
     * 进度更新与结束关闭都由 {@code MainActivity} 上同一份
     * {@link EnvironmentInstallViewModel} 的回调统一处理：对话框刻意挂在 Activity 的
     * FragmentManager 上并使用 {@link EnvironmentInstallViewModel#PROGRESS_DIALOG_TAG}，
     * 正是为了让那个结束回调能关掉这里弹出的对话框。
     * </p>
     */
    private void showInstallProgressDialog() {
        FragmentManager fragmentManager = requireActivity().getSupportFragmentManager();
        EnvironmentProgressDialogFragment progressDialog = new EnvironmentProgressDialogFragment();
        progressDialog.setTitle(getString(R.string.environment_configuring));
        progressDialog.setIndeterminate();
        progressDialog.show(fragmentManager, EnvironmentInstallViewModel.PROGRESS_DIALOG_TAG);
    }

    @NonNull
    private SettingAdapterAgent createAgent() {
        return new SettingAdapterAgent() {

            @NonNull
            @Override
            public Deque<SettingAdapter.BackModel> getBackStack() {
                return backStack;
            }

            @NonNull
            @Override
            public ViewPosition getViewPosition() {
                int position = layoutManager.findFirstVisibleItemPosition();
                View firstVisibleView = layoutManager.findViewByPosition(position);
                return new ViewPosition(position,
                        firstVisibleView == null ? 0 : firstVisibleView.getTop());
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
                startActivity(new Intent(requireContext(), activityClass).putExtras(bundle));
            }

            @Override
            public void toDirection(@NonNull NavDirections directions, int adapterPosition) {
                throw new UnsupportedOperationException("Debug settings has no directions.");
            }

            @Override
            public void toFragment(int fragmentId, @Nullable Bundle bundle, int adapterPosition) {
                throw new UnsupportedOperationException("Debug settings has no sub fragments.");
            }

            @Override
            public void updateTitle(int titleId) {
                binding.layoutAppbar.textTitle.setText(titleId);
            }
        };
    }

    private void setupAppbar() {
        binding.layoutAppbar.toolbar.setOnClickListener(v ->
                requireActivity().getOnBackPressedDispatcher().onBackPressed());
        binding.layoutAppbar.textTitle.setText(R.string.debug_settings);
        binding.layoutAppbar.textDescription.setVisibility(View.GONE);
    }
}
