#include <jni.h>
#include <common/log.h>
#include <wayland/weston.h>
#include <android/native_window_jni.h>
#include <libweston/windowed-output-api.h>
#include <sys/eventfd.h>
#include <errno.h>
#include <string.h>
#include <unistd.h>

#define TAG "WinfusionWeston"
#define WINFUSION_HEAD_NAME "winfusion"
#define WESTON_DESKTOP_SHELL_LIB "desktop-shell.so"
#define WESTON_FULLSCREEN_SHELL_LIB "fullscreen-shell.so"
#define WESTON_SHELL_ENTRY "wet_shell_init"

#define ThrowWaylandException(...) \
    throwJavaException(env, WaylandExceptionClassName, __VA_ARGS__)

#define ThrowWaylandExceptionWithErrno(...) \
    throwJavaExceptionWithErrno(env, WaylandExceptionClassName, __VA_ARGS__)

#define ThrowWaylandRuntimeException(...) \
    throwJavaException(env, WaylandRuntimeExceptionClassName, __VA_ARGS__)

static inline weston_handle_t * get_handle(JNIEnv *, jlong);
static void release_native_window(weston_handle_t *);

static int signal_sigterm_handler(int, void *);
static int signal_sigusr2_handler(int, void *);
static int signal_sigchld_handler(int, void *);

static int weston_log_handler(const char *, va_list);
static void xkb_log_handler(struct xkb_context *, enum xkb_log_level, const char *, va_list);

// winfusion backend api
static bool update_xkb_rules(const void *, const char **, const char **, const char **);
static void notify_output_create(const void *);
static void notify_output_destroy(const void *);
static void notify_output_set_size(const void *, int, int);
static void notify_output_repaint_pixman(const void *, pixman_image_t *);
static void notify_backend_destroy(const void *);

JNIEXPORT jlong JNICALL
Java_com_winfusion_core_wayland_Weston_create(JNIEnv *env, jobject thiz) {
    return (jlong) zalloc(sizeof(weston_handle_t));
}

