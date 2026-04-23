#include <jni.h>
#include <wayland/weston.h>
#include <sys/eventfd.h>
#include <unistd.h>

static inline WestonHandle * getWestonHandle(jlong);
static void push_input_event(WestonHandle *handle, struct winfusion_input_event *event);

JNIEXPORT void JNICALL
Java_com_winfusion_core_wayland_WestonInput_performTouch(JNIEnv *env, jobject thiz, jlong handle,
                                                         jint touch_id, jint touch_type, jfloat x,
                                                         jfloat y) {

    WestonHandle *westonHandle = getWestonHandle(handle);
    if (!westonHandle) return;

    struct winfusion_input_event event = {
        .type = WINFUSION_EVENT_TOUCH,
        .data.touch = { .touch_id = touch_id, .touch_type = touch_type, .x = x, .y = y }
    };
    push_input_event(westonHandle, &event);
}

JNIEXPORT void JNICALL
Java_com_winfusion_core_wayland_WestonInput_performKey(JNIEnv *env, jobject thiz, jlong handle,
                                                       jint key, jint key_state) {

    WestonHandle *westonHandle = getWestonHandle(handle);
    if (!westonHandle) return;

    struct winfusion_input_event event = {
        .type = WINFUSION_EVENT_KEYBOARD,
        .data.keyboard = { .key = key, .key_state = key_state }
    };
    push_input_event(westonHandle, &event);
}

JNIEXPORT void JNICALL
Java_com_winfusion_core_wayland_WestonInput_performPointer(JNIEnv *env, jobject thiz, jlong handle,
                                                           jint pointer_type, jfloat x, jfloat y) {

    WestonHandle *westonHandle = getWestonHandle(handle);
    if (!westonHandle) return;

    struct winfusion_input_event event = {
        .type = WINFUSION_EVENT_POINTER,
        .data.pointer = { .pointer_type = pointer_type, .x = x, .y = y }
    };
    push_input_event(westonHandle, &event);
}

JNIEXPORT void JNICALL
Java_com_winfusion_core_wayland_WestonInput_performButton(JNIEnv *env, jobject thiz, jlong handle,
                                                          jint button, jint button_state) {

    WestonHandle *westonHandle = getWestonHandle(handle);
    if (!westonHandle) return;

    struct winfusion_input_event event = {
        .type = WINFUSION_EVENT_BUTTON,
        .data.button = { .button = button, .button_state = button_state }
    };
    push_input_event(westonHandle, &event);
}

JNIEXPORT void JNICALL
Java_com_winfusion_core_wayland_WestonInput_performAxis(JNIEnv *env, jobject thiz, jlong handle,
                                                        jint axis_type, jfloat value,
                                                        jboolean has_discrete, jint discrete) {

    WestonHandle *westonHandle = getWestonHandle(handle);
    if (!westonHandle) return;

    struct winfusion_input_event event = {
        .type = WINFUSION_EVENT_AXIS,
        .data.axis = { .axis_type = axis_type, .value = value, .has_discrete = has_discrete, .discrete = discrete }
    };
    push_input_event(westonHandle, &event);
}

static inline WestonHandle * getWestonHandle(jlong handle) {
    return (WestonHandle *) handle;
}

static void push_input_event(WestonHandle *handle, struct winfusion_input_event *event) {
    winfusion_input_queue *q = &handle->input_queue;
    pthread_mutex_lock(&q->mutex);

    int next_head = (q->head + 1) % INPUT_EVENT_QUEUE_SIZE;
    if (next_head != q->tail) {
        q->events[q->head] = *event;
        q->head = next_head;
    }

    pthread_mutex_unlock(&q->mutex);

    uint64_t val = 1;
    write(handle->input_event_fd, &val, sizeof(val));
}
