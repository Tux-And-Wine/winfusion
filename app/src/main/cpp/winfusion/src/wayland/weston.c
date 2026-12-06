#include <jni.h>
#include <common/log.h>
#include <wayland/weston.h>
#include <wayland/weston-text-input.h>
#include <android/native_window_jni.h>
#include <android/hardware_buffer_jni.h>
#include <android/api-level.h>
#include <dlfcn.h>
#include <libweston/windowed-output-api.h>
#include <EGL/egl.h>
#include <EGL/eglext.h>
#include <GLES2/gl2.h>
#include <GLES2/gl2ext.h>
#include <sys/eventfd.h>
#include <errno.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
#include <unistd.h>

#define TAG "WinfusionWeston"
#define WINFUSION_HEAD_NAME "winfusion"
#define WESTON_DESKTOP_SHELL_LIB "libdesktop-shell.so"
#define WESTON_FULLSCREEN_SHELL_LIB "fullscreen-shell.so"
#define WESTON_SHELL_ENTRY "wet_shell_init"
#define PIXMAN_RENDER_TIMEOUT_SECONDS 5

typedef struct {
    EGLDisplay display;
    EGLImageKHR image;
    PFNEGLDESTROYIMAGEKHRPROC destroy_image;
    bool egl_image;
} hardware_buffer_image_t;

typedef struct {
    EGLDisplay display;
    PFNEGLCREATESYNCKHRPROC create_sync;
    PFNEGLDESTROYSYNCKHRPROC destroy_sync;
    PFNEGLDUPNATIVEFENCEFDANDROIDPROC dup_native_fence_fd;
    bool available;
} consumer_fence_state_t;

typedef struct {
    weston_handle_t *weston_handle;
    ASurfaceControl *surface_control;
    uint32_t buffer_id;
    uint64_t frame_id;
} native_output_completion_t;

static atomic_int hardware_buffer_render_path;
static atomic_bool consumer_fence_fallback_warned;
static atomic_bool consumer_fence_available_logged;
static atomic_bool surface_control_path_logged;
static atomic_bool surface_control_fallback_warned;

typedef ASurfaceControl *(*create_surface_control_fn)(ANativeWindow *,
                                                       const char *);
typedef void (*release_surface_control_fn)(ASurfaceControl *);
typedef ASurfaceTransaction *(*create_surface_transaction_fn)(void);
typedef void (*delete_surface_transaction_fn)(ASurfaceTransaction *);
typedef void (*apply_surface_transaction_fn)(ASurfaceTransaction *);
typedef void (*set_surface_buffer_fn)(ASurfaceTransaction *, ASurfaceControl *,
                                      AHardwareBuffer *, int);
typedef void (*set_surface_complete_fn)(ASurfaceTransaction *, void *,
                                        ASurfaceTransaction_OnComplete);
typedef void (*reparent_surface_fn)(ASurfaceTransaction *, ASurfaceControl *,
                                    ASurfaceControl *);
typedef int (*get_previous_release_fence_fn)(ASurfaceTransactionStats *,
                                             ASurfaceControl *);

typedef struct {
    void *library;
    create_surface_control_fn create_from_window;
    release_surface_control_fn release;
    create_surface_transaction_fn transaction_create;
    delete_surface_transaction_fn transaction_delete;
    apply_surface_transaction_fn transaction_apply;
    set_surface_buffer_fn transaction_set_buffer;
    set_surface_complete_fn transaction_set_on_complete;
    reparent_surface_fn transaction_reparent;
    get_previous_release_fence_fn get_previous_release_fence;
} native_surface_control_api_t;

static native_surface_control_api_t native_surface_control_api;
static consumer_fence_state_t consumer_fence_state = {
        .display = EGL_NO_DISPLAY,
};

#define ThrowWaylandException(...) \
    throwJavaException(env, WaylandExceptionClassName, __VA_ARGS__)

#define ThrowWaylandExceptionWithErrno(...) \
    throwJavaExceptionWithErrno(env, WaylandExceptionClassName, __VA_ARGS__)

#define ThrowWaylandRuntimeException(...) \
    throwJavaException(env, WaylandRuntimeExceptionClassName, __VA_ARGS__)

static inline weston_handle_t * get_handle(JNIEnv *, jlong);
static void release_native_window(weston_handle_t *);
static int output_event_handler(int, uint32_t, void *);
static void display_started_handler(void *);
static void notify_output_state(weston_handle_t *, uint64_t, bool);
static void text_input_state_changed(void *, bool, int32_t, int32_t, int32_t, int32_t);
static void clipboard_text_copied(void *, const char *, size_t);
static bool queue_output_request(weston_handle_t *, output_request_type,
                                 ANativeWindow *, uint64_t);
static void discard_pending_output_request(weston_handle_t *);
static bool queue_output_release(weston_handle_t *, uint32_t, uint64_t, int);
static void discard_pending_output_releases(weston_handle_t *);
static void drain_pending_output_releases(weston_handle_t *);
static bool load_native_surface_control_api(void);
static bool notify_output_repaint_buffer_native(const void *, AHardwareBuffer *,
                                                uint32_t, uint64_t, int);
static bool create_native_output_surface(weston_handle_t *);
static void destroy_native_output_surface(weston_handle_t *);
static void fallback_native_output_surface(weston_handle_t *);
static void native_output_transaction_complete(void *,
                                               ASurfaceTransactionStats *);
static void native_output_surface_detached(void *,
                                           ASurfaceTransactionStats *);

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
static void notify_output_repaint_buffer(const void *, AHardwareBuffer *);
static bool notify_output_repaint_buffer_async(const void *, AHardwareBuffer *,
                                               uint32_t, uint64_t);
static void notify_backend_destroy(const void *);
static bool has_extension(const char *, const char *);
static bool clear_gl_errors(void);
static jlong bind_hardware_buffer(JNIEnv *, jobject, GLuint, bool);
static bool upload_hardware_buffer(AHardwareBuffer *, GLuint, bool);
static bool release_hardware_buffer_image(hardware_buffer_image_t *, bool);
static int create_consumer_release_fence(void);

