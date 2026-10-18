package com.winfusion.fragment;

import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.navigation.Navigation;
import androidx.recyclerview.widget.GridLayoutManager;

import com.winfusion.R;
import com.winfusion.adapter.HomeSettingAdapter;
import com.winfusion.databinding.FragmentHomeSettingsBinding;
import com.winfusion.feature.content.ContentManagerViewModel;
import com.winfusion.model.HomeSettingModel;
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
        HomeSettingAdapter homeSettingAdapter = new HomeSettingAdapter(createSettingOptionModels());

        // 卡片数为奇数时，最后一个占满整行，避免在网格中半宽留空
        final int spanCount = gridLayoutManager.getSpanCount();
        final int itemCount = homeSettingAdapter.getItemCount();
        gridLayoutManager.setSpanSizeLookup(new GridLayoutManager.SpanSizeLookup() {
            @Override
            public int getSpanSize(int position) {
                if (position == itemCount - 1 && itemCount % spanCount != 0)
                    return spanCount;
                return 1;
            }
        });

        binding.listSettings.setLayoutManager(gridLayoutManager);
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
                            Bundle args = new Bundle();
                            args.putString("mode", LaunchMode.Standalone.name());
                            args.putString("uuid", null);
                            args.putString("filter", null);
                            Navigation.findNavController(requireActivity(), R.id.fragment_container)
                                    .navigate(R.id.activity_content_manager, args);
                        })
                        .build()
        );

        // 音色库的导入/删除是全局的事，跟具体容器无关，所以入口放在这里，
        // 容器设置里只留「这个容器加载哪几个」（那是容器自己的配置）。
        models.add(
                new HomeSettingModel.Builder()
                        .setTitleId(R.string.midi_soundfont_manager)
                        .setDescriptionId(R.string.midi_soundfont_manager_description)
                        .setIconId(R.drawable.ic_piano)
                        .setClickTask(() -> {
                            Bundle args = new Bundle();
                            args.putString("mode", LaunchMode.Standalone.name());
                            args.putString("uuid", null);
                            args.putString("filter", ContentManagerViewModel.Filter.Soundfont.name());
                            Navigation.findNavController(requireActivity(), R.id.fragment_container)
                                    .navigate(R.id.activity_content_manager, args);
                        })
                        .build()
        );

        // 通用设置（总设置）：与具体容器无关的项都归这里，比如「容器里点开的链接怎么处理」。
        models.add(
                new HomeSettingModel.Builder()
                        .setTitleId(R.string.general_settings)
                        .setDescriptionId(R.string.general_settings_description)
                        .setIconId(R.drawable.ic_tune)
                        .setClickTask(() -> {
                            Navigation.findNavController(requireActivity(), R.id.fragment_container)
                                    .navigate(R.id.nav_general_settings);
                        })
                        .build()
        );

        models.add(
                new HomeSettingModel.Builder()
                        .setTitleId(R.string.debug_settings)
                        .setDescriptionId(R.string.debug_settings_description)
                        .setIconId(R.drawable.ic_build)
                        .setClickTask(() -> {
                            Navigation.findNavController(requireActivity(), R.id.fragment_container)
                                    .navigate(R.id.nav_debug_settings);
                        })
                        .build()
        );

        models.add(
                new HomeSettingModel.Builder()
                        .setTitleId(R.string.about)
                        .setDescriptionId(R.string.about_description)
                        .setIconId(R.drawable.ic_info)
                        .setClickTask(() -> {
                            Navigation.findNavController(requireActivity(), R.id.fragment_container)
                                    .navigate(R.id.nav_about);
                        })
                        .build()
        );

        return models;
    }
}
