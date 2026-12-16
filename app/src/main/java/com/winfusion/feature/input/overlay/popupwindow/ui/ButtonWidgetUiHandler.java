package com.winfusion.feature.input.overlay.popupwindow.ui;

import static android.view.View.GONE;
import static android.view.View.VISIBLE;

import android.content.Context;
import android.view.LayoutInflater;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.winfusion.R;
import com.winfusion.databinding.DialogEditTextBinding;
import com.winfusion.databinding.LayoutButtonWidgetEditorBinding;
import com.winfusion.databinding.ListItemBindingBinding;
import com.winfusion.feature.input.overlay.bind.Binding;
import com.winfusion.feature.input.overlay.widget.ButtonWidget;
import com.winfusion.utils.NoFilterArrayAdapter;
import com.winfusion.utils.UiUtils;

public class ButtonWidgetUiHandler extends UiHandler<LayoutButtonWidgetEditorBinding> {

    private boolean fromUser = true;
    private final BindingUiHandler bindingUiHandler = new BindingUiHandler();

    public ButtonWidgetUiHandler(@NonNull Context context, @NonNull Runnable onConfigUpdatedCallback) {
        super(context, onConfigUpdatedCallback);
    }

    @Override
    protected LayoutButtonWidgetEditorBinding onCreateView(@NonNull Context context) {
        LayoutButtonWidgetEditorBinding b = LayoutButtonWidgetEditorBinding.inflate(
                LayoutInflater.from(context));
        setupUi(b);
        return b;
    }

    @Override
    protected void onWidgetChanged() {
        updateUi();
    }

    private void setupUi(@NonNull LayoutButtonWidgetEditorBinding binding) {
        Context context = binding.getRoot().getContext();

        /* 展开列表要给 entries（已翻译的文案），values 是写进配置的枚举名；喂 values 的话
         * 下拉里会露出 Circle / Square / Rect 这些英文名。 */
        binding.autoTextShape.setAdapter(new NoFilterArrayAdapter<>(
                context,
                android.R.layout.simple_dropdown_item_1line,
                context.getResources().getStringArray(R.array.button_widget_shape_entries)
        ));

        binding.autoTextShape.setOnItemClickListener((parent, view, position, id) -> {
            String shapeName = context.getResources().getStringArray(R.array.button_widget_shape_values)[position];
            getWidget().getConfig().shape = ButtonWidget.Shape.valueOf(shapeName);
            callConfigUpdate();
        });

        binding.switchToggle.setOnCheckedChangeListener((buttonView, isChecked) -> {
            if (!fromUser)
                return;

            ButtonWidget widget = getWidget();
            widget.getConfig().toggleSwitch = isChecked;
            callConfigUpdate();
        });

        binding.editText.setOnClickListener(v -> {
            ButtonWidget widget = getWidget();
            DialogEditTextBinding b2 = DialogEditTextBinding.inflate(LayoutInflater.from(context));
            b2.buttonCopy.setVisibility(GONE);
            b2.editText.setText(widget.getConfig().text);
            b2.editText.requestFocus();
            new MaterialAlertDialogBuilder(context)
                    .setTitle(R.string.text)
                    .setPositiveButton(android.R.string.ok, ((dialog, which) -> {
                        CharSequence text = b2.editText.getText();
                        if (text == null)
                            return;
                        binding.editText.setText(text.toString());
                        widget.getConfig().text = text.toString();
                        callConfigUpdate();
                    }))
                    .setNegativeButton(android.R.string.cancel, null)
                    .setView(b2.getRoot())
                    .create()
                    .show();
        });
    }

    private void updateUi() {
        ButtonWidget.Config config = getWidget().getConfig();
        fromUser = false;
        binding.autoTextShape.setText(UiUtils.getEntryByValue(
                binding.getRoot().getContext(),
                config.shape.name(),
                R.array.button_widget_shape_entries,
                R.array.button_widget_shape_values)
        );
        binding.switchToggle.setChecked(config.toggleSwitch);
        binding.editText.setText(config.text);

        /* 绑定槽位按需露出：新建的按钮只显示 1 个，填满一个才出现下一个。
         * 一个独立按钮最多 4 个绑定（同一按钮同时触发多个输入，即组合键），
         * 一次摆满 4 个空行会让人以为必须填 4 个。 */
        int slotCount = visibleBindingSlotCount(getWidget());
        updateBindingSlot(binding.bind1, 0, slotCount);
        updateBindingSlot(binding.bind2, 1, slotCount);
        updateBindingSlot(binding.bind3, 2, slotCount);
        updateBindingSlot(binding.bind4, 3, slotCount);
        fromUser = true;
    }

    private void updateBindingSlot(@NonNull ListItemBindingBinding slot, int index, int slotCount) {
        boolean visible = index < slotCount;
        slot.getRoot().setVisibility(visible ? VISIBLE : GONE);
        if (visible)
            bindingUiHandler.update(slot, buildBindingProvider(index));
    }

    /**
     * 该露出几个绑定槽位：已填的槽位再往后留一个空的，上限由控件自身决定
     * （按钮 1 个，组合键 {@link ButtonWidget#MaxBindingCount} 个）。
     *
     * @param widget 当前编辑的按钮类控件
     * @return 可见槽位数，至少 1
     */
    private static int visibleBindingSlotCount(@NonNull ButtonWidget widget) {
        int used = 0;
        for (Binding binding : widget.getConfig().bindings) {
            if (binding != null)
                used++;
        }
        return Math.min(widget.getBindingCount(), Math.max(1, used + 1));
    }

    private BindingUiHandler.BindingProvider buildBindingProvider(int index) {
        return new BindingUiHandler.BindingProvider() {
            @Nullable
            @Override
            public Binding getBinding() {
                return getWidget().getConfig().bindings[index];
            }

            @Override
            public void updateBinding(@Nullable Binding binding) {
                getWidget().getConfig().bindings[index] = binding;
                /* 槽位数量是按已填数量现算的：绑定一变就得重走一遍，否则填完第一个
                 * 不会露出第二个，组合键永远只配得上一个绑定。 */
                onWidgetChanged();
                callConfigUpdate();
            }
        };
    }

    @NonNull
    private ButtonWidget getWidget() {
        return (ButtonWidget) super.widget;
    }
}