JNIEXPORT jlong JNICALL
Java_com_winfusion_core_wayland_Weston_create(JNIEnv *env, jobject thiz) {
    weston_handle_t *weston_handle = zalloc(sizeof(weston_handle_t));

    if (!weston_handle)
        return 0;

    weston_handle->input_event_fd = -1;
    weston_handle->output_event_fd = -1;
    /* Accept output enable/disable requests as soon as the handle exists.
     * They are queued and processed once the display loop starts running
     * on the display thread. This must not wait for initialize(), since
     * initialize() now runs on the display thread too and the surface
     * callbacks may fire before it completes. */
    weston_handle->output_events_accepting = true;
    /* The eventfd must also exist before initialize(): surface callbacks
     * may enqueue an output enable request as soon as the handle is
     * created, and signal_output_event_locked() refuses to run without a
     * valid fd. initialize() only attaches it to the event loop. */
    weston_handle->output_event_fd = eventfd(0, EFD_CLOEXEC | EFD_NONBLOCK);
    if (weston_handle->output_event_fd == -1) {
        LOGE(TAG, "Failed to create output eventfd: %s", strerror(errno));
        free(weston_handle);
        return 0;
    }
    atomic_init(&weston_handle->display_running, false);
    rb_Init(&weston_handle->output_release_rb,
            weston_handle->output_release_buffer,
            OUTPUT_RELEASE_QUEUE_SIZE,
            sizeof(weston_handle->output_release_buffer[0]));
    if (pthread_mutex_init(&weston_handle->output_event_mutex, NULL)) {
        close(weston_handle->output_event_fd);
        free(weston_handle);
        return 0;
    }
    if (pthread_mutex_init(&weston_handle->input_event_mutex, NULL)) {
        pthread_mutex_destroy(&weston_handle->output_event_mutex);
        close(weston_handle->output_event_fd);
        free(weston_handle);
        return 0;
    }
    if (pthread_mutex_init(&weston_handle->surface_control_mutex, NULL)) {
        pthread_mutex_destroy(&weston_handle->input_event_mutex);
        pthread_mutex_destroy(&weston_handle->output_event_mutex);
        close(weston_handle->output_event_fd);
        free(weston_handle);
        return 0;
    }
    if (pthread_cond_init(&weston_handle->surface_control_cond, NULL)) {
        pthread_mutex_destroy(&weston_handle->surface_control_mutex);
        pthread_mutex_destroy(&weston_handle->input_event_mutex);
        pthread_mutex_destroy(&weston_handle->output_event_mutex);
        close(weston_handle->output_event_fd);
        free(weston_handle);
        return 0;
    }

    return (jlong) weston_handle;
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

    // the compositor's own log lines, in a file next to the container's log,
    // so that a run can be reported by sending one file. 设置页的「写入日志到文件」
    // 关掉时这里不建文件，日志只走 logcat
    winfusion_log_file_open(!weston_config->log_file_disabled);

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
    LOGD(TAG, "Using renderer type: %d (2=pixman, 3=gl).",
         weston_config->renderer_type);
    LOGD(TAG, "Using output refresh: %d mHz (%d Hz).",
         backend_config->refresh, weston_config->renderer_refresh_rate);

    // setup winfusion side backend api
    backend_api->magic = WESTON_WINFUSION_BACKEND_API_MAGIC;
    backend_api->update_xkb_rules = update_xkb_rules;
    backend_api->notify_output_create = notify_output_create;
    backend_api->notify_output_destroy = notify_output_destroy;
    backend_api->notify_output_set_size = notify_output_set_size;
    backend_api->notify_output_repaint_buffer = notify_output_repaint_buffer;
    backend_api->notify_output_repaint_pixman = notify_output_repaint_buffer;
    backend_api->notify_output_repaint_buffer_async =
            notify_output_repaint_buffer_async;
    backend_api->notify_output_repaint_buffer_native = NULL;
    backend_api->notify_backend_destroy = notify_backend_destroy;
    backend_api->handle = weston_handle;

    // load winfusion backend
    weston_log("winfusion: loading winfusion backend, renderer=%d\n",
               weston_config->renderer_type);
    backend = weston_compositor_load_backend(compositor, WESTON_BACKEND_WINFUSION,
            (struct weston_backend_config *) backend_config);
    free(backend_config);
    backend_config = NULL;
    if (!backend) {
        weston_log("winfusion: winfusion backend failed to load\n");
        ThrowWaylandException("Failed to load winfusion backend.");
        goto error_free;
    }
    weston_log("winfusion: winfusion backend loaded ok\n");

    // call backends loaded after loading winfusion backend
    if (weston_compositor_backends_loaded(compositor)) {
        ThrowWaylandException("Failed to call backends loaded.");
        goto error_free;
    }

    weston_handle->text_backend = winfusion_text_backend_create(compositor);
    if (!weston_handle->text_backend) {
        ThrowWaylandException("Failed to initialize text input.");
        goto error_free;
    }

    /* 剪贴板共享关着就不发布 zwlr_data_control_manager_v1：wine 一旦看到这个 global
     * 就整体改走 data-control，关着的时候让它继续用 wl_data_device，行为与改造前一致。
     * 建不起来只是少一个功能，不拖垮容器。 */
    if (!weston_handle->weston_config.clipboard_share_disabled) {
        weston_handle->clipboard_backend = winfusion_clipboard_backend_create(compositor);
        if (!weston_handle->clipboard_backend)
            LOGE(TAG, "Failed to create clipboard backend; "
                      "clipboard sharing will stay off.");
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
            (*env)->GetMethodID(env, clazz,
                                WestonNotifyPixmanBufferUpdateMethodName,
                                WestonNotifyPixmanBufferUpdateMethodSign))) {

        ThrowWaylandException("Failed to get method: %s", WestonNotifyPixmanBufferUpdateMethodName);
        goto error_free;
    }

    if (!(weston_handle->output_state_method_id =
            (*env)->GetMethodID(env, clazz,
                                WestonNotifyOutputStateMethodName,
                                WestonNotifyOutputStateMethodSign))) {

        ThrowWaylandException("Failed to get method: %s", WestonNotifyOutputStateMethodName);
        goto error_free;
    }

    /* 输入法焦点上报。缺了只是「不会自动弹输入法」，文本输入本身照旧可用，
     * 所以与下面的异步上屏一样按可选处理，不让容器起不来。 */
    weston_handle->text_input_state_method_id = (*env)->GetMethodID(
            env, clazz, WestonNotifyTextInputStateMethodName,
            WestonNotifyTextInputStateMethodSign);
    if (!weston_handle->text_input_state_method_id) {
        if ((*env)->ExceptionCheck(env))
            (*env)->ExceptionClear(env);
        LOGD(TAG, "Text input focus callback unavailable; "
                  "the soft keyboard will not open automatically.");
    }

    weston_handle->clipboard_text_method_id = (*env)->GetMethodID(
            env, clazz, WestonNotifyClipboardTextMethodName,
            WestonNotifyClipboardTextMethodSign);
    if (!weston_handle->clipboard_text_method_id) {
        if ((*env)->ExceptionCheck(env))
            (*env)->ExceptionClear(env);
        LOGD(TAG, "Clipboard callback unavailable; "
                  "clipboard sharing will stay off.");
    }

    weston_handle->buffer_updated_async_method_id = (*env)->GetMethodID(
            env, clazz, WestonNotifyHardwareBufferUpdateAsyncMethodName,
            WestonNotifyHardwareBufferUpdateAsyncMethodSign);
    if (!weston_handle->buffer_updated_async_method_id) {
        if ((*env)->ExceptionCheck(env))
            (*env)->ExceptionClear(env);
        backend_api->notify_output_repaint_buffer_async = NULL;
        LOGD(TAG, "Asynchronous AHardwareBuffer callback unavailable; "
                  "using legacy synchronous present.");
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
    pthread_mutex_lock(&weston_handle->input_event_mutex);
    weston_handle->input_events_accepting = true;
    pthread_mutex_unlock(&weston_handle->input_event_mutex);

    weston_handle->output_event_source = wl_event_loop_add_fd(
            loop, weston_handle->output_event_fd, WL_EVENT_READABLE,
            output_event_handler, weston_handle);
    if (!weston_handle->output_event_source) {
        ThrowWaylandException("Failed to add output event source to loop.");
        goto error_free;
    }

    if (sem_init(&weston_handle->pixman_updated_sem, 0, 0)) {
        ThrowWaylandExceptionWithErrno("Failed to create Pixman semaphore.");
        goto error_free;
    }
    weston_handle->pixman_updated_sem_initialized = true;

    weston_handle->weston_object = (*env)->NewGlobalRef(env, thiz);
    if (!weston_handle->weston_object) {
        ThrowWaylandException("Failed to retain Weston instance.");
        goto error_free;
    }

    /* 文本输入的焦点变化报给 Java，用来自动弹/收输入法。回调结构体放在 handle 里：
     * backend 在 weston_handle 之前销毁（见 error_free 与 destroy），指针不会先失效。 */
    weston_handle->text_input_host.data = weston_handle;
    weston_handle->text_input_host.state_changed = text_input_state_changed;
    winfusion_text_backend_set_host(weston_handle->text_backend,
                                    &weston_handle->text_input_host);

    weston_handle->clipboard_host.data = weston_handle;
    weston_handle->clipboard_host.text_copied = clipboard_text_copied;
    winfusion_clipboard_backend_set_host(weston_handle->clipboard_backend,
                                         &weston_handle->clipboard_host);

    weston_handle->compositor = compositor;
    weston_handle->output = output;
    weston_handle->log_context = log_context;
    weston_handle->backend_api.backend = backend;

    pthread_mutex_lock(&weston_handle->output_event_mutex);
    weston_handle->output_events_accepting = true;
    pthread_mutex_unlock(&weston_handle->output_event_mutex);

    return;

error_free:
    free(backend_config);

    pthread_mutex_lock(&weston_handle->input_event_mutex);
    weston_handle->input_events_accepting = false;
    pthread_mutex_unlock(&weston_handle->input_event_mutex);
    discard_pending_input_events(weston_handle);

    if (weston_handle->weston_object) {
        (*env)->DeleteGlobalRef(env, weston_handle->weston_object);
        weston_handle->weston_object = NULL;
    }

    if (weston_handle->pixman_updated_sem_initialized) {
        sem_destroy(&weston_handle->pixman_updated_sem);
        weston_handle->pixman_updated_sem_initialized = false;
    }

    if (weston_handle->output_event_source) {
        wl_event_source_remove(weston_handle->output_event_source);
        weston_handle->output_event_source = NULL;
    }
    if (weston_handle->input_event_source) {
        wl_event_source_remove(weston_handle->input_event_source);
        weston_handle->input_event_source = NULL;
    }
    if (weston_handle->output_event_fd != -1) {
        close(weston_handle->output_event_fd);
        weston_handle->output_event_fd = -1;
    }
    if (weston_handle->input_event_fd != -1) {
        close(weston_handle->input_event_fd);
        weston_handle->input_event_fd = -1;
    }

    if (weston_handle->text_backend) {
        winfusion_text_backend_destroy(weston_handle->text_backend);
        weston_handle->text_backend = NULL;
    }
    if (weston_handle->clipboard_backend) {
        winfusion_clipboard_backend_destroy(weston_handle->clipboard_backend);
        weston_handle->clipboard_backend = NULL;
    }
    if (compositor) {
        compositor->shutting_down = true;
        /* Destroy clients while the compositor and shell are still alive:
         * surface destroy listeners run into shell state. wl_display_destroy
         * does not destroy clients itself and the loop is already stopped,
         * so a client still connected here would leak its whole surface
         * tree (subsurfaces included) into the next container round. */
        wl_display_destroy_clients(display);
        weston_compositor_destroy(compositor);
    }

    for (int i = 0; i < 3; i++) {
        if (weston_handle->signals[i]) {
            wl_event_source_remove(weston_handle->signals[i]);
            weston_handle->signals[i] = NULL;
        }
    }

    if (display)
        wl_display_destroy(display);
    if (log_context)
        weston_log_ctx_destroy(log_context);
}

