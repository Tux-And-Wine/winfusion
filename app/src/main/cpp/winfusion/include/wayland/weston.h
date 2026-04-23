#ifndef WINFUSION_WESTON_H
#define WINFUSION_WESTON_H

#include <limits.h>
#include <stdbool.h>
#include <pixman.h>
#include <semaphore.h>
#include <pthread.h>
#include <libweston/backend-winfusion.h>

#define XKB_STR_MAX 32
#define WaylandExceptionClassName "com/winfusion/core/wayland/exception/WaylandException"
#define WaylandRuntimeExceptionClassName "com/winfusion/core/wayland/exception/WaylandRuntimeException"
#define WestonNotifyPixmanBufferUpdateMethodName "JNINotifyPixmanBufferUpdate"
#define WestonNotifyPixmanBufferUpdateMethodSign "(Ljava/nio/ByteBuffer;II)V"
#define INPUT_EVENT_QUEUE_SIZE 256

enum winfusion_input_event_type {
    WINFUSION_EVENT_TOUCH,
    WINFUSION_EVENT_KEYBOARD,
    WINFUSION_EVENT_POINTER,
    WINFUSION_EVENT_BUTTON,
    WINFUSION_EVENT_AXIS
};

struct winfusion_input_event {
    enum winfusion_input_event_type type;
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
    } data;
};

typedef struct winfusion_input_queue_s {
    struct winfusion_input_event events[INPUT_EVENT_QUEUE_SIZE];
    int head;
    int tail;
    pthread_mutex_t mutex;
} winfusion_input_queue;

typedef struct WestonConfig_s {

    int rendererType;
    int rendererRefreshRate;

    char socketPath[PATH_MAX];
    char xkbConfigRootPath[PATH_MAX];
    char xdgRuntimePath[PATH_MAX];

    char xkbRule[XKB_STR_MAX];
    char xkbModel[XKB_STR_MAX];
    char xkbLayout[XKB_STR_MAX];

    int screenWidth;
    int screenHeight;
} WestonConfig;

typedef struct WestonHandle_s {

    struct weston_winfusion_backend_api backendApi;
    WestonConfig westonConfig;

    struct weston_compositor *compositor;
    struct weston_output *output;
    struct weston_log_context *logCtx;
    struct wl_event_source *signals[3];

    bool displayRunning;

    JavaVM *java_vm;
    jobject westonObject;
    jmethodID notifyPixmanBufferUpdateMethodId;

    sem_t pixmanBufferCanWrite;

    int input_event_fd;
    struct wl_event_source *input_event_source;
    winfusion_input_queue input_queue;
} WestonHandle;

#endif //WINFUSION_WESTON_H
