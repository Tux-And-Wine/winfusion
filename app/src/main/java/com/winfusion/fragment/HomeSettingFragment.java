package com.winfusion.fragment;

import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.navigation.Navigation;
import androidx.recyclerview.widget.LinearLayoutManager;

import com.winfusion.R;
import com.winfusion.adapter.HomeSettingAdapter;
import com.winfusion.databinding.FragmentHomeSettingsBinding;
import com.winfusion.feature.content.ContentManagerViewModel;
import com.winfusion.model.HomeSettingModel;
import com.winfusion.utils.CardGroupDecoration;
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

    /**
     * 设置入口是纵向的单列列表，每行一张独立卡片。
     *
     * <p>不画分隔线：行与行之间靠卡片自带的 1dp 垂直间距分开（见 item_about_row.xml）。
     * 整块容器 + 贯穿分隔线会把各行视觉上黏成一团，卡片化的细缝更干净。
     * </p>
     *
     * <p>固定单列：横竖屏都不拆两列 —— 设置列表拆列会打断阅读顺序，参考项目的设置页
     * 也始终是单列。
     * </p>
     */
    private void setupSettingsList() {
        HomeSettingAdapter homeSettingAdapter = new HomeSettingAdapter(createSettingOptionModels());

        binding.listSettings.setLayoutManager(new LinearLayoutManager(requireContext()));
        binding.listSettings.setAdapter(homeSettingAdapter);

        // 整列自成一个分组：首行上圆角、末行下圆角、中间接近方角。
        // 圆角数值与关于页、参考项目一致（外侧 24dp / 相邻侧 4dp）。
        // 数量直接用适配器当前数据：数据在构造时已确定，不必等 post。
        int count = homeSettingAdapter.getItemCount();
        if (count > 0) {
            float density = getResources().getDisplayMetrics().density;
            binding.listSettings.addItemDecoration(new CardGroupDecoration(
                    24f * density, 4f * density, new int[]{0}, new int[]{count}));
        }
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

        // 外观：深浅色与动态取色。单独一页 —— 改完要立刻整页重建（换肤），
        // 和通用设置里那些改完下次启动才生效的项放一起会让人以为也得重启。
        models.add(
                new HomeSettingModel.Builder()
                        .setTitleId(R.string.appearance)
                        .setDescriptionId(R.string.appearance_description)
                        .setIconId(R.drawable.ic_dark_mode)
                        .setClickTask(() -> {
                            Navigation.findNavController(requireActivity(), R.id.fragment_container)
                                    .navigate(R.id.nav_appearance_settings);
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