JNIEXPORT void JNICALL
Java_com_winfusion_core_wayland_Weston_destroy(JNIEnv *env, jobject thiz, jlong handle) {
    weston_handle_t *weston_handle = get_handle(env, handle);
    struct weston_compositor *compositor;
    struct wl_display *display = NULL;

    assert(weston_handle);

    compositor = weston_handle->compositor;
    if (compositor)
        display = compositor->wl_display;

    if (atomic_load(&weston_handle->display_running)) {
        ThrowWaylandRuntimeException("Weston display must be stopped before destroy.");
        return;
    }

    discard_pending_output_request(weston_handle);

    pthread_mutex_lock(&weston_handle->input_event_mutex);
    weston_handle->input_events_accepting = false;
    pthread_mutex_unlock(&weston_handle->input_event_mutex);

    if (weston_handle->output_event_source) {
        wl_event_source_remove(weston_handle->output_event_source);
        weston_handle->output_event_source = NULL;
    }
    if (weston_handle->input_event_source) {
        wl_event_source_remove(weston_handle->input_event_source);
        weston_handle->input_event_source = NULL;
    }
    if (weston_handle->output_event_fd != -1) {
        close(weston_handle->output_event_fd);
        weston_handle->output_event_fd = -1;
    }
    if (weston_handle->input_event_fd != -1) {
        close(weston_handle->input_event_fd);
        weston_handle->input_event_fd = -1;
    }
    discard_pending_input_events(weston_handle);

    if (weston_handle->text_backend) {
        winfusion_text_backend_destroy(weston_handle->text_backend);
        weston_handle->text_backend = NULL;
    }
    if (weston_handle->clipboard_backend) {
        winfusion_clipboard_backend_destroy(weston_handle->clipboard_backend);
        weston_handle->clipboard_backend = NULL;
    }

    if (compositor) {
        compositor->shutting_down = true;
        /* Same as the initialize error path: clients must die while the
         * shell is still there to answer their surface destroy listeners,
         * and before the compositor they point at is freed. */
        wl_display_destroy_clients(display);
        weston_compositor_destroy(compositor);
        weston_handle->compositor = NULL;
        weston_handle->output = NULL;
        release_native_window(weston_handle);
    }

    for (int i = 0; i < 3; i++) {
        if (weston_handle->signals[i]) {
            wl_event_source_remove(weston_handle->signals[i]);
            weston_handle->signals[i] = NULL;
        }
    }

    if (display)
        wl_display_destroy(display);
    if (weston_handle->log_context)
        weston_log_ctx_destroy(weston_handle->log_context);
    if (weston_handle->weston_object)
        (*env)->DeleteGlobalRef(env, weston_handle->weston_object);
    if (weston_handle->pixman_updated_sem_initialized)
        sem_destroy(&weston_handle->pixman_updated_sem);

    pthread_cond_destroy(&weston_handle->surface_control_cond);
    pthread_mutex_destroy(&weston_handle->surface_control_mutex);
    pthread_mutex_destroy(&weston_handle->output_event_mutex);
    pthread_mutex_destroy(&weston_handle->input_event_mutex);
    free(weston_handle);
}

JNIEXPORT void JNICALL
Java_com_winfusion_core_wayland_Weston_startDisplay(JNIEnv *env, jobject thiz, jlong handle) {
    weston_handle_t *weston_handle = get_handle(env, handle);

    assert(weston_handle);
    assert(weston_handle->compositor);
    assert(!atomic_load(&weston_handle->display_running));

    weston_handle->weston_thread = env;
    if (!wl_event_loop_add_idle(wl_display_get_event_loop(
                                        weston_handle->compositor->wl_display),
                                display_started_handler, weston_handle)) {
        LOGE(TAG, "Failed to register display start handler.");
        return;
    }

    wl_display_run(weston_handle->compositor->wl_display);

    LOGD(TAG, "Weston display terminated.");

    /* Disable GL/Pixman output on the compositor thread before other
     * threads tear down the native window. Avoids EGL_BAD_ACCESS from
     * eglMakeCurrent during late destroy on a non-compositor thread. */
    destroy_native_output_surface(weston_handle);
    drain_pending_output_releases(weston_handle);
    if (weston_handle->output && weston_handle->output->enabled)
        weston_output_disable(weston_handle->output);
    release_native_window(weston_handle);
    pthread_mutex_lock(&weston_handle->output_event_mutex);
    weston_handle->output_events_accepting = false;
    pthread_mutex_unlock(&weston_handle->output_event_mutex);
    discard_pending_output_request(weston_handle);

    atomic_store(&weston_handle->display_running, false);
}

JNIEXPORT void JNICALL
Java_com_winfusion_core_wayland_Weston_stopDisplay(JNIEnv *env, jobject thiz, jlong handle) {
    weston_handle_t *weston_handle = get_handle(env, handle);

    assert(weston_handle);
    assert(weston_handle->compositor);

    wl_display_terminate(weston_handle->compositor->wl_display);
}

JNIEXPORT jboolean JNICALL
Java_com_winfusion_core_wayland_Weston_isDisplayRunning(JNIEnv *env, jobject thiz, jlong handle) {
    weston_handle_t *weston_handle = get_handle(env, handle);
    assert(weston_handle);

    return atomic_load(&weston_handle->display_running);
}

static inline weston_handle_t * get_handle(JNIEnv *env, jlong handle) {
    if (!handle) {
        ThrowWaylandRuntimeException("Handle can't be null.");
        return NULL;
    }

    return (weston_handle_t *) handle;
}

static void display_started_handler(void *data) {
    weston_handle_t *weston_handle = data;
    atomic_store(&weston_handle->display_running, true);
}

static void notify_output_state(weston_handle_t *weston_handle,
                                uint64_t generation, bool enabled) {
    JNIEnv *env = weston_handle->weston_thread;
    bool direct = enabled && (weston_handle->backend_api.direct_present ||
                              weston_handle->ahb_surface_control != NULL);

    (*env)->CallVoidMethod(env, weston_handle->weston_object,
                           weston_handle->output_state_method_id,
                           (jlong) generation, enabled, direct);
    if ((*env)->ExceptionCheck(env)) {
        (*env)->ExceptionDescribe(env);
        (*env)->ExceptionClear(env);
    }
}

/* 文本输入状态（有没有窗口在收字 + 光标矩形）变化，从合成器线程报给 Java。
 * 这里只做一次转发：Java 侧只负责把动作甩到主线程，不回调进合成器、也不阻塞，
 * 否则会卡在 wl_display 的派发里。异常按现有回调的写法就地清掉。 */
static void text_input_state_changed(void *data, bool focused, int32_t x, int32_t y,
                                     int32_t width, int32_t height) {
    weston_handle_t *weston_handle = (weston_handle_t *) data;
    JNIEnv *env;

    if (!weston_handle || !weston_handle->weston_thread ||
        !weston_handle->weston_object || !weston_handle->text_input_state_method_id)
        return;

    env = weston_handle->weston_thread;
    (*env)->CallVoidMethod(env, weston_handle->weston_object,
                           weston_handle->text_input_state_method_id,
                           focused ? JNI_TRUE : JNI_FALSE,
                           (jint) x, (jint) y, (jint) width, (jint) height);
    if ((*env)->ExceptionCheck(env)) {
        (*env)->ExceptionDescribe(env);
        (*env)->ExceptionClear(env);
    }
}

