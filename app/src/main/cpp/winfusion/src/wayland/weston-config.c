#include <limits.h>
#include <stdio.h>
#include <string.h>
#include <jni.h>
#include <common/log.h>
#include <wayland/weston.h>

#define epsilon 0.00001f
#define get_config(code) \
    do { weston_config_t *config = get_config_from_handle(env, handle); if (config) { code }} while (0)

static inline weston_config_t * get_config_from_handle(JNIEnv *, jlong);
static void copy_string_from_jstring(JNIEnv *, char *, size_t, jstring);
static void update_env_vars(weston_config_t *config);

JNIEXPORT void JNICALL
Java_com_winfusion_core_wayland_WestonConfig_nativeSetRendererType(JNIEnv *env, jobject thiz,
                                                                   jlong handle,
                                                                   jint renderer_type) {

    get_config(
            config->renderer_type = renderer_type;
    );
}

JNIEXPORT void JNICALL
Java_com_winfusion_core_wayland_WestonConfig_nativeSetRendererRefreshRate(JNIEnv *env, jobject thiz,
                                                                          jlong handle,
                                                                          jint render_refresh_rate) {

    get_config(
            config->renderer_refresh_rate = render_refresh_rate;
    );
}

JNIEXPORT void JNICALL
Java_com_winfusion_core_wayland_WestonConfig_nativeSetSocketPath(JNIEnv *env, jobject thiz,
                                                                 jlong handle,
                                                                 jstring socket_path) {

    get_config(
            copy_string_from_jstring(env, config->socket_path, sizeof(config->socket_path),
                                     socket_path);
    );
}

JNIEXPORT void JNICALL
Java_com_winfusion_core_wayland_WestonConfig_nativeSetXkbConfigRootPath(JNIEnv *env, jobject thiz,
                                                                        jlong handle,
                                                                        jstring xkb_config_root_path) {

    get_config(
            copy_string_from_jstring(env, config->xkb_config_root_path,
                                     sizeof(config->xkb_config_root_path),
                                     xkb_config_root_path);
            update_env_vars(config);
    );
}

JNIEXPORT void JNICALL
Java_com_winfusion_core_wayland_WestonConfig_nativeSetXdgRuntimePath(JNIEnv *env, jobject thiz,
                                                                     jlong handle,
                                                                     jstring xdg_runtime_path) {

    get_config(
            copy_string_from_jstring(env, config->xdg_runtime_path,
                                     sizeof(config->xdg_runtime_path),
                                     xdg_runtime_path);
            update_env_vars(config);
    );
}

JNIEXPORT void JNICALL
Java_com_winfusion_core_wayland_WestonConfig_nativeSetXkbRule(JNIEnv *env, jobject thiz,
                                                              jlong handle, jstring xkb_rule) {

    get_config(
            copy_string_from_jstring(env, config->xkb_rule, sizeof(config->xkb_rule),
                                     xkb_rule);
    );
}

JNIEXPORT void JNICALL
Java_com_winfusion_core_wayland_WestonConfig_nativeSetXkbModel(JNIEnv *env, jobject thiz,
                                                               jlong handle, jstring xkb_model) {

    get_config(
            copy_string_from_jstring(env, config->xkb_model, sizeof(config->xkb_model), xkb_model);
    );
}

JNIEXPORT void JNICALL
Java_com_winfusion_core_wayland_WestonConfig_nativeSetXkbLayout(JNIEnv *env, jobject thiz,
                                                                jlong handle, jstring xkb_layout) {

    get_config(
            copy_string_from_jstring(env, config->xkb_layout, sizeof(config->xkb_layout),
                                     xkb_layout);
    );
}

JNIEXPORT void JNICALL
Java_com_winfusion_core_wayland_WestonConfig_nativeSetScreenWidth(JNIEnv *env, jobject thiz,
                                                                  jlong handle, jint width) {

    get_config(
            config->screen_width = width;
    );
}

JNIEXPORT void JNICALL
Java_com_winfusion_core_wayland_WestonConfig_nativeSetScreenHeight(JNIEnv *env, jobject thiz,
                                                                   jlong handle, jint height) {

    get_config(
            config->screen_height = height;
    );
}

JNIEXPORT void JNICALL
Java_com_winfusion_core_wayland_WestonConfig_nativeSetCursorTheme(JNIEnv *env, jobject thiz,
                                                                  jlong handle, jstring theme) {

    get_config(
            /* 先清空：传 null 或换主题时不能留着上一个名字 */
            memset(config->cursor_theme, 0, sizeof(config->cursor_theme));
            if (theme)
                copy_string_from_jstring(env, config->cursor_theme,
                                         sizeof(config->cursor_theme), theme);
            update_env_vars(config);
    );
}

