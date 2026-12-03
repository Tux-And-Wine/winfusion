#ifndef WINFUSION_WESTON_H
#define WINFUSION_WESTON_H

#include <limits.h>
#include <stdbool.h>
#include <stdint.h>
#include <stdatomic.h>
#include <pixman.h>
#include <semaphore.h>
#include <pthread.h>
#include <android/native_window.h>
#include <android/surface_control.h>
#include <libweston/backend-winfusion.h>
#include <wayland/weston-clipboard.h>
#include <wayland/weston-text-input.h>
#include <common/ring_buffer.h>

#define XKB_STR_MAX 32
#define CURSOR_STR_MAX 64
#define WaylandExceptionClassName "com/winfusion/core/wayland/exception/WaylandException"
#define WaylandRuntimeExceptionClassName "com/winfusion/core/wayland/exception/WaylandRuntimeException"
#define WestonNotifyPixmanBufferUpdateMethodName "JNINotifyHardwareBufferUpdate"
#define WestonNotifyPixmanBufferUpdateMethodSign "(Landroid/hardware/HardwareBuffer;II)V"
#define WestonNotifyHardwareBufferUpdateAsyncMethodName "JNINotifyHardwareBufferUpdateAsync"
#define WestonNotifyHardwareBufferUpdateAsyncMethodSign "(Landroid/hardware/HardwareBuffer;IIIJ)V"
#define WestonNotifyOutputStateMethodName "JNINotifyOutputState"
#define WestonNotifyOutputStateMethodSign "(JZZ)V"
#define WestonNotifyTextInputStateMethodName "JNINotifyTextInputState"
#define WestonNotifyTextInputStateMethodSign "(ZIIII)V"
#define WestonNotifyClipboardTextMethodName "JNINotifyClipboardText"
#define WestonNotifyClipboardTextMethodSign "([B)V"
#define INPUT_EVENT_QUEUE_SIZE 4096
#define OUTPUT_RELEASE_QUEUE_SIZE 16

typedef struct {
    uint32_t buffer_id;
    uint64_t frame_id;
    int fence_fd;
} output_release_t;

typedef enum {
    WINFUSION_EVENT_TOUCH,
    WINFUSION_EVENT_KEYBOARD,
    WINFUSION_EVENT_POINTER,
    WINFUSION_EVENT_BUTTON,
    WINFUSION_EVENT_AXIS,
    WINFUSION_EVENT_TEXT,
    WINFUSION_EVENT_CLIPBOARD
} input_event_type;

typedef struct {
    input_event_type type;
    union {
        struct {
            int touch_id;
            int touch_type;
            float x;
            float y;
        } touch;
        struct {
            int key;
            int key_state;
        } keyboard;
        struct {
            int pointer_type;
            float x;
            float y;
        } pointer;
        struct {
            int button;
            int button_state;
        } button;
        struct {
            int axis_type;
            float value;
            bool has_discrete;
            int discrete;
        } axis;
        struct {
            char *preedit;
            int cursor_begin;
            int cursor_end;
            char *commit;
        } text;
        struct {
            /* UTF-8，不带结尾 NUL；length 为 0 表示清空剪贴板 */
            char *text;
            int length;
        } clipboard;
    } data;
} input_event_t;

typedef enum {
    OUTPUT_REQUEST_NONE,
    OUTPUT_REQUEST_ENABLE,
    OUTPUT_REQUEST_DISABLE
} output_request_type;

typedef struct {

    int renderer_type;
    int renderer_refresh_rate;

    char socket_path[PATH_MAX];
    char xkb_config_root_path[PATH_MAX];
    char xdg_runtime_path[PATH_MAX];

    char xkb_rule[XKB_STR_MAX];
    char xkb_model[XKB_STR_MAX];
    char xkb_layout[XKB_STR_MAX];

    /* 合成器画标准光标时用的主题与尺寸，最终以 XCURSOR_THEME / XCURSOR_SIZE
     * 交给 libweston。空串表示不设，让 xcursor 用内置的 default / 32。 */
    char cursor_theme[CURSOR_STR_MAX];
    char cursor_size[XKB_STR_MAX];

    /* 剪贴板共享开关的否定形式：zalloc 出来的 handle 里 0 就是「共享开着」，
     * 与加这个开关之前的行为一致，只有 Java 侧明确关掉才会变成 1。 */
    int clipboard_share_disabled;

    /* 是否把合成器日志另存一份到文件（weston_logs.txt）。
     *
     * 用否定语义：handle 是 zalloc 出来的，0 就是「照常写」，与加上这个开关之前
     * 的行为一致；只有 Java 侧明确关掉才会变成 1。 */
    int log_file_disabled;

    int screen_width;
    int screen_height;
} weston_config_t;

typedef struct {

    struct weston_winfusion_backend_api backend_api;
    weston_config_t weston_config;

    struct weston_compositor *compositor;
    struct weston_output *output;
    struct weston_log_context *log_context;
    struct winfusion_text_backend *text_backend;
    struct winfusion_clipboard_backend *clipboard_backend;
    struct wl_event_source *signals[3];

    atomic_bool display_running;

    JavaVM *java_vm;
    JNIEnv *weston_thread;
    jobject weston_object;
    jmethodID pixman_updated_method_id;
    jmethodID buffer_updated_async_method_id;
    jmethodID output_state_method_id;
    jmethodID text_input_state_method_id;
    jmethodID clipboard_text_method_id;
    struct winfusion_text_backend_host text_input_host;
    struct winfusion_clipboard_backend_host clipboard_host;
    sem_t pixman_updated_sem;
    bool pixman_updated_sem_initialized;

    int output_event_fd;
    struct wl_event_source *output_event_source;
    pthread_mutex_t output_event_mutex;
    bool output_events_accepting;
    output_request_type pending_output_request;
    bool pending_output_force_disable;
    uint64_t pending_output_generation;
    ANativeWindow *pending_output_window;
    ASurfaceControl *ahb_surface_control;
    pthread_mutex_t surface_control_mutex;
    pthread_cond_t surface_control_cond;
    unsigned int surface_control_callbacks;
    bool surface_control_destroying;
    bool surface_control_has_buffer;
    uint32_t surface_control_buffer_id;
    uint64_t surface_control_frame_id;
    uint64_t output_generation;
    ring_buffer_t output_release_rb;
    output_release_t output_release_buffer[OUTPUT_RELEASE_QUEUE_SIZE];
    uint32_t output_release_overflows;

    int input_event_fd;
    struct wl_event_source *input_event_source;
    pthread_mutex_t input_event_mutex;
    bool input_events_accepting;
    ring_buffer_t input_rb;
    input_event_t input_buffer[INPUT_EVENT_QUEUE_SIZE];
} weston_handle_t;

int input_event_handler(int fd, uint32_t mask, void *data);
void discard_pending_input_events(weston_handle_t *handle);

#endif //WINFUSION_WESTON_H
