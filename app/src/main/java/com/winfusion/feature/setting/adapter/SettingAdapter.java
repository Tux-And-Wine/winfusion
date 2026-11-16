package com.winfusion.feature.setting.adapter;

import static com.winfusion.feature.setting.model.Constants.FLAG_NON_RESETTABLE;

import android.view.LayoutInflater;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.recyclerview.widget.DiffUtil;
import androidx.recyclerview.widget.ListAdapter;
import androidx.viewbinding.ViewBinding;

import com.winfusion.databinding.ListItemSettingsCommonBinding;
import com.winfusion.databinding.ListItemSettingsHudPreviewBinding;
import com.winfusion.databinding.ListItemSettingsLabelBinding;
import com.winfusion.feature.setting.Config;
import com.winfusion.feature.setting.key.SettingKeys;
import com.winfusion.feature.setting.dialog.AutoTextDialogFragment;
import com.winfusion.feature.setting.dialog.EditTextDialogFragment;
import com.winfusion.feature.setting.dialog.HudItemsDialogFragment;
import com.winfusion.feature.setting.dialog.MultiSelectDialogFragment;
import com.winfusion.feature.setting.dialog.RestoreDefaultDialogFragment;
import com.winfusion.feature.setting.dialog.SingleChoiceDialogFragment;
import com.winfusion.feature.setting.dialog.SliderDialogFragment;
import com.winfusion.feature.setting.model.ActionModel;
import com.winfusion.feature.setting.model.AutoTextModel;
import com.winfusion.feature.setting.model.BaseModel;
import com.winfusion.feature.setting.model.GroupModel;
import com.winfusion.feature.setting.model.HudPreviewModel;
import com.winfusion.feature.setting.model.LabelModel;
import com.winfusion.feature.setting.model.MultiSelectModel;
import com.winfusion.feature.setting.model.SavableModel;
import com.winfusion.feature.setting.model.common.Resettable;
import com.winfusion.feature.setting.model.SingleChoiceModel;
import com.winfusion.feature.setting.model.SliderModel;
import com.winfusion.feature.setting.model.SwitchLinkModel;
import com.winfusion.feature.setting.model.SwitchModel;
import com.winfusion.feature.setting.model.TextModel;
import com.winfusion.feature.setting.model.action.ActivityAction;
import com.winfusion.feature.setting.model.action.BaseAction;
import com.winfusion.feature.setting.model.action.DirectionAction;
import com.winfusion.feature.setting.model.action.ExecuteAction;
import com.winfusion.feature.setting.model.action.FragmentAction;
import com.winfusion.feature.setting.viewholder.ActionViewHolder;
import com.winfusion.feature.setting.viewholder.BaseViewHolder;
import com.winfusion.feature.setting.viewholder.CommonSavableViewHolder;
import com.winfusion.feature.setting.viewholder.CommonViewHolder;
import com.winfusion.feature.setting.viewholder.HudPreviewViewHolder;
import com.winfusion.feature.setting.viewholder.LabelViewHolder;
import com.winfusion.feature.setting.viewholder.SwitchViewHolder;
import com.winfusion.feature.setting.viewholder.ViewHolderCallback;

import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.Objects;

