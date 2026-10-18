package com.winfusion.model;

import androidx.annotation.NonNull;

import com.winfusion.feature.manager.Container;
import com.winfusion.feature.setting.key.SettingWrapper;

public class ContainerModel implements Comparable<ContainerModel> {

    private final String name;
    private final String wineVersion;
    private final String createdDate;
    private final Container container;

    public ContainerModel(@NonNull Container container) {
        SettingWrapper wrapper = new SettingWrapper(container.getConfig());
        name = wrapper.getContainerInfoName();
        wineVersion = resolveWineVersion(wrapper);
        createdDate = cutToDate(wrapper.getContainerInfoCreatedTime());
        this.container = container;
    }

    /**
     * 容器当前实际装着的 Wine 版本标识。
     * <p>
     * 优先取「已安装」那条（第一次启动时写下的），它才是真正在跑的那个；还没启动过的容器
     * 没这条记录，退回设置里选的版本，至少能看出它准备跑什么。
     * </p>
     */
    @NonNull
    private static String resolveWineVersion(@NonNull SettingWrapper wrapper) {
        String installed = wrapper.getContainerInstalledWine();
        if (!installed.isEmpty())
            return installed;
        try {
            return wrapper.getContainerWineVersion();
        } catch (IllegalStateException e) {
            // 配置里缺这个键（旧容器或被手改过），列表没必要为此崩掉
            return "";
        }
    }

    /**
     * 创建时间只留日期。
     * <p>
     * 存的是 {@code yyyy-MM-dd HH:mm:ss}，列表行一行放不下这么多字符；而它在列表里的作用
     * 只是「区分新旧容器」，精确到秒没有意义。
     * </p>
     */
    @NonNull
    private static String cutToDate(@NonNull String createdAt) {
        return createdAt.length() >= 10 ? createdAt.substring(0, 10) : createdAt;
    }

    @NonNull
    public Container getContainer() {
        return container;
    }

    @NonNull
    public String getName() {
        return name;
    }

    /**
     * 列表视图第二行用的 Wine 版本；取不到时为空串。
     *
     * @return Wine 版本标识
     */
    @NonNull
    public String getWineVersion() {
        return wineVersion;
    }

    /**
     * 列表视图第二行用的创建日期；取不到时为空串。
     *
     * @return {@code yyyy-MM-dd}
     */
    @NonNull
    public String getCreatedDate() {
        return createdDate;
    }

    @Override
    public int compareTo(ContainerModel o) {
        return name.compareTo(o.name);
    }
}
