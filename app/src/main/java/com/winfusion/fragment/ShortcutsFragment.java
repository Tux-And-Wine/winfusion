package com.winfusion.fragment;

import static android.view.View.GONE;
import static android.view.View.VISIBLE;

import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.fragment.app.Fragment;
import androidx.navigation.Navigation;
import androidx.recyclerview.widget.GridLayoutManager;

import com.winfusion.R;
import com.winfusion.adapter.ShortcutAdapter;
import com.winfusion.databinding.FragmentShortcutsBinding;
import com.winfusion.feature.manager.Shortcut;
import com.winfusion.feature.manager.ShortcutManager;
import com.winfusion.model.ShortcutModel;
import com.winfusion.utils.LaunchMode;

import java.util.ArrayList;

public class ShortcutsFragment extends Fragment implements ShortcutManager.Listener {

    private FragmentShortcutsBinding binding;
    private ShortcutAdapter shortcutAdapter;

    @Override
    public void onResume() {
        super.onResume();
        // 切换 tab 或从外部页面回到这里时会走到这里；同一 Activity 里从子页面返回不会触发，
        // 那种情况由 onShortcutsChanged() 兜住。
        updateList();
    }

    @Override
    public void onStart() {
        super.onStart();
        ShortcutManager.getInstance().addListener(this);
    }

    @Override
    public void onStop() {
        ShortcutManager.getInstance().removeListener(this);
        super.onStop();
    }

    @Override
    public void onShortcutsChanged() {
        if (binding != null)
            updateList();
    }

    public View onCreateView(@NonNull LayoutInflater inflater,
                             ViewGroup container, Bundle savedInstanceState) {

        binding = FragmentShortcutsBinding.inflate(inflater, container, false);

        setupShortcutList();
        binding.swipeRefresh.setOnRefreshListener(() -> {
            updateList();
            binding.swipeRefresh.setRefreshing(false);
        });

        return binding.getRoot();
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        binding = null;
        shortcutAdapter = null;
    }

    private void setupShortcutList() {
        GridLayoutManager gridLayoutManager = new GridLayoutManager(requireContext(),
                getResources().getInteger(R.integer.shortcut_list_grid_columns));
        binding.listShortcuts.setLayoutManager(gridLayoutManager);
        shortcutAdapter = new ShortcutAdapter(new ArrayList<>(), new ShortcutAdapter.ShortcutCallback() {

            @Override
            public void startShortcut(@NonNull ShortcutModel model) {
                Bundle args = new Bundle();
                args.putString("mode", LaunchMode.Shortcut.name());
                args.putString("uuid", model.getShortcut().getUUID());
                Navigation.findNavController(requireActivity(), R.id.fragment_container)
                        .navigate(R.id.activity_wine, args);
            }

            @Override
            public void editShortcut(@NonNull ShortcutModel model) {
                Bundle args = new Bundle();
                args.putString("shortcut_uuid", model.getShortcut().getUUID());
                Navigation.findNavController(requireActivity(), R.id.fragment_container)
                        .navigate(R.id.nav_shortcut_properties, args);
            }
        });

        binding.listShortcuts.setAdapter(shortcutAdapter);
    }

    private void updateList() {
        ShortcutManager.getInstance().refreshShortcuts();
        ArrayList<ShortcutModel> models = new ArrayList<>();
        for (Shortcut shortcut : ShortcutManager.getInstance().getShortcuts())
            models.add(new ShortcutModel(shortcut));

        shortcutAdapter.replaceList(models);
        if (models.isEmpty()) {
            binding.textNotice.setVisibility(VISIBLE);
            binding.listShortcuts.setVisibility(GONE);
        } else {
            binding.textNotice.setVisibility(GONE);
            binding.listShortcuts.setVisibility(VISIBLE);
        }
    }
}