JNIEXPORT void JNICALL
Java_com_winfusion_core_wayland_Weston_initialize(JNIEnv *env, jobject thiz, jlong handle) {
    weston_handle_t *weston_handle = get_handle(env, handle);
    weston_config_t *weston_config = NULL;
    struct weston_winfusion_backend_api *backend_api = NULL;
    struct wl_display *display = NULL;
    struct wl_event_loop *loop = NULL;
    struct weston_log_context *log_context = NULL;
    struct weston_compositor *compositor = NULL;
    struct xkb_rule_names xkb_rule_names = {0};
    struct weston_winfusion_backend_config *backend_config = NULL;
    struct weston_backend *backend;
    const struct weston_windowed_output_api *api = NULL;
    struct weston_head *head = NULL;
    struct weston_output *output = NULL;

    assert(weston_handle);
    assert(!weston_handle->compositor);

    weston_config = &weston_handle->weston_config;
    backend_api = &weston_handle->backend_api;

    // create wayland display
    if (!(display = wl_display_create())) {
        ThrowWaylandException("Failed to create display.");
        goto error_free;
    }

    // add signal handler to display's event loop
    loop = wl_display_get_event_loop(display);
    weston_handle->signals[0] = wl_event_loop_add_signal(loop, SIGTERM, signal_sigterm_handler,
                                                         display);
    weston_handle->signals[1] = wl_event_loop_add_signal(loop, SIGUSR2, signal_sigusr2_handler,
                                                         display);
    weston_handle->signals[2] = wl_event_loop_add_signal(loop, SIGCHLD, signal_sigchld_handler,
                                                         display);

    // add unix socket to display
    if (wl_display_add_socket(display, weston_config->socket_path)) {
        ThrowWaylandExceptionWithErrno("Failed to add unix socket: %s.", weston_config->socket_path);
        goto error_free;
    }

    // create the logger and add handler with android log
    if (!(log_context = weston_log_ctx_create())) {
        ThrowWaylandException("Failed to create logger.");
        goto error_free;
    }

    // FIXME: log_continue not implemented, fallback to log
    weston_log_set_handler(weston_log_handler, weston_log_handler);

    // create compositor for display
    if (!(compositor = weston_compositor_create(display, log_context,
                                                &weston_handle->backend_api, NULL))) {
        ThrowWaylandException("Failed to create compositor.");
        goto error_free;
    }

    // set default xkb rule names to compositor
    if (weston_compositor_set_xkb_rule_names(compositor, &xkb_rule_names)) {
        ThrowWaylandException("Failed to set default xkb rule names to compositor.");
        goto error_free;
    }

    xkb_context_set_log_fn(compositor->xkb_context, xkb_log_handler);

    // create winfusion backend config and config it by WestonConfig
    if (!(backend_config = zalloc(sizeof(*backend_config)))) {
        ThrowWaylandExceptionWithErrno("Failed to create winfusion backend config.");
        goto error_free;
    }

    backend_config->base.struct_version = WESTON_WINFUSION_BACKEND_CONFIG_VERSION;
    backend_config->base.struct_size = sizeof(*backend_config);
    backend_config->refresh = weston_config->renderer_refresh_rate * 1000;

    if (weston_config->renderer_type != WESTON_RENDERER_PIXMAN &&
        weston_config->renderer_type != WESTON_RENDERER_GL &&
        weston_config->renderer_type != WESTON_RENDERER_NOOP) {

        ThrowWaylandException("Unsupported rendererType: %d.", weston_config->renderer_type);
        goto error_free;
    }

    backend_config->renderer = weston_config->renderer_type;

    // setup winfusion side backend api
    backend_api->magic = WESTON_WINFUSION_BACKEND_API_MAGIC;
    backend_api->update_xkb_rules = update_xkb_rules;
    backend_api->notify_output_create = notify_output_create;
    backend_api->notify_output_destroy = notify_output_destroy;
    backend_api->notify_output_set_size = notify_output_set_size;
    backend_api->notify_output_repaint_pixman = notify_output_repaint_pixman;
    backend_api->notify_backend_destroy = notify_backend_destroy;
    backend_api->handle = weston_handle;

    // load winfusion backend
    if (!(backend = weston_compositor_load_backend(compositor, WESTON_BACKEND_WINFUSION,
                        (struct weston_backend_config *) backend_config))) {

        ThrowWaylandException("Failed to load winfusion backend.");
        goto error_free;
    }

    // call backends loaded after loading winfusion backend
    if (weston_compositor_backends_loaded(compositor)) {
        ThrowWaylandException("Failed to call backends loaded.");
        goto error_free;
    }

    // create head for output and check the result
    if (!(api = weston_windowed_output_get_api(compositor, WESTON_WINDOWED_OUTPUT_WINFUSION))) {
        ThrowWaylandException("Failed to get weston windowed output api.");
        goto error_free;
    }

    if (api->create_head(backend, WINFUSION_HEAD_NAME)) {
        ThrowWaylandException("Failed to create head for output.");
        goto error_free;
    }

    if (!(head = weston_compositor_iterate_heads(compositor, head))) {
        ThrowWaylandException("Failed to add head for output.");
        goto error_free;
    }

    if (head->compositor_link.next != &(compositor->head_list)) {
        ThrowWaylandException("There should be only one head, but got more than it.");
        goto error_free;
    }

    // create output for backend
    if (!(output = weston_compositor_create_output(compositor, head, head->name))) {
        ThrowWaylandException("Failed to create output.");
        goto error_free;
    }

    // config output
    output->pos.c = weston_coord(0, 0);
    weston_output_set_scale(output, 1);
    weston_output_set_transform(output, WL_OUTPUT_TRANSFORM_NORMAL);
    api->output_set_size(output, weston_config->screen_width, weston_config->screen_height);

    // load desktop shell
    int (*shell_init)(struct weston_compositor*, int*, char**);
    if (!(shell_init = weston_load_module(WESTON_DESKTOP_SHELL_LIB, WESTON_SHELL_ENTRY,
                                          NULL))) {

        ThrowWaylandException("Failed to load shell: %s.", WESTON_DESKTOP_SHELL_LIB);
        goto error_free;
    }

    if (shell_init(compositor, NULL, NULL)) {
        ThrowWaylandException("Failed to init shell.");
        goto error_free;
    }

    // set wayland server log handler
    wl_log_set_handler_server((wl_log_func_t) weston_log_handler);

    if ((*env)->GetJavaVM(env, &(weston_handle->java_vm))) {
        ThrowWaylandException("Failed to get java vm.");
        goto error_free;
    }

    jclass clazz = (*env)->GetObjectClass(env, thiz);
    if (!(weston_handle->pixman_updated_method_id =
            (*env)->GetMethodID(env,clazz,
                                WestonNotifyPixmanBufferUpdateMethodName,
                                WestonNotifyPixmanBufferUpdateMethodSign))) {

        ThrowWaylandException("Failed to get method: %s", WestonNotifyPixmanBufferUpdateMethodName);
        goto error_free;
    }

    // init input
    rb_Init(&weston_handle->input_rb, weston_handle->input_buffer,
            INPUT_EVENT_QUEUE_SIZE, sizeof(weston_handle->input_buffer[0]));

    weston_handle->input_event_fd = eventfd(0, EFD_CLOEXEC | EFD_NONBLOCK);
    if (weston_handle->input_event_fd == -1) {
        ThrowWaylandExceptionWithErrno("Failed to create input eventfd.");
        goto error_free;
    }

    weston_handle->input_event_source = wl_event_loop_add_fd(loop, weston_handle->input_event_fd,
                                                             WL_EVENT_READABLE, input_event_handler,
                                                             weston_handle);
    if (!weston_handle->input_event_source) {
        ThrowWaylandException("Failed to add input event source to loop.");
        goto error_free;
    }

    weston_handle->weston_object = (*env)->NewGlobalRef(env, thiz);
    weston_handle->compositor = compositor;
    weston_handle->output = output;
    weston_handle->log_context = log_context;
    weston_handle->backend_api.backend = backend;
    sem_init(&weston_handle->pixman_updated_sem, 0, 0);

    return;

error_free:

    if (weston_handle->input_event_fd != -1)
        close(weston_handle->input_event_fd);

    if (log_context)
        weston_log_ctx_destroy(log_context);

    if (compositor)
        weston_compositor_destroy(compositor);

    for (int i = 0; i < 3; i++) {
        if (weston_handle->signals[i])
            wl_event_source_remove(weston_handle->signals[i]);
    }

    if (display)
        wl_display_destroy(display);
}