/* 容器里复制了文本，转给 Java 写进系统剪贴板。
 * 传字节而不是 String：wine 那边进出都是不带 NUL 的 UTF-8，中间不再转一次编码。
 * 回调在合成器线程上，Java 侧只做转发，主线程自己切。 */
static void clipboard_text_copied(void *data, const char *text, size_t length) {
    weston_handle_t *weston_handle = (weston_handle_t *) data;
    JNIEnv *env;
    jbyteArray array;

    if (!weston_handle || !weston_handle->weston_thread ||
        !weston_handle->weston_object || !weston_handle->clipboard_text_method_id)
        return;
    if (!text || length == 0 || length > (size_t) INT32_MAX)
        return;

    env = weston_handle->weston_thread;
    array = (*env)->NewByteArray(env, (jsize) length);
    if (!array) {
        (*env)->ExceptionClear(env);
        return;
    }
    (*env)->SetByteArrayRegion(env, array, 0, (jsize) length, (const jbyte *) text);
    (*env)->CallVoidMethod(env, weston_handle->weston_object,
                           weston_handle->clipboard_text_method_id, array);
    (*env)->DeleteLocalRef(env, array);
    if ((*env)->ExceptionCheck(env)) {
        (*env)->ExceptionDescribe(env);
        (*env)->ExceptionClear(env);
    }
}

static void release_native_window(weston_handle_t *weston_handle) {
    ANativeWindow *window = weston_handle->backend_api.window;

    if (!window)
        return;

    destroy_native_output_surface(weston_handle);
    weston_handle->backend_api.window = NULL;
    ANativeWindow_release(window);
}

static bool create_native_output_surface(weston_handle_t *weston_handle) {
    ASurfaceControl *surface_control;

    if (!weston_handle->backend_api.window ||
        !load_native_surface_control_api())
        return false;

    surface_control = native_surface_control_api.create_from_window(
            weston_handle->backend_api.window, "WinFusion AHB output");
    if (!surface_control) {
        if (!atomic_exchange(&surface_control_fallback_warned, true))
            LOGD(TAG, "Native SurfaceControl unavailable; using Java GL fallback.");
        return false;
    }

    pthread_mutex_lock(&weston_handle->surface_control_mutex);
    weston_handle->ahb_surface_control = surface_control;
    weston_handle->surface_control_destroying = false;
    weston_handle->surface_control_has_buffer = false;
    weston_handle->surface_control_buffer_id = 0;
    weston_handle->surface_control_frame_id = 0;
    pthread_mutex_unlock(&weston_handle->surface_control_mutex);
    return true;
}

static void destroy_native_output_surface(weston_handle_t *weston_handle) {
    ASurfaceTransaction *transaction = NULL;
    ASurfaceControl *surface_control;
    bool wait_for_completion = false;

    pthread_mutex_lock(&weston_handle->surface_control_mutex);
    surface_control = weston_handle->ahb_surface_control;
    if (!surface_control) {
        pthread_mutex_unlock(&weston_handle->surface_control_mutex);
        return;
    }

    weston_handle->surface_control_destroying = true;
    if (weston_handle->surface_control_has_buffer)
        transaction = native_surface_control_api.transaction_create();
    if (transaction) {
        weston_handle->surface_control_callbacks++;
        wait_for_completion = true;
        pthread_mutex_unlock(&weston_handle->surface_control_mutex);
        native_surface_control_api.transaction_reparent(
                transaction, surface_control, NULL);
        native_surface_control_api.transaction_set_on_complete(
                transaction, weston_handle, native_output_surface_detached);
        native_surface_control_api.transaction_apply(transaction);
        native_surface_control_api.transaction_delete(transaction);
    } else {
        bool had_buffer = weston_handle->surface_control_has_buffer;

        weston_handle->surface_control_has_buffer = false;
        weston_handle->surface_control_buffer_id = 0;
        weston_handle->surface_control_frame_id = 0;
        weston_handle->ahb_surface_control = NULL;
        wait_for_completion = weston_handle->surface_control_callbacks != 0;
        pthread_mutex_unlock(&weston_handle->surface_control_mutex);
        if (had_buffer)
            LOGE(TAG, "Failed to create native detach transaction; "
                      "retaining the current Weston slot until output teardown.");
    }

    if (wait_for_completion) {
        pthread_mutex_lock(&weston_handle->surface_control_mutex);
        while (weston_handle->surface_control_callbacks)
            pthread_cond_wait(&weston_handle->surface_control_cond,
                              &weston_handle->surface_control_mutex);
        weston_handle->surface_control_has_buffer = false;
        weston_handle->surface_control_buffer_id = 0;
        weston_handle->surface_control_frame_id = 0;
        weston_handle->ahb_surface_control = NULL;
        pthread_mutex_unlock(&weston_handle->surface_control_mutex);
    }

    native_surface_control_api.release(surface_control);
    weston_handle->backend_api.notify_output_repaint_buffer_native = NULL;
}

static void fallback_native_output_surface(weston_handle_t *weston_handle) {
    if (!atomic_exchange(&surface_control_fallback_warned, true))
        LOGD(TAG, "Native SurfaceControl submission failed; using Java GL fallback.");
    destroy_native_output_surface(weston_handle);
    if (weston_handle->output && weston_handle->output->enabled)
        notify_output_state(weston_handle, weston_handle->output_generation,
                            true);
}

static bool signal_output_event_locked(weston_handle_t *weston_handle) {
    int ret;

    if (!weston_handle->output_events_accepting || weston_handle->output_event_fd == -1)
        return false;

    do {
        ret = eventfd_write(weston_handle->output_event_fd, 1);
    } while (ret == -1 && errno == EINTR);

    if (ret == 0 || errno == EAGAIN)
        return true;

    LOGE(TAG, "Failed to signal output event: %s", strerror(errno));
    return false;
}

static bool queue_output_request(weston_handle_t *weston_handle,
                                 output_request_type request,
                                 ANativeWindow *window,
                                 uint64_t generation) {
    ANativeWindow *old_window = NULL;

    pthread_mutex_lock(&weston_handle->output_event_mutex);
    if (!weston_handle->output_events_accepting ||
        !signal_output_event_locked(weston_handle)) {
        pthread_mutex_unlock(&weston_handle->output_event_mutex);
        if (window)
            ANativeWindow_release(window);
        return false;
    }

    if (request == OUTPUT_REQUEST_ENABLE) {
        old_window = weston_handle->pending_output_window;
        weston_handle->pending_output_window = window;
        if (weston_handle->pending_output_request == OUTPUT_REQUEST_DISABLE)
            weston_handle->pending_output_force_disable = true;
        weston_handle->pending_output_request = OUTPUT_REQUEST_ENABLE;
        weston_handle->pending_output_generation = generation;
    } else if (request == OUTPUT_REQUEST_DISABLE) {
        old_window = weston_handle->pending_output_window;
        weston_handle->pending_output_window = NULL;
        weston_handle->pending_output_request = OUTPUT_REQUEST_DISABLE;
        weston_handle->pending_output_force_disable = true;
        weston_handle->pending_output_generation = generation;
    }

    pthread_mutex_unlock(&weston_handle->output_event_mutex);

    if (old_window)
        ANativeWindow_release(old_window);
    return true;
}

static bool queue_output_release(weston_handle_t *weston_handle,
                                 uint32_t buffer_id, uint64_t frame_id,
                                 int fence_fd) {
    output_release_t release = {
            .buffer_id = buffer_id,
            .frame_id = frame_id,
            .fence_fd = fence_fd,
    };
    bool queued;

    pthread_mutex_lock(&weston_handle->output_event_mutex);
    if (!weston_handle->output_events_accepting ||
        weston_handle->output_event_fd == -1 ||
        !weston_handle->backend_api.release_output_buffer) {
        pthread_mutex_unlock(&weston_handle->output_event_mutex);
        if (fence_fd >= 0)
            close(fence_fd);
        return false;
    }
    if (rb_Full(&weston_handle->output_release_rb)) {
        weston_handle->output_release_overflows++;
        pthread_mutex_unlock(&weston_handle->output_event_mutex);
        if (fence_fd >= 0)
            close(fence_fd);
        return false;
    }

    if (!signal_output_event_locked(weston_handle)) {
        pthread_mutex_unlock(&weston_handle->output_event_mutex);
        if (fence_fd >= 0)
            close(fence_fd);
        return false;
    }
    queued = rb_Push(&weston_handle->output_release_rb, &release);
    pthread_mutex_unlock(&weston_handle->output_event_mutex);
    if (!queued) {
        if (fence_fd >= 0)
            close(fence_fd);
        LOGE(TAG, "Failed to queue output release for frame %u/%llu.",
             buffer_id, (unsigned long long) frame_id);
    }
    return queued;
}