public class SettingAdapter
        extends ListAdapter<BaseModel, BaseViewHolder<? extends BaseModel, ? extends ViewBinding>> {

    private static final int VIEW_TYPE_COMMON = 1;
    private static final int VIEW_TYPE_COMMON_SAVABLE = 2;
    private static final int VIEW_TYPE_SWITCH = 3;
    /** 分组标题行的视图类型。供列表装饰器判断分组边界。 */
    public static final int VIEW_TYPE_LABEL = 4;
    private static final int VIEW_TYPE_ACTION = 5;
    private static final int VIEW_TYPE_HUD_PREVIEW = 6;

    private final SettingAdapterAgent agent;
    private final Deque<BackModel> backStack;
    private final Map<String, BaseModel> modelMap;
    private String currentPageKey;
    private ViewHolderCallback viewHolderCallback;

    public SettingAdapter(@NonNull Map<String, BaseModel> modelMap, @NonNull String rootPageKey,
                          @NonNull SettingAdapterAgent agent) {
        this(modelMap, rootPageKey, agent, null);
    }

    /**
     * @param startPageKey 进入设置页时直接打开的页面（组）键；为空时打开根页面。
     *                     用于从容器属性页点击某一项后直接定位到对应分组。
     */
    public SettingAdapter(@NonNull Map<String, BaseModel> modelMap, @NonNull String rootPageKey,
                          @NonNull SettingAdapterAgent agent, @Nullable String startPageKey) {

        super(new DiffCallback());
        this.agent = agent;
        backStack = agent.getBackStack();
        this.modelMap = modelMap;

        updateModels();
        setupViewHolderCallback();

        String initialKey = (startPageKey != null && !startPageKey.isEmpty()) ? startPageKey : rootPageKey;
        if (backStack.isEmpty())
            setPageAndPush(initialKey);
        else
            peekAndSetPage();
    }


    @SuppressWarnings("unchecked")
    @Override
    public void onBindViewHolder(@NonNull BaseViewHolder holder, int position) {
        holder.bind(getCurrentList().get(position));
    }

    @NonNull
    @Override
    public BaseViewHolder<? extends BaseModel, ? extends ViewBinding> onCreateViewHolder(
            @NonNull ViewGroup parent, int viewType) {

        if (viewType == VIEW_TYPE_COMMON) {
            return new CommonViewHolder<>(createCommonBinding(parent), viewHolderCallback);
        } else if (viewType == VIEW_TYPE_COMMON_SAVABLE)
            return new CommonSavableViewHolder(createCommonBinding(parent), viewHolderCallback);
        else if (viewType == VIEW_TYPE_SWITCH)
            return new SwitchViewHolder(createCommonBinding(parent), viewHolderCallback);
        else if (viewType == VIEW_TYPE_LABEL)
            return new LabelViewHolder(createLabelBinding(parent), viewHolderCallback);
        else if (viewType == VIEW_TYPE_ACTION)
            return new ActionViewHolder(createCommonBinding(parent), viewHolderCallback);
        else if (viewType == VIEW_TYPE_HUD_PREVIEW)
            return new HudPreviewViewHolder(
                    ListItemSettingsHudPreviewBinding.inflate(LayoutInflater.from(parent.getContext()),
                            parent, false),
                    viewHolderCallback);
        throw new IllegalArgumentException("Unsupported ViewType: " + viewType);
    }

    @Override
    public int getItemViewType(int position) {
        BaseModel model = getCurrentList().get(position);
        if (model instanceof GroupModel) {
            return VIEW_TYPE_COMMON;
        } else if (model instanceof SingleChoiceModel || model instanceof SliderModel ||
                model instanceof TextModel || model instanceof AutoTextModel ||
                model instanceof MultiSelectModel) {
            return VIEW_TYPE_COMMON_SAVABLE;
        } else if (model instanceof SwitchModel || model instanceof SwitchLinkModel) {
            return VIEW_TYPE_SWITCH;
        } else if (model instanceof LabelModel) {
            return VIEW_TYPE_LABEL;
        } else if (model instanceof ActionModel) {
            return VIEW_TYPE_ACTION;
        } else if (model instanceof HudPreviewModel) {
            return VIEW_TYPE_HUD_PREVIEW;
        }
        throw new IllegalArgumentException("Unsupported model: " + model);
    }

    /**
     * 当按下返回键时，调用该方法。
     *
     * @return 如果返回栈不为空，则弹出页面并切换到该页面，返回 true，否则直接返回 false
     */
    public boolean onBackPressed() {
        if (backStack.size() <= 1)
            return false;

        popAndSetPage();
        return true;
    }

    /**
     * 重新组装当前页面。
     * <p>
     * 与 {@link #notifyAllItemsChanged()} 的区别：那个只重绑已有行，这个会重新读
     * {@link GroupModel#getChildrenKeys()} 并提交新列表，行的数量与顺序都可以变。
     * 用于「改一项设置就换一整套行」的场景（图形页切换驱动类型）。
     * </p>
     * <p>
     * 提交完成后必须再强制重绑一次。原因见 {@link DiffCallback#areContentsTheSame}：
     * 模型是唯一实例、键不变，DiffUtil 会认为每一行「内容没变」，于是新列表里位置不变
     * 的行（例如「驱动类型」自己）不会被重新 bind，显示的还是切换前的值；只有被插入 /
     * 删除的行才因为 ViewHolder 换绑而更新。表现就是「下面的行变了、上面那一行还是旧的」。
     * </p>
     */
    public void refreshCurrentPage() {
        if (currentPageKey == null)
            return;
        // commitCallback 在 diff 应用完成、列表已提交后于主线程执行，此时重绑是安全的。
        setPage(currentPageKey, this::notifyAllItemsChanged);
    }

    /**
     * 重绑全部可见项时带的 payload。
     *
     * <p>不带 payload 的 {@code notifyItemRangeChanged} 会让 RecyclerView 给每一行跑一次
     * 变更动画（同一行被当成「旧视图淡出、新视图淡入」）。两个后果都不想要：整屏闪一下
     * 很吵；更麻烦的是动画结束时会把根视图的 alpha 设回 1，行上的禁用透明度就被抹掉了，
     * 表现成「总开关关掉后置灰时有时无」。</p>
     *
     * <p>带非空 payload 时 {@code canReuseUpdatedViewHolder} 返回 true，视图原地重绑、
     * 不跑动画，行上自己设的透明度也就不会被动过。</p>
     */
    private static final Object PAYLOAD_REBIND = new Object();

    /**
     * 强制重绘全部可见项（不走 diff，用于模型数据变更后刷新）。
     */
    public void notifyAllItemsChanged() {
        int count = getItemCount();
        if (count > 0)
            notifyItemRangeChanged(0, count, PAYLOAD_REBIND);
    }

    private void setupViewHolderCallback() {
        viewHolderCallback = new ViewHolderCallback() {
            @Override
            public boolean onItemLongClick(int position) {
                List<BaseModel> list = getCurrentList();
                if (position < 0 || position >= list.size())
                    return false;

                BaseModel model = list.get(position);
                if (model.isDisabled())
                    return false;
                if (!model.hasFlag(FLAG_NON_RESETTABLE) && model instanceof Resettable) {
                    agent.showDialogFragment(new RestoreDefaultDialogFragment(model,
                            () -> notifyItemChanged(position)));
                    return true;
                }
                return false;
            }

            @Override
            public void onItemClick(int position) {
                List<BaseModel> list = getCurrentList();
                if (position < 0 || position >= list.size())
                    return;

                BaseModel model = list.get(position);
                if (model.isDisabled())
                    return;
                if (model instanceof AutoTextModel autoTextModel) {
                    agent.showDialogFragment(new AutoTextDialogFragment(autoTextModel,
                            () -> notifyItemChanged(position)));
                } else if (model instanceof TextModel textModel) {
                    agent.showDialogFragment(new EditTextDialogFragment(textModel,
                            () -> notifyItemChanged(position)));
                } else if (model instanceof SliderModel sliderModel) {
                    agent.showDialogFragment(new SliderDialogFragment(sliderModel,
                            () -> notifyItemChanged(position)));
                } else if (model instanceof SingleChoiceModel singleChoiceModel) {
                    // 单选改完后全量重绘（而不是只刷自己）：页面里可能挂着预览块这类
                    // 「内容跟随别的设置项走」的条目（如安卓 HUD 的预览要跟布局样式
                    // 联动），只刷单项它们就永远是旧样子。全量 rebind 都是幂等操作，
                    // 一屏列表的开销可以忽略。
                    //
                    // 例外：标记了 rebuildPageOnChange 的项（图形页的驱动类型）改的是
                    // 「这一页该有哪些行」，重绑只能更新已有行的内容，行本身不会增减，
                    // 所以必须重新组装页面。
                    agent.showDialogFragment(new SingleChoiceDialogFragment(singleChoiceModel,
                            singleChoiceModel.isRebuildPageOnChange()
                                    ? SettingAdapter.this::refreshCurrentPage
                                    : SettingAdapter.this::notifyAllItemsChanged));
                } else if (model instanceof MultiSelectModel multiSelectModel) {
                    // HUD「显示项目」用带排序的多选对话框（列表顺序=显示顺序）；
                    // 其他多选（如 Wine 调试频道）保持通用对话框不变。
                    if (SettingKeys.ContainerDisplayAndroidHudItems.key()
                            .equals(multiSelectModel.getDataKey())) {
                        agent.showDialogFragment(new HudItemsDialogFragment(multiSelectModel,
                                SettingAdapter.this::notifyAllItemsChanged));
                    } else {
                        agent.showDialogFragment(new MultiSelectDialogFragment(multiSelectModel,
                                SettingAdapter.this::notifyAllItemsChanged));
                    }
                } else if (model instanceof SwitchModel || model instanceof SwitchLinkModel) {
                    // 开关的值已由控件自身更新。这里重绑一次可见项：开关可能是某个组的
                    // 总开关（如日志总开关），它一变，同页其它行的禁用态就要跟着变。
                    notifyAllItemsChanged();
                } else if (model instanceof GroupModel groupModel) {
                    setPageAndPush(groupModel.getLabelKey());
                } else if (model instanceof ActionModel actionModel) {
                    for (BaseAction action : actionModel.getActions()) {
                        if (action instanceof ActivityAction activityAction) {
                            agent.toActivity(activityAction.getActivityClass(),
                                    activityAction.getBundle(), position);
                        } else if (action instanceof FragmentAction fragmentAction) {
                            agent.toFragment(fragmentAction.getId(), fragmentAction.getBundle(),
                                    position);
                        } else if (action instanceof DirectionAction directionAction) {
                            agent.toDirection(directionAction.getDirections(), position);
                        } else if (action instanceof ExecuteAction executeAction) {
                            // 就地执行、不跳转页面，返回栈保持原样（此处直接返回，
                            // 不执行下面的 replaceTopPage）。
                            executeAction.getCommand().run();
                            return;
                        } else {
                            throw new IllegalArgumentException("Unsupported action: " + action);
                        }

                        replaceTopPage();
                    }
                } else {
                    throw new IllegalArgumentException("Unsupported clickable item: " + model);
                }
            }

            @Override
            public void onItemClearButtonClick(int position) {
                List<BaseModel> list = getCurrentList();
                if (position < 0 || position >= list.size())
                    return;

                SavableModel savableModel = getSavableModel(position, list);
                Config.SourceType sourceType = savableModel.getCurrentSourceType();
                if (sourceType != null) {
                    savableModel.getConfig().get(savableModel.getCurrentSourceType())
                            .remove(savableModel.getDataKey());
                }

                notifyItemChanged(position);
            }

            @Override
            public void onItemChanged(int position) {
                notifyAllItemsChanged();
            }
        };
    }

    @NonNull
    private static SavableModel getSavableModel(int position, List<BaseModel> list) {
        BaseModel model = list.get(position);
        SavableModel savableModel;
        if (model instanceof SavableModel) {
            savableModel = (SavableModel) model;
        } else if (model instanceof ActionModel actionModel) {
            savableModel = actionModel.getSubModel();
            if (savableModel == null)
                throw new IllegalStateException("Sub model is null.");
        } else {
            throw new UnsupportedOperationException("Model cannot be cleared: " + model);
        }
        return savableModel;
    }

    private void setPageAndPush(@NonNull String key) {
        setPage(key, null);
        BackModel backModel = new BackModel(currentPageKey, agent.getViewPosition());
        backStack.push(backModel);
    }

    private void popAndSetPage() {
        backStack.pop();
        BackModel backModel = backStack.peek();
        if (backModel == null)
            throw new IllegalStateException("Back stack is empty.");
        setPage(backModel.key, () -> agent.setViewPosition(backModel.position));
    }

    private void peekAndSetPage() {
        BackModel backModel = backStack.peek();
        if (backModel == null)
            return;
        setPage(backModel.key, () -> agent.setViewPosition(backModel.position));
    }

    private void replaceTopPage() {
        backStack.pop();
        backStack.push(new BackModel(currentPageKey, agent.getViewPosition()));
    }

    private void setPage(@NonNull String key, @Nullable Runnable commitCallback) {
        currentPageKey = key;
        GroupModel model = (GroupModel) getModel(currentPageKey);
        ArrayList<BaseModel> models = new ArrayList<>();
        for (String childKey : model.getChildrenKeys()) {
            BaseModel child = getModel(childKey);
            // 被标成隐藏的项（SwitchLinkModel 的 hideWhenOn/hideWhenOff）不进列表。
            // 列表型的对话框不走这里，所以隐藏只影响「页面里有哪些行」。
            if (child.isHide())
                continue;
            models.add(child);
        }
        submitList(models, commitCallback);
        agent.updateTitle(model.getTitleId());
    }

    private void updateModels() {
        for (Map.Entry<String, BaseModel> entry : modelMap.entrySet()) {
            if (entry.getValue() instanceof SwitchLinkModel switchLinkModel)
                updateSwitchLinkedModel(switchLinkModel);
        }
    }

    private void updateSwitchLinkedModel(@NonNull SwitchLinkModel model) {
        boolean on = model.getValue().getAsBool();
        for (String key : model.getHideWhenOnKeys())
            getModel(key).setHide(on);
        for (String key : model.getHideWhenOffKeys())
            getModel(key).setHide(!on);
    }

    @NonNull
    private ListItemSettingsCommonBinding createCommonBinding(@NonNull ViewGroup parent) {
        return ListItemSettingsCommonBinding.inflate(LayoutInflater.from(parent.getContext()),
                parent, false);
    }

    @NonNull
    private ListItemSettingsLabelBinding createLabelBinding(@NonNull ViewGroup parent) {
        return ListItemSettingsLabelBinding.inflate(LayoutInflater.from(parent.getContext()),
                parent, false);
    }

    @NonNull
    private BaseModel getModel(@NonNull String key) {
        BaseModel model = modelMap.get(key);
        if (model == null)
            throw new IllegalStateException("Model not found: " + key);
        return model;
    }

    private static class DiffCallback extends DiffUtil.ItemCallback<BaseModel> {

        @Override
        public boolean areItemsTheSame(@NonNull BaseModel oldItem, @NonNull BaseModel newItem) {
            return Objects.equals(oldItem.getLabelKey(), newItem.getLabelKey());
        }

        @Override
        public boolean areContentsTheSame(@NonNull BaseModel oldItem, @NonNull BaseModel newItem) {
            // HUD 预览块的内容跟随「显示哪些项」的配置走：配置变了就算内容变了，
            // 强制重新 bind，预览图随之刷新。其余模型只有唯一实例、键不变，内容视为不变。
            if (oldItem instanceof HudPreviewModel oldPreview
                    && newItem instanceof HudPreviewModel newPreview)
                return Objects.equals(oldPreview.getItems(), newPreview.getItems())
                        && Objects.equals(oldPreview.getStyle(), newPreview.getStyle());
            return Objects.equals(oldItem.getLabelKey(), newItem.getLabelKey());
        }
    }

    public record BackModel(String key, SettingAdapterAgent.ViewPosition position) {

    }
}