JNIEXPORT void JNICALL
Java_com_winfusion_core_wayland_Weston_destroy(JNIEnv *env, jobject thiz, jlong handle) {
    weston_handle_t *weston_handle = get_handle(env, handle);
    struct weston_compositor *compositor = NULL;
    struct wl_display *display = NULL;

    assert(weston_handle);

    compositor = weston_handle->compositor;
    if (!weston_handle->compositor)
        return;

    display = compositor->wl_display;

    if (weston_handle->display_running) {
        sem_post(&weston_handle->pixman_updated_sem);
        wl_display_terminate(display);
    }

    // set shutting_down to pass desktop's early crash checking
    compositor->shutting_down = true;
    wl_display_destroy_clients(display);

    weston_compositor_destroy(compositor);
    release_native_window(weston_handle);

    for (int i = 0; i < 3; i++) {
        if (weston_handle->signals[i])
            wl_event_source_remove(weston_handle->signals[i]);
    }

    wl_display_destroy(display);

    if (weston_handle->log_context)
        weston_log_ctx_destroy(weston_handle->log_context);

    if (weston_handle->weston_object)
        (*env)->DeleteGlobalRef(env, weston_handle->weston_object);

    if (weston_handle->input_event_source)
        wl_event_source_remove(weston_handle->input_event_source);

    if (weston_handle->input_event_fd != -1)
        close(weston_handle->input_event_fd);

    if (weston_handle->pixman_buffer_object)
        (*env)->DeleteGlobalRef(env, weston_handle->pixman_buffer_object);

    sem_destroy(&weston_handle->pixman_updated_sem);

    free(weston_handle);
}