JNIEXPORT void JNICALL
Java_com_winfusion_core_wayland_WestonConfig_nativeSetCursorSize(JNIEnv *env, jobject thiz,
                                                                 jlong handle, jstring size) {

    get_config(
            memset(config->cursor_size, 0, sizeof(config->cursor_size));
            if (size)
                copy_string_from_jstring(env, config->cursor_size,
                                         sizeof(config->cursor_size), size);
            update_env_vars(config);
    );
}

JNIEXPORT void JNICALL
Java_com_winfusion_core_wayland_WestonConfig_nativeSetClipboardShareEnabled(
        JNIEnv *env, jobject thiz, jlong handle, jboolean enabled) {

    get_config(
            /* 同样存否定语义：0 就是开着，只有明确关掉才是 1。
             * 关掉时合成器压根不发布 zwlr_data_control_manager_v1，
             * wine 就继续走 wl_data_device 那条老路。 */
            config->clipboard_share_disabled = enabled ? 0 : 1;
    );
}

JNIEXPORT void JNICALL
Java_com_winfusion_core_wayland_WestonConfig_nativeSetLogFileEnabled(JNIEnv *env, jobject thiz,
                                                                    jlong handle,
                                                                    jboolean enabled) {

    get_config(
            /* 存成否定语义：结构体是 zalloc 出来的，0 就等于改造前的"照常写"。 */
            config->log_file_disabled = enabled ? 0 : 1;
    );
}

static inline weston_config_t * get_config_from_handle(JNIEnv *env, jlong handle) {
    if (handle == 0) {
        throwJavaException(env, WaylandRuntimeExceptionClassName, "handle must not be null");
        return NULL;
    }

    return &(((weston_handle_t *) handle)->weston_config);
}

static void copy_string_from_jstring(JNIEnv *env, char *dest, size_t len, jstring jString) {
    const char* nString = (*env)->GetStringUTFChars(env, jString, 0);
    size_t nLen = strlen(nString);

    if (nLen + 1 > len)
        goto free;

    strncpy(dest, nString, nLen + 1);

free:
    (*env)->ReleaseStringUTFChars(env, jString, nString);
}

static void update_env_vars(weston_config_t *config) {
    setenv("XKB_CONFIG_ROOT", config->xkb_config_root_path, 1);
    setenv("XDG_RUNTIME_DIR", config->xdg_runtime_path, 1);

    /* 标准光标的外观。这两项是给 libweston 的 cursor-shape 看的：它按主题画
     * 箭头、工字、手型这些，读的就是这两个变量。容器里配了就用容器的，没配
     * 就删掉，让 xcursor 走自己的默认（default / 32）。 */
    if (config->cursor_theme[0])
        setenv("XCURSOR_THEME", config->cursor_theme, 1);
    else
        unsetenv("XCURSOR_THEME");

    if (config->cursor_size[0])
        setenv("XCURSOR_SIZE", config->cursor_size, 1);
    else
        unsetenv("XCURSOR_SIZE");

    /*
     * 光标主题的搜索路径。
     *
     * 合成器（libweston 的 cursor-shape）按 XCURSOR_THEME 画标准光标，
     * 图从 XCURSOR_PATH 指的几个图标目录里找。这个进程是 app 原生侧，
     * 它看到的 /usr/share/icons 是安卓的、不是容器的，所以这里把 rootfs
     * 的图标目录补进去。rootfs 前缀从 xkb 目录反推（<rootfs>/usr/share/
     * xkeyboard-config-2），推不出来就交给 xcursor 自己的默认路径。
     *
     * 每次启动都按当前容器的 rootfs 重算，不能"设过就不动"：同一个进程里
     * 换容器、换 rootfs 路径时，留着上一次的值会让光标主题找错地方。
     */
    {
        static const char xkb_suffix[] = "/usr/share/xkeyboard-config-2";
        size_t suffix_len = sizeof(xkb_suffix) - 1;
        size_t len = strlen(config->xkb_config_root_path);

        if (len > suffix_len &&
            strcmp(config->xkb_config_root_path + len - suffix_len,
                   xkb_suffix) == 0) {
            char path[PATH_MAX * 2];
            int prefix_len = (int) (len - suffix_len);
            int written = snprintf(path, sizeof(path),
                                   "%.*s/usr/share/icons:%.*s/usr/share/pixmaps",
                                   prefix_len, config->xkb_config_root_path,
                                   prefix_len, config->xkb_config_root_path);

            if (written > 0 && (size_t) written < sizeof(path))
                setenv("XCURSOR_PATH", path, 1);
        } else {
            unsetenv("XCURSOR_PATH");
        }
    }
}