static void discard_pending_output_releases(weston_handle_t *weston_handle) {
    output_release_t release;

    pthread_mutex_lock(&weston_handle->output_event_mutex);
    while (rb_Pop(&weston_handle->output_release_rb, &release)) {
        if (release.fence_fd >= 0)
            close(release.fence_fd);
    }
    pthread_mutex_unlock(&weston_handle->output_event_mutex);
}

static void drain_pending_output_releases(weston_handle_t *weston_handle) {
    output_release_t releases[OUTPUT_RELEASE_QUEUE_SIZE];
    uint32_t release_count = 0;

    pthread_mutex_lock(&weston_handle->output_event_mutex);
    while (release_count < OUTPUT_RELEASE_QUEUE_SIZE &&
           rb_Pop(&weston_handle->output_release_rb,
                  &releases[release_count]))
        release_count++;
    pthread_mutex_unlock(&weston_handle->output_event_mutex);

    for (uint32_t i = 0; i < release_count; i++) {
        if (weston_handle->backend_api.release_output_buffer) {
            weston_handle->backend_api.release_output_buffer(
                    weston_handle->backend_api.backend,
                    releases[i].buffer_id, releases[i].frame_id,
                    releases[i].fence_fd);
        } else if (releases[i].fence_fd >= 0) {
            close(releases[i].fence_fd);
        }
    }
}

static void discard_pending_output_request(weston_handle_t *weston_handle) {
    ANativeWindow *window;

    pthread_mutex_lock(&weston_handle->output_event_mutex);
    weston_handle->output_events_accepting = false;
    window = weston_handle->pending_output_window;
    weston_handle->pending_output_window = NULL;
    weston_handle->pending_output_request = OUTPUT_REQUEST_NONE;
    weston_handle->pending_output_force_disable = false;
    weston_handle->pending_output_generation = 0;
    pthread_mutex_unlock(&weston_handle->output_event_mutex);

    if (window)
        ANativeWindow_release(window);
    discard_pending_output_releases(weston_handle);
}

