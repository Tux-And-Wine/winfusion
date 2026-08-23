package com.winfusion.fragment;

import android.app.Activity;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.activity.OnBackPressedCallback;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.DialogFragment;
import androidx.fragment.app.Fragment;
import androidx.navigation.NavDirections;
import androidx.navigation.fragment.NavHostFragment;
import androidx.recyclerview.widget.LinearLayoutManager;

import com.winfusion.R;
import com.winfusion.databinding.FragmentSettingsBinding;
import com.winfusion.feature.setting.DebugSettingsConfig;
import com.winfusion.feature.setting.adapter.SettingAdapter;
import com.winfusion.feature.setting.adapter.SettingAdapterAgent;
import com.winfusion.feature.setting.provider.DebugSettingsProvider;
import com.winfusion.feature.setting.provider.SettingsProvider;
import com.winfusion.model.MainActivityViewModel;

import java.util.Deque;
import java.util.LinkedList;

/**
 * 全局调试设置页。
 * 提供 Wine 调试、Box64 日志、日志文件写入等全局调试设置。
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
        MainActivityViewModel.setShowNavigation(requireActivity(), false);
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
        SettingsProvider provider = new DebugSettingsProvider(requireContext());
        adapter = new SettingAdapter(provider.models(), provider.root().getLabelKey(),
                createAgent());
        binding.listSettings.setAdapter(adapter);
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
                throw new UnsupportedOperationException("Debug settings has no activities.");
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
