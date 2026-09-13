package com.winfusion.adapter;

import android.graphics.Bitmap;
import android.view.LayoutInflater;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.winfusion.R;
import com.winfusion.databinding.CardContainerBinding;
import com.winfusion.model.ContainerModel;
import com.winfusion.utils.UiUtils;

import java.util.ArrayList;

public class ContainerAdapter extends BaseListAdapter<ContainerModel, ContainerAdapter.ContainerViewHolder> {

    private final ContainerCallback containerCallback;

    public ContainerAdapter(@Nullable ArrayList<ContainerModel> sourceList,
                            @NonNull ContainerCallback containerCallback) {

        super(sourceList);
        this.containerCallback = containerCallback;
    }

    @NonNull
    @Override
    public ContainerViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        CardContainerBinding binding = CardContainerBinding.inflate(
                LayoutInflater.from(parent.getContext()), parent, false);
        return new ContainerViewHolder(binding, containerCallback);
    }

    public static class ContainerViewHolder extends BaseListAdapter.BaseViewHolder<ContainerModel> {

        private static final long DOUBLE_CLICK_THRESHOLD_MS = 300;

        private final CardContainerBinding binding;
        private final ContainerCallback containerCallback;
        private long lastClickTime;

        public ContainerViewHolder(@NonNull CardContainerBinding binding,
                                   @NonNull ContainerCallback containerCallback) {

            super(binding);
            this.binding = binding;
            this.containerCallback = containerCallback;
        }

        @Override
        public void bind(@NonNull ContainerModel model) {
            binding.textTitle.setText(model.getName());
            binding.textTitle.setSelected(true);

            Bitmap icon = model.getContainer().getIconLoader().getIcon();
            if (icon != null)
                binding.imageIcon.setImageBitmap(icon);
            else
                binding.imageIcon.setImageResource(R.drawable.ic_container);

            binding.cardMain.setOnClickListener(v -> {
                long now = System.currentTimeMillis();
                if (now - lastClickTime < DOUBLE_CLICK_THRESHOLD_MS) {
                    lastClickTime = 0;
                    containerCallback.startContainer(model);
                } else {
                    lastClickTime = now;
                    UiUtils.showShortToast(v.getContext(), R.string.container_launch_hint);
                }
            });

            binding.cardMain.setOnLongClickListener(v -> {
                containerCallback.editContainer(model);
                return true;
            });
        }
    }

    public interface ContainerCallback {

        void startContainer(@NonNull ContainerModel model);

        void editContainer(@NonNull ContainerModel model);
    }
}