static int output_event_handler(int fd, uint32_t mask, void *data) {
    weston_handle_t *weston_handle = data;
    output_release_t releases[OUTPUT_RELEASE_QUEUE_SIZE];
    uint32_t release_count = 0;
    uint32_t overflow_count;
    output_request_type request;
    ANativeWindow *window;
    bool force_disable;
    bool repaint;
    uint64_t generation;
    eventfd_t value;
    int ret;

    do {
        ret = eventfd_read(fd, &value);
    } while (ret == -1 && errno == EINTR);
    if (ret == -1 && errno != EAGAIN) {
        LOGE(TAG, "Failed to read output event: %s", strerror(errno));
        return -1;
    }

    pthread_mutex_lock(&weston_handle->output_event_mutex);
    while (release_count < OUTPUT_RELEASE_QUEUE_SIZE &&
           rb_Pop(&weston_handle->output_release_rb,
                  &releases[release_count]))
        release_count++;
    overflow_count = weston_handle->output_release_overflows;
    weston_handle->output_release_overflows = 0;
    request = weston_handle->pending_output_request;
    window = weston_handle->pending_output_window;
    force_disable = weston_handle->pending_output_force_disable;
    generation = weston_handle->pending_output_generation;
    repaint = request == OUTPUT_REQUEST_ENABLE;
    weston_handle->pending_output_request = OUTPUT_REQUEST_NONE;
    weston_handle->pending_output_window = NULL;
    weston_handle->pending_output_force_disable = false;
    weston_handle->pending_output_generation = 0;
    pthread_mutex_unlock(&weston_handle->output_event_mutex);

    if (overflow_count)
        LOGE(TAG, "Output release queue overflowed %u time(s).",
             overflow_count);

    for (uint32_t i = 0; i < release_count; i++) {
        if (weston_handle->backend_api.release_output_buffer)
            weston_handle->backend_api.release_output_buffer(
                    weston_handle->backend_api.backend,
                    releases[i].buffer_id, releases[i].frame_id,
                    releases[i].fence_fd);
        else if (releases[i].fence_fd >= 0)
            close(releases[i].fence_fd);
    }

    if (force_disable || request == OUTPUT_REQUEST_DISABLE) {
        /* The native SurfaceControl layer binds to the outgoing window and
         * must be torn down before the window reference changes. */
        destroy_native_output_surface(weston_handle);
        drain_pending_output_releases(weston_handle);
        /* Drop the Android window but keep the Weston output alive. The AHB
         * present paths never render into the ANativeWindow, and even the
         * direct-present path only needs its EGLSurface recreated, which
         * set_window() handles in place. Tearing the whole output down here
         * was what turned app backgrounding into a crash/black screen. */
        if (weston_handle->backend_api.set_window)
            weston_handle->backend_api.set_window(
                    weston_handle->backend_api.backend, NULL);
        else
            release_native_window(weston_handle);
    }

    if (request == OUTPUT_REQUEST_ENABLE) {
        bool window_changed = weston_handle->backend_api.window != window;

        weston_handle->output_generation = generation;
        if (!window_changed) {
            ANativeWindow_release(window);
            window = NULL;
        } else if (weston_handle->backend_api.set_window) {
            if (weston_handle->backend_api.set_window(
                        weston_handle->backend_api.backend, window)) {
                /* ownership transferred */
                window = NULL;
            } else {
                LOGE(TAG, "Failed to set Weston output window.");
                release_native_window(weston_handle);
                window = NULL;
            }
        } else {
            /* Fallback for builds without set_window(): full teardown. */
            destroy_native_output_surface(weston_handle);
            drain_pending_output_releases(weston_handle);
            weston_output_disable(weston_handle->output);
            release_native_window(weston_handle);
            weston_handle->backend_api.window = window;
            window = NULL;
        }

        weston_handle->backend_api.notify_output_repaint_buffer_native =
                load_native_surface_control_api()
                        ? notify_output_repaint_buffer_native : NULL;

        if (!weston_handle->output->enabled &&
            weston_output_enable(weston_handle->output)) {
            LOGE(TAG, "Failed to enable Weston output.");
            release_native_window(weston_handle);
        } else if (!weston_handle->backend_api.direct_present &&
                   !weston_handle->ahb_surface_control &&
                   !create_native_output_surface(weston_handle)) {
            weston_handle->backend_api.notify_output_repaint_buffer_native = NULL;
        }
        repaint = true;
    }

    if (window)
        ANativeWindow_release(window);
    if (repaint && weston_handle->output->enabled)
        weston_compositor_damage_all(weston_handle->compositor);
    if (request != OUTPUT_REQUEST_NONE)
        notify_output_state(weston_handle, generation,
                            request == OUTPUT_REQUEST_ENABLE &&
                            weston_handle->output->enabled &&
                            weston_handle->backend_api.window != NULL);

    return 0;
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

static void notify_output_repaint_buffer(const void *handle, AHardwareBuffer *buffer) {
    weston_handle_t *weston_handle = (weston_handle_t *) handle;
    jobject hardware_buffer;
    JNIEnv *env;
    struct timespec timeout;
    bool callback_failed;
    int wait_result;

    assert(weston_handle);
    assert(buffer);

    env = weston_handle->weston_thread;
    hardware_buffer = AHardwareBuffer_toHardwareBuffer(env, buffer);
    if (!hardware_buffer)
        goto clear_exception;

    (*env)->CallVoidMethod(env, weston_handle->weston_object,
                           weston_handle->pixman_updated_method_id,
                           hardware_buffer,
                           weston_handle->weston_config.screen_width,
                           weston_handle->weston_config.screen_height);
    callback_failed = (*env)->ExceptionCheck(env);
    (*env)->DeleteLocalRef(env, hardware_buffer);

    wait_result = clock_gettime(CLOCK_REALTIME, &timeout);
    if (!wait_result) {
        timeout.tv_sec += PIXMAN_RENDER_TIMEOUT_SECONDS;
        do {
            wait_result = sem_timedwait(&weston_handle->pixman_updated_sem, &timeout);
        } while (wait_result == -1 && errno == EINTR);
    }

    if (callback_failed) {
        (*env)->ExceptionDescribe(env);
        (*env)->ExceptionClear(env);
    }
    if (wait_result == -1) {
        LOGE(TAG, "Failed to wait for Pixman rendering: %s", strerror(errno));
        wl_display_terminate(weston_handle->compositor->wl_display);
    }
    return;

clear_exception:
    if ((*env)->ExceptionCheck(env)) {
        (*env)->ExceptionDescribe(env);
        (*env)->ExceptionClear(env);
    }
}

static bool notify_output_repaint_buffer_async(const void *handle,
                                               AHardwareBuffer *buffer,
                                               uint32_t buffer_id,
                                               uint64_t frame_id) {
    weston_handle_t *weston_handle = (weston_handle_t *) handle;
    jobject hardware_buffer;
    JNIEnv *env;
    bool callback_failed;

    if (!weston_handle || !buffer || !weston_handle->weston_thread ||
        !weston_handle->weston_object ||
        !weston_handle->buffer_updated_async_method_id)
        return false;

    env = weston_handle->weston_thread;
    hardware_buffer = AHardwareBuffer_toHardwareBuffer(env, buffer);
    if (!hardware_buffer) {
        if ((*env)->ExceptionCheck(env)) {
            (*env)->ExceptionDescribe(env);
            (*env)->ExceptionClear(env);
        }
        return false;
    }

    (*env)->CallVoidMethod(
            env, weston_handle->weston_object,
            weston_handle->buffer_updated_async_method_id,
            hardware_buffer,
            weston_handle->weston_config.screen_width,
            weston_handle->weston_config.screen_height,
            (jint) buffer_id, (jlong) frame_id);
    callback_failed = (*env)->ExceptionCheck(env);
    (*env)->DeleteLocalRef(env, hardware_buffer);
    if (callback_failed) {
        (*env)->ExceptionDescribe(env);
        (*env)->ExceptionClear(env);
    }
    return !callback_failed;
}

static bool load_native_surface_control_api(void) {
    native_surface_control_api_t *api = &native_surface_control_api;
    static pthread_mutex_t load_mutex = PTHREAD_MUTEX_INITIALIZER;
    bool available;

    pthread_mutex_lock(&load_mutex);
    if (api->library) {
        available = api->create_from_window != NULL;
        pthread_mutex_unlock(&load_mutex);
        return available;
    }
    if (android_get_device_api_level() < 29)
        goto unavailable;

    api->library = dlopen("libandroid.so", RTLD_NOW | RTLD_LOCAL);
    if (!api->library)
        goto unavailable;

#define LOAD_SURFACE_CONTROL(name, symbol) \
    *(void **) (&api->name) = dlsym(api->library, symbol)
    LOAD_SURFACE_CONTROL(create_from_window,
                         "ASurfaceControl_createFromWindow");
    LOAD_SURFACE_CONTROL(release, "ASurfaceControl_release");
    LOAD_SURFACE_CONTROL(transaction_create,
                         "ASurfaceTransaction_create");
    LOAD_SURFACE_CONTROL(transaction_delete,
                         "ASurfaceTransaction_delete");
    LOAD_SURFACE_CONTROL(transaction_apply,
                         "ASurfaceTransaction_apply");
    LOAD_SURFACE_CONTROL(transaction_set_buffer,
                         "ASurfaceTransaction_setBuffer");
    LOAD_SURFACE_CONTROL(transaction_set_on_complete,
                         "ASurfaceTransaction_setOnComplete");
    LOAD_SURFACE_CONTROL(transaction_reparent,
                         "ASurfaceTransaction_reparent");
    LOAD_SURFACE_CONTROL(get_previous_release_fence,
                         "ASurfaceTransactionStats_getPreviousReleaseFenceFd");
#undef LOAD_SURFACE_CONTROL

    if (api->create_from_window && api->release &&
        api->transaction_create && api->transaction_delete &&
        api->transaction_apply && api->transaction_set_buffer &&
        api->transaction_set_on_complete &&
        api->transaction_reparent &&
        api->get_previous_release_fence)
        goto available;

    dlclose(api->library);
    memset(api, 0, sizeof(*api));
unavailable:
    pthread_mutex_unlock(&load_mutex);
    return false;

available:
    pthread_mutex_unlock(&load_mutex);
    return true;
}

static void native_output_transaction_complete(
        void *data, ASurfaceTransactionStats *stats) {
    native_output_completion_t *completion = data;
    weston_handle_t *weston_handle = completion->weston_handle;
    int fence_fd = native_surface_control_api.get_previous_release_fence(
            stats, completion->surface_control);
    bool release_frame = false;

    pthread_mutex_lock(&weston_handle->surface_control_mutex);
    if (completion->buffer_id)
        release_frame = true;
    pthread_mutex_unlock(&weston_handle->surface_control_mutex);

    if (release_frame) {
        queue_output_release(weston_handle, completion->buffer_id,
                             completion->frame_id, fence_fd);
    } else if (fence_fd >= 0) {
        close(fence_fd);
    }

    pthread_mutex_lock(&weston_handle->surface_control_mutex);
    if (weston_handle->surface_control_callbacks)
        weston_handle->surface_control_callbacks--;
    if (!weston_handle->surface_control_callbacks)
        pthread_cond_broadcast(&weston_handle->surface_control_cond);
    pthread_mutex_unlock(&weston_handle->surface_control_mutex);
    free(completion);
}

static void native_output_surface_detached(
        void *data, ASurfaceTransactionStats *stats) {
    weston_handle_t *weston_handle = data;
    ASurfaceControl *surface_control;
    uint32_t buffer_id;
    uint64_t frame_id;
    int fence_fd;

    pthread_mutex_lock(&weston_handle->surface_control_mutex);
    surface_control = weston_handle->ahb_surface_control;
    buffer_id = weston_handle->surface_control_buffer_id;
    frame_id = weston_handle->surface_control_frame_id;
    pthread_mutex_unlock(&weston_handle->surface_control_mutex);

    fence_fd = native_surface_control_api.get_previous_release_fence(
            stats, surface_control);
    if (buffer_id) {
        queue_output_release(weston_handle, buffer_id, frame_id, fence_fd);
    } else if (fence_fd >= 0) {
        close(fence_fd);
    }

    pthread_mutex_lock(&weston_handle->surface_control_mutex);
    if (weston_handle->surface_control_callbacks)
        weston_handle->surface_control_callbacks--;
    if (!weston_handle->surface_control_callbacks)
        pthread_cond_broadcast(&weston_handle->surface_control_cond);
    pthread_mutex_unlock(&weston_handle->surface_control_mutex);
}

static bool notify_output_repaint_buffer_native(
        const void *handle, AHardwareBuffer *buffer,
        uint32_t buffer_id, uint64_t frame_id, int acquire_fence_fd) {
    weston_handle_t *weston_handle = (weston_handle_t *) handle;
    native_output_completion_t *completion;
    ASurfaceTransaction *transaction;
    ASurfaceControl *surface_control;
    uint32_t previous_buffer_id;
    uint64_t previous_frame_id;

    if (!weston_handle || !buffer || !load_native_surface_control_api())
        return false;

    pthread_mutex_lock(&weston_handle->surface_control_mutex);
    if (!weston_handle->ahb_surface_control ||
        weston_handle->surface_control_destroying) {
        pthread_mutex_unlock(&weston_handle->surface_control_mutex);
        return false;
    }

    previous_buffer_id = weston_handle->surface_control_buffer_id;
    previous_frame_id = weston_handle->surface_control_frame_id;
    surface_control = weston_handle->ahb_surface_control;
    completion = calloc(1, sizeof(*completion));
    if (!completion) {
        pthread_mutex_unlock(&weston_handle->surface_control_mutex);
        fallback_native_output_surface(weston_handle);
        return false;
    }

    transaction = native_surface_control_api.transaction_create();
    if (!transaction) {
        free(completion);
        pthread_mutex_unlock(&weston_handle->surface_control_mutex);
        fallback_native_output_surface(weston_handle);
        return false;
    }

    completion->weston_handle = weston_handle;
    completion->surface_control = surface_control;
    completion->buffer_id = previous_buffer_id;
    completion->frame_id = previous_frame_id;
    weston_handle->surface_control_buffer_id = buffer_id;
    weston_handle->surface_control_frame_id = frame_id;
    weston_handle->surface_control_has_buffer = true;
    weston_handle->surface_control_callbacks++;

    pthread_mutex_unlock(&weston_handle->surface_control_mutex);

    native_surface_control_api.transaction_set_buffer(
            transaction, surface_control, buffer,
            acquire_fence_fd);
    native_surface_control_api.transaction_set_on_complete(
            transaction, completion, native_output_transaction_complete);
    native_surface_control_api.transaction_apply(transaction);
    native_surface_control_api.transaction_delete(transaction);

    if (!atomic_exchange(&surface_control_path_logged, true))
        LOGD(TAG, "Using native SurfaceControl AHardwareBuffer present.");
    return true;
}

static bool has_extension(const char *extensions, const char *extension) {
    const char *match;
    size_t length;

    if (!extensions || !extension || strchr(extension, ' '))
        return false;

    length = strlen(extension);
    match = extensions;
    while ((match = strstr(match, extension))) {
        if ((match == extensions || match[-1] == ' ') &&
            (match[length] == '\0' || match[length] == ' '))
            return true;
        match += length;
    }
    return false;
}

static bool clear_gl_errors(void) {
    GLenum error;

    for (int i = 0; i < 16; i++) {
        error = glGetError();
        if (error == GL_NO_ERROR)
            return true;
        if (error == GL_CONTEXT_LOST_KHR)
            return false;
    }
    return false;
}

static bool upload_hardware_buffer(AHardwareBuffer *buffer, GLuint texture,
                                   bool allocate_texture) {
    AHardwareBuffer_Desc desc;
    uint8_t *data;
    uint8_t *packed = NULL;
    size_t row_size;
    size_t packed_size;
    int ret;
    bool success = false;

    AHardwareBuffer_describe(buffer, &desc);
    ret = AHardwareBuffer_lock(buffer, AHARDWAREBUFFER_USAGE_CPU_READ_OFTEN,
                               -1, NULL, (void **) &data);
    if (ret || !data) {
        LOGE(TAG, "Failed to lock AHardwareBuffer for upload: %d", ret);
        return false;
    }

    row_size = (size_t) desc.width * 4;
    if (desc.stride != desc.width) {
        if (desc.height && row_size > SIZE_MAX / desc.height)
            goto unlock;
        packed_size = row_size * desc.height;
        packed = malloc(packed_size);
        if (!packed)
            goto unlock;
        for (uint32_t y = 0; y < desc.height; y++)
            memcpy(packed + y * row_size,
                   data + (size_t) y * desc.stride * 4, row_size);
        data = packed;
    }

    if (!clear_gl_errors())
        goto unlock;
    glBindTexture(GL_TEXTURE_2D, texture);
    if (allocate_texture) {
        glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA, (GLsizei) desc.width,
                     (GLsizei) desc.height, 0, GL_RGBA,
                     GL_UNSIGNED_BYTE, data);
    } else {
        glTexSubImage2D(GL_TEXTURE_2D, 0, 0, 0, (GLsizei) desc.width,
                        (GLsizei) desc.height, GL_RGBA,
                        GL_UNSIGNED_BYTE, data);
    }
    success = glGetError() == GL_NO_ERROR;

unlock:
    free(packed);
    if (AHardwareBuffer_unlock(buffer, NULL))
        success = false;
    return success;
}

