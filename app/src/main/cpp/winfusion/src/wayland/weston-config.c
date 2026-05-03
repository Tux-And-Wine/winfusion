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
}