JNIEXPORT void JNICALL
Java_com_winfusion_core_wayland_Weston_startDisplay(JNIEnv *env, jobject thiz, jlong handle) {
    weston_handle_t *weston_handle = get_handle(env, handle);

    assert(weston_handle);
    assert(weston_handle->compositor);
    assert(!weston_handle->display_running);

    weston_handle->display_running = true;
    weston_handle->weston_thread = env;

    wl_display_run(weston_handle->compositor->wl_display);

    LOGD(TAG, "Weston display terminated.");

    weston_handle->display_running = false;
}

JNIEXPORT void JNICALL
Java_com_winfusion_core_wayland_Weston_stopDisplay(JNIEnv *env, jobject thiz, jlong handle) {
    weston_handle_t *weston_handle = get_handle(env, handle);

    assert(weston_handle);
    assert(weston_handle->compositor);
    assert(weston_handle->display_running);

    sem_post(&weston_handle->pixman_updated_sem);
    wl_display_terminate(weston_handle->compositor->wl_display);

    weston_handle->display_running = false;
}

JNIEXPORT jboolean JNICALL
Java_com_winfusion_core_wayland_Weston_isDisplayRunning(JNIEnv *env, jobject thiz, jlong handle) {
    weston_handle_t *weston_handle = get_handle(env, handle);
    assert(weston_handle);

    return weston_handle->display_running;
}

static inline weston_handle_t * get_handle(JNIEnv *env, jlong handle) {
    if (!handle) {
        ThrowWaylandRuntimeException("Handle can't be null.");
        return NULL;
    }

    return (weston_handle_t *) handle;
}

static void release_native_window(weston_handle_t *weston_handle) {
    ANativeWindow *window = weston_handle->backend_api.window;

    if (!window)
        return;

    weston_handle->backend_api.window = NULL;
    ANativeWindow_release(window);
}

static int signal_sigterm_handler(int signal, void *data) {
    if (data) {
        wl_display_terminate(data);
        return 1;
    }
    return 0;
}

static int signal_sigusr2_handler(int signal, void *data) {
    if (data) {
        wl_display_terminate(data);
        return 1;
    }
    return 0;
}

static int signal_sigchld_handler(int signal, void *data) {
    return -1;
}

static int weston_log_handler(const char *fmt, va_list ap) {
    return LOGD_AP(TAG, fmt, ap);
}

static void xkb_log_handler(struct xkb_context* ctx, enum xkb_log_level level, const char *fmt, va_list ap) {
    LOGD_AP(TAG, fmt, ap);
}

static bool update_xkb_rules(const void *handle, const char **xkbRule, const char **xkbModel,
                             const char **xkbLayout) {

    weston_handle_t *weston_handle = (weston_handle_t *) handle;

    assert(weston_handle);

    *xkbRule = weston_handle->weston_config.xkb_rule;
    *xkbModel = weston_handle->weston_config.xkb_model;
    *xkbLayout = weston_handle->weston_config.xkb_layout;

    return true;
}

static void notify_output_create(const void *handle) {
    LOGD(TAG, "notify_output_create was called.");
}

static void notify_output_destroy(const void *handle) {
    LOGD(TAG, "notify_output_destroy was called.");
}

static void notify_output_set_size(const void *handle, int width, int height) {
    LOGD(TAG, "notify_output_set_size was called.");
}