static jlong bind_hardware_buffer(JNIEnv *env, jobject hardware_buffer,
                                  GLuint texture, bool allow_upload) {
    hardware_buffer_image_t *state;
    AHardwareBuffer *buffer;
    EGLDisplay display;
    EGLClientBuffer client_buffer;
    EGLImageKHR image;
    const char *egl_extensions;
    const char *gl_extensions;
    const EGLint attributes[] = { EGL_NONE };
    PFNEGLGETNATIVECLIENTBUFFERANDROIDPROC get_native_client_buffer;
    PFNEGLCREATEIMAGEKHRPROC create_image;
    PFNEGLDESTROYIMAGEKHRPROC destroy_image;
    PFNGLEGLIMAGETARGETTEXTURE2DOESPROC image_target_texture;

    state = calloc(1, sizeof(*state));
    if (!state)
        return 0;
    state->display = EGL_NO_DISPLAY;
    state->image = EGL_NO_IMAGE_KHR;

    buffer = AHardwareBuffer_fromHardwareBuffer(env, hardware_buffer);
    if (!buffer)
        goto error;

    display = eglGetCurrentDisplay();
    egl_extensions = display == EGL_NO_DISPLAY ? NULL :
                     eglQueryString(display, EGL_EXTENSIONS);
    gl_extensions = (const char *) glGetString(GL_EXTENSIONS);
    if (display != EGL_NO_DISPLAY &&
        has_extension(egl_extensions, "EGL_ANDROID_get_native_client_buffer") &&
        has_extension(egl_extensions, "EGL_ANDROID_image_native_buffer") &&
        (has_extension(egl_extensions, "EGL_KHR_image_base") ||
         has_extension(egl_extensions, "EGL_KHR_image")) &&
        has_extension(gl_extensions, "GL_OES_EGL_image")) {
        get_native_client_buffer = (PFNEGLGETNATIVECLIENTBUFFERANDROIDPROC)
                eglGetProcAddress("eglGetNativeClientBufferANDROID");
        create_image = (PFNEGLCREATEIMAGEKHRPROC)
                eglGetProcAddress("eglCreateImageKHR");
        destroy_image = (PFNEGLDESTROYIMAGEKHRPROC)
                eglGetProcAddress("eglDestroyImageKHR");
        image_target_texture = (PFNGLEGLIMAGETARGETTEXTURE2DOESPROC)
                eglGetProcAddress("glEGLImageTargetTexture2DOES");

        if (get_native_client_buffer && create_image && destroy_image &&
            image_target_texture) {
            client_buffer = get_native_client_buffer(buffer);
            if (client_buffer) {
                image = create_image(display, EGL_NO_CONTEXT,
                                     EGL_NATIVE_BUFFER_ANDROID,
                                     client_buffer, attributes);
                if (image != EGL_NO_IMAGE_KHR) {
                    if (clear_gl_errors()) {
                        glBindTexture(GL_TEXTURE_2D, texture);
                        image_target_texture(GL_TEXTURE_2D, image);
                        if (glGetError() == GL_NO_ERROR) {
                            state->display = display;
                            state->image = image;
                            state->destroy_image = destroy_image;
                            state->egl_image = true;
                            if (atomic_exchange(&hardware_buffer_render_path, 1) != 1)
                                LOGD(TAG, "Using AHardwareBuffer EGLImage rendering.");
                            return (jlong) (intptr_t) state;
                        }
                    }
                    if (!destroy_image(display, image)) {
                        state->display = display;
                        state->image = image;
                        state->destroy_image = destroy_image;
                    }
                }
            }
        }
    }

    if (allow_upload && upload_hardware_buffer(buffer, texture, true)) {
        if (atomic_exchange(&hardware_buffer_render_path, 2) != 2)
            LOGD(TAG, "Using AHardwareBuffer CPU upload fallback.");
        return (jlong) (intptr_t) state;
    }

    LOGE(TAG, "Failed to bind AHardwareBuffer to texture.");

error:
    release_hardware_buffer_image(state, true);
    return 0;
}

static bool release_hardware_buffer_image(hardware_buffer_image_t *state,
                                          bool discard) {
    EGLint error;

    if (state->image != EGL_NO_IMAGE_KHR &&
        !state->destroy_image(state->display, state->image)) {
        error = eglGetError();
        if (!discard && error != EGL_BAD_DISPLAY &&
            error != EGL_NOT_INITIALIZED) {
            LOGE(TAG, "Failed to destroy AHardwareBuffer EGLImage: 0x%x", error);
            return false;
        }
    }
    free(state);
    return true;
}

