package com.winfusion.adapter;

import androidx.annotation.NonNull;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentActivity;
import androidx.viewpager2.adapter.FragmentStateAdapter;

import com.winfusion.fragment.ContainersFragment;
import com.winfusion.fragment.HomeSettingFragment;
import com.winfusion.fragment.ShortcutsFragment;

public class MainPagerAdapter extends FragmentStateAdapter {

    private static final int PAGE_COUNT = 3;

    public MainPagerAdapter(@NonNull FragmentActivity activity) {
        super(activity);
    }

    @NonNull
    @Override
    public Fragment createFragment(int position) {
        switch (position) {
            case 0:
                return new ContainersFragment();
            case 1:
                return new ShortcutsFragment();
            case 2:
                return new HomeSettingFragment();
            default:
                throw new IllegalArgumentException("Invalid page position: " + position);
        }
    }

    @Override
    public int getItemCount() {
        return PAGE_COUNT;
    }
}
