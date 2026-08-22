package com.winfusion.model;

import android.view.View;

import androidx.annotation.NonNull;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.ViewModel;
import androidx.lifecycle.ViewModelProvider;
import androidx.lifecycle.ViewModelStoreOwner;

import com.winfusion.R;

public class MainActivityViewModel extends ViewModel {

    private final MutableLiveData<Boolean> showNavigation;

    public MainActivityViewModel() {
        showNavigation = new MutableLiveData<>();
        showNavigation.setValue(true);
    }

    public MutableLiveData<Boolean> getShowNavigationLiveData() {
        return showNavigation;
    }

    public void setShowNavigation(boolean show) {
        showNavigation.setValue(show);
    }

    public static void setShowNavigation(@NonNull ViewModelStoreOwner owner, boolean show) {
        MainActivityViewModel mainActivityViewModel = new ViewModelProvider(owner)
                .get(MainActivityViewModel.class);
        mainActivityViewModel.setShowNavigation(show);
    }

}