static int create_consumer_release_fence(void) {
    static const EGLint attributes[] = { EGL_NONE };
    EGLDisplay display = eglGetCurrentDisplay();
    const char *extensions;
    EGLSyncKHR sync;
    int fence_fd;

    if (display != consumer_fence_state.display) {
        memset(&consumer_fence_state, 0, sizeof(consumer_fence_state));
        consumer_fence_state.display = display;
        extensions = display == EGL_NO_DISPLAY ? NULL :
                     eglQueryString(display, EGL_EXTENSIONS);
        if (display != EGL_NO_DISPLAY &&
            has_extension(extensions, "EGL_KHR_fence_sync") &&
            has_extension(extensions, "EGL_ANDROID_native_fence_sync")) {
            consumer_fence_state.create_sync =
                    (PFNEGLCREATESYNCKHRPROC)
                    eglGetProcAddress("eglCreateSyncKHR");
            consumer_fence_state.destroy_sync =
                    (PFNEGLDESTROYSYNCKHRPROC)
                    eglGetProcAddress("eglDestroySyncKHR");
            consumer_fence_state.dup_native_fence_fd =
                    (PFNEGLDUPNATIVEFENCEFDANDROIDPROC)
                    eglGetProcAddress("eglDupNativeFenceFDANDROID");
            consumer_fence_state.available =
                    consumer_fence_state.create_sync &&
                    consumer_fence_state.destroy_sync &&
                    consumer_fence_state.dup_native_fence_fd;
        }
    }

    if (!consumer_fence_state.available)
        goto blocking_fallback;

    sync = consumer_fence_state.create_sync(
            display, EGL_SYNC_NATIVE_FENCE_ANDROID, attributes);
    if (sync == EGL_NO_SYNC_KHR)
        goto blocking_fallback;

    glFlush();
    fence_fd = consumer_fence_state.dup_native_fence_fd(display, sync);
    consumer_fence_state.destroy_sync(display, sync);
    if (fence_fd >= 0) {
        if (!atomic_exchange(&consumer_fence_available_logged, true))
            LOGD(TAG, "Using EGL_ANDROID_native_fence_sync for consumer release.");
        return fence_fd;
    }

blocking_fallback:
    if (!atomic_exchange(&consumer_fence_fallback_warned, true))
        LOGD(TAG, "Consumer native fence unavailable; using glFinish fallback.");
    glFinish();
    return -1;
}

static void notify_backend_destroy(const void *handle) {
    LOGD(TAG, "notify_backend_destroy was called.");
}

JNIEXPORT jlong JNICALL
Java_com_winfusion_core_wayland_PixmanBufferRenderer_nativeBindHardwareBuffer(
        JNIEnv *env, jclass clazz, jobject hardware_buffer, jint texture,
        jboolean allow_upload) {
    if (!hardware_buffer || texture <= 0)
        return 0;
    return bind_hardware_buffer(env, hardware_buffer, (GLuint) texture,
                                allow_upload);
}

JNIEXPORT jboolean JNICALL
Java_com_winfusion_core_wayland_PixmanBufferRenderer_nativeReleaseHardwareBufferImage(
        JNIEnv *env, jclass clazz, jlong image_handle) {
    hardware_buffer_image_t *state;

    if (!image_handle)
        return true;

    state = (hardware_buffer_image_t *) (intptr_t) image_handle;
    return release_hardware_buffer_image(state, false);
}

JNIEXPORT jboolean JNICALL
Java_com_winfusion_core_wayland_PixmanBufferRenderer_nativeHardwareBufferImageIsEglImage(
        JNIEnv *env, jclass clazz, jlong image_handle) {
    hardware_buffer_image_t *state;

    if (!image_handle)
        return false;
    state = (hardware_buffer_image_t *) (intptr_t) image_handle;
    return state->egl_image;
}

JNIEXPORT jboolean JNICALL
Java_com_winfusion_core_wayland_PixmanBufferRenderer_nativeUpdateHardwareBuffer(
        JNIEnv *env, jclass clazz, jobject hardware_buffer, jint texture) {
    AHardwareBuffer *buffer;

    if (!hardware_buffer || texture <= 0)
        return false;
    buffer = AHardwareBuffer_fromHardwareBuffer(env, hardware_buffer);
    if (!buffer)
        return false;
    return upload_hardware_buffer(buffer, (GLuint) texture, false);
}

JNIEXPORT void JNICALL
Java_com_winfusion_core_wayland_PixmanBufferRenderer_nativeDiscardHardwareBufferImage(
        JNIEnv *env, jclass clazz, jlong image_handle) {
    hardware_buffer_image_t *state;

    if (!image_handle)
        return;

    state = (hardware_buffer_image_t *) (intptr_t) image_handle;
    release_hardware_buffer_image(state, true);
}

JNIEXPORT jint JNICALL
Java_com_winfusion_core_wayland_PixmanBufferRenderer_nativeCreateReleaseFence(
        JNIEnv *env, jclass clazz) {
    return create_consumer_release_fence();
}

/* winfusion: 向 SurfaceFlinger 声明这路输出的帧率需求。
 *
 * 不声明的话，SF 把这个 layer 当「按需合成」：应用一安静就不再为它排
 * vsync，挂着的 ASurfaceTransaction onComplete 回调要等到下一次任意的
 * 屏幕提交才投递。而 onComplete 是 AHB 槽位释放的唯一来源——回调一悬，
 * backend 的槽全卡在 CONSUMER_BUSY，合成一轮轮往后推，客户端的 present
 * 反馈拖到几百 ms 到秒级，画面看着就慢半拍（加槽无效：缺的不是容量，
 * 是回调本身不来）。声明需求后 SF 按显示节拍持续合成，释放按帧回流。
 *
 * ANativeWindow_setFrameRate 是 API 30 起的符号，这里 dlsym 取用，
 * 老设备静默跳过。60Hz 是下限够用的保守值：它只决定 SF 的排程节拍，
 * weston 自己的合成仍按 backend refresh 配置走。 */
static void hint_output_frame_rate(ANativeWindow *window)
{
    static bool resolved;
    static int (*set_frame_rate)(ANativeWindow *, float, uint8_t);
    int ret;

    if (!resolved) {
        resolved = true;
        set_frame_rate = (int (*)(ANativeWindow *, float, uint8_t))
                dlsym(RTLD_DEFAULT, "ANativeWindow_setFrameRate");
        if (!set_frame_rate)
            LOGD(TAG, "ANativeWindow_setFrameRate unavailable (pre-API 30), "
                      "no frame rate hint will be stated");
    }
    if (!set_frame_rate)
        return;

    ret = set_frame_rate(window, 60.0f, 0);
    LOGD(TAG, "frame rate hint on output window: ret=%d", ret);
}

JNIEXPORT void JNICALL
Java_com_winfusion_core_wayland_Weston_enableOutput(JNIEnv *env, jobject thiz, jlong handle,
                                                    jobject surface, jlong generation) {
    weston_handle_t *weston_handle = get_handle(env, handle);
    ANativeWindow *window;

    assert(weston_handle);

    if (!surface) {
        queue_output_request(weston_handle, OUTPUT_REQUEST_DISABLE, NULL,
                             (uint64_t) generation);
        return;
    }

    window = ANativeWindow_fromSurface(env, surface);
    if (!window) {
        ThrowWaylandRuntimeException("Failed to get native window from surface.");
        return;
    }
    hint_output_frame_rate(window);

    if (!queue_output_request(weston_handle, OUTPUT_REQUEST_ENABLE, window,
                              (uint64_t) generation))
        ThrowWaylandRuntimeException("Failed to queue output enable request.");
}

JNIEXPORT void JNICALL
Java_com_winfusion_core_wayland_Weston_disableOutput(JNIEnv *env, jobject thiz, jlong handle,
                                                     jlong generation) {
    weston_handle_t *weston_handle = get_handle(env, handle);

    assert(weston_handle);

    if (!queue_output_request(weston_handle, OUTPUT_REQUEST_DISABLE, NULL,
                              (uint64_t) generation))
        ThrowWaylandRuntimeException("Failed to queue output disable request.");
}

JNIEXPORT void JNICALL
Java_com_winfusion_core_wayland_Weston_onPixmanRenderFinished(JNIEnv *env, jobject thiz, jlong handle) {
    weston_handle_t *weston_handle = get_handle(env, handle);

    assert(weston_handle);

    sem_post(&weston_handle->pixman_updated_sem);
}

JNIEXPORT void JNICALL
Java_com_winfusion_core_wayland_Weston_onHardwareBufferRenderFinished(
        JNIEnv *env, jobject thiz, jlong handle, jint buffer_id,
        jlong frame_id, jint fence_fd) {
    weston_handle_t *weston_handle = get_handle(env, handle);

    if (!weston_handle) {
        if (fence_fd >= 0)
            close(fence_fd);
        return;
    }

    queue_output_release(weston_handle, (uint32_t) buffer_id,
                         (uint64_t) frame_id, fence_fd);
}

JNIEXPORT void JNICALL
Java_com_winfusion_core_wayland_Weston_closeReleaseFence(
        JNIEnv *env, jclass clazz, jint fence_fd) {
    if (fence_fd >= 0)
        close(fence_fd);
}
