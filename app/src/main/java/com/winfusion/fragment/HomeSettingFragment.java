package com.winfusion.fragment;

import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.navigation.NavDirections;
import androidx.navigation.fragment.NavHostFragment;
import androidx.recyclerview.widget.GridLayoutManager;

import com.winfusion.R;
import com.winfusion.adapter.HomeSettingAdapter;
import com.winfusion.databinding.FragmentHomeSettingsBinding;
import com.winfusion.model.HomeSettingModel;
import com.winfusion.model.MainActivityViewModel;
import com.winfusion.utils.LaunchMode;

import java.util.ArrayList;

public class HomeSettingFragment extends Fragment {

    private FragmentHomeSettingsBinding binding;

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
    }

    @Override
    public View onCreateView(@NonNull LayoutInflater inflater,
                             ViewGroup container, Bundle savedInstanceState) {

        binding = FragmentHomeSettingsBinding.inflate(inflater, container, false);

        MainActivityViewModel.setShowNavigation(requireActivity(), true);
        setupSettingsList();

        return binding.getRoot();
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        binding = null;
    }

    private void setupSettingsList() {
        GridLayoutManager gridLayoutManager = new GridLayoutManager(getContext(),
                getResources().getInteger(R.integer.setting_list_grid_columns));
        binding.listSettings.setLayoutManager(gridLayoutManager);

        HomeSettingAdapter homeSettingAdapter = new HomeSettingAdapter(createSettingOptionModels());
        binding.listSettings.setAdapter(homeSettingAdapter);
    }

    @NonNull
    private ArrayList<HomeSettingModel> createSettingOptionModels() {
        ArrayList<HomeSettingModel> models = new ArrayList<>();

        models.add(
                new HomeSettingModel.Builder()
                        .setTitleId(R.string.contents_manager)
                        .setDescriptionId(R.string.contents_manager_description)
                        .setIconId(R.drawable.ic_widgets)
                        .setClickTask(() -> {
                            HomeSettingFragmentDirections.ActionToContents action =
                                    HomeSettingFragmentDirections.actionToContents(
                                            LaunchMode.Standalone.name(),
                                            null,
                                            null
                                    );
                            NavHostFragment.findNavController(this).navigate(action);
                        })
                        .build()
        );

        models.add(
                new HomeSettingModel.Builder()
                        .setTitleId(R.string.debug_settings)
                        .setDescriptionId(R.string.debug_settings_description)
                        .setIconId(R.drawable.ic_build)
                        .setClickTask(() -> {
                            NavDirections action =
                                    HomeSettingFragmentDirections.actionToDebugSettings();
                            NavHostFragment.findNavController(this).navigate(action);
                        })
                        .build()
        );

        return models;
    }
}