static void notify_output_repaint_pixman(const void *handle, pixman_image_t *src_img) {
    weston_handle_t *weston_handle = (weston_handle_t *) handle;
    jobject buf;
    jobject global_buf;
    uint32_t *data;
    JNIEnv *env;
    int height;
    size_t size;

    assert(weston_handle);
    assert(src_img);

    env = weston_handle->weston_thread;
    if (weston_handle->pixman_buffer_object) {
        (*env)->DeleteGlobalRef(env, weston_handle->pixman_buffer_object);
        weston_handle->pixman_buffer_object = NULL;
    }

    data = pixman_image_get_data(src_img);
    height = pixman_image_get_height(src_img);
    size = pixman_image_get_stride(src_img) * height;
    buf = (*env)->NewDirectByteBuffer(env, data, (jlong) size);
    if (!buf)
        goto clear_exception;

    global_buf = (*env)->NewGlobalRef(env, buf);
    (*env)->DeleteLocalRef(env, buf);
    if (!global_buf)
        goto clear_exception;

    weston_handle->pixman_buffer_object = global_buf;

    (*env)->CallVoidMethod(env, weston_handle->weston_object,
                           weston_handle->pixman_updated_method_id,
                           weston_handle->pixman_buffer_object,
                           weston_handle->weston_config.screen_width,
                           weston_handle->weston_config.screen_height);
    if ((*env)->ExceptionCheck(env))
        goto clear_exception;

    while (sem_wait(&weston_handle->pixman_updated_sem) == -1) {
        if (errno == EINTR)
            continue;
        LOGE(TAG, "Failed to wait for Pixman rendering: %s", strerror(errno));
        break;
    }
    return;

clear_exception:
    if ((*env)->ExceptionCheck(env)) {
        (*env)->ExceptionDescribe(env);
        (*env)->ExceptionClear(env);
    }
}

static void notify_backend_destroy(const void *handle) {
    LOGD(TAG, "notify_backend_destroy was called.");
}

JNIEXPORT void JNICALL
Java_com_winfusion_core_wayland_Weston_enableOutput(JNIEnv *env, jobject thiz, jlong handle,
                                                    jobject surface) {

    weston_handle_t *weston_handle = get_handle(env, handle);
    ANativeWindow *window = NULL;

    assert(weston_handle);

    if (!weston_handle->output) {
        ThrowWaylandException("Weston not initialized yet.");
        return;
    }

    if (!surface) {
        if (weston_handle->output->enabled)
            weston_output_disable(weston_handle->output);
        release_native_window(weston_handle);
        return;
    }

    if (!(window = ANativeWindow_fromSurface(env, surface))) {
        ThrowWaylandRuntimeException("Failed to get native window from surface.");
        return;
    }

    if (weston_handle->output->enabled && weston_handle->backend_api.window == window) {
        ANativeWindow_release(window);
        return;
    }

    if (weston_handle->output->enabled)
        weston_output_disable(weston_handle->output);

    release_native_window(weston_handle);
    weston_handle->backend_api.window = window;

    if (weston_output_enable(weston_handle->output)) {
        release_native_window(weston_handle);
        ThrowWaylandException("Failed to enable output.");
    }
}

JNIEXPORT void JNICALL
Java_com_winfusion_core_wayland_Weston_disableOutput(JNIEnv *env, jobject thiz, jlong handle) {
    weston_handle_t *weston_handle = get_handle(env, handle);

    assert(weston_handle);
    assert(weston_handle->output);

    if (weston_handle->output->enabled)
        weston_output_disable(weston_handle->output);

    release_native_window(weston_handle);
}

JNIEXPORT void JNICALL
Java_com_winfusion_core_wayland_Weston_onPixmanRenderFinished(JNIEnv *env, jobject thiz, jlong handle) {
    weston_handle_t *weston_handle = get_handle(env, handle);

    assert(weston_handle);

    sem_post(&weston_handle->pixman_updated_sem);
}
