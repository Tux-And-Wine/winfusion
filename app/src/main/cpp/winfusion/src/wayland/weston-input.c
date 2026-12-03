#include <jni.h>
#include <errno.h>
#include <stdbool.h>
#include <wayland/weston.h>
#include <wayland/weston-text-input.h>
#include <sys/eventfd.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>

#include <common/log.h>

#define TAG "WinfusionWestonInput"

/* Counts events the compositor's queue refused, so that a client that has
 * stopped draining it is visible in the log instead of being reported as a
 * dead mouse. Only ever read to decide whether this one is worth printing, so
 * it is advanced outside the input lock and a lost increment costs nothing. */
static unsigned int dropped_input_events;

static inline weston_handle_t *get_weston_handle(jlong);
static inline void push_input_event(weston_handle_t *handle, input_event_t *event);
static char *copy_utf8(JNIEnv *env, jbyteArray bytes);

/* 安卓侧把剪贴板文本推进容器。
 *
 * 这里**不能**直接调 winfusion_clipboard_set_text：JNI 跑在主线程，而合成器的事件循环
 * 在它自己那条线程上，libwayland 不是线程安全的。走 input ring buffer 让合成循环自己
 * 执行，与按键、指针、文本输入同一条规矩。 */
JNIEXPORT void JNICALL
Java_com_winfusion_core_wayland_Weston_nativeSetClipboardText(JNIEnv *env, jobject thiz,
                                                              jlong handle,
                                                              jbyteArray bytes) {
    weston_handle_t *weston_handle = get_weston_handle(handle);
    input_event_t event = {
        .type = WINFUSION_EVENT_CLIPBOARD,
        .data.clipboard = { .text = NULL, .length = 0 }
    };
    jsize length;
    const jbyte *data;

    (void) thiz;
    assert(weston_handle);
    if (bytes) {
        length = (*env)->GetArrayLength(env, bytes);
        if (length > 0) {
            data = (*env)->GetByteArrayElements(env, bytes, NULL);
            if (!data)
                return;
            if (!(event.data.clipboard.text = malloc((size_t) length))) {
                (*env)->ReleaseByteArrayElements(env, bytes, (jbyte *) data, JNI_ABORT);
                return;
            }
            memcpy(event.data.clipboard.text, data, (size_t) length);
            event.data.clipboard.length = length;
            (*env)->ReleaseByteArrayElements(env, bytes, (jbyte *) data, JNI_ABORT);
        }
    }
    push_input_event(weston_handle, &event);
}

JNIEXPORT void JNICALL
Java_com_winfusion_core_wayland_WestonInput_performTouch(JNIEnv *env, jobject thiz, jlong handle,
                                                         jint touch_id, jint touch_type, jfloat x,
                                                         jfloat y) {

    weston_handle_t *weston_handle = get_weston_handle(handle);
    assert(weston_handle);

    input_event_t event = {
        .type = WINFUSION_EVENT_TOUCH,
        .data.touch = {
                .touch_id = touch_id,
                .touch_type = touch_type,
                .x = x,
                .y = y
        }
    };
    push_input_event(weston_handle, &event);
}

JNIEXPORT void JNICALL
Java_com_winfusion_core_wayland_WestonInput_performKey(JNIEnv *env, jobject thiz, jlong handle,
                                                       jint key, jint key_state) {

    weston_handle_t *weston_handle = get_weston_handle(handle);
    assert(weston_handle);

    input_event_t event = {
        .type = WINFUSION_EVENT_KEYBOARD,
        .data.keyboard = {
                .key = key,
                .key_state = key_state
        }
    };
    push_input_event(weston_handle, &event);
}

JNIEXPORT void JNICALL
Java_com_winfusion_core_wayland_WestonInput_performPointer(JNIEnv *env, jobject thiz, jlong handle,
                                                           jint pointer_type, jfloat x, jfloat y) {

    weston_handle_t *weston_handle = get_weston_handle(handle);
    assert(weston_handle);

    input_event_t event = {
        .type = WINFUSION_EVENT_POINTER,
        .data.pointer = {
                .pointer_type = pointer_type,
                .x = x,
                .y = y
        }
    };
    push_input_event(weston_handle, &event);
}

JNIEXPORT void JNICALL
Java_com_winfusion_core_wayland_WestonInput_performButton(JNIEnv *env, jobject thiz, jlong handle,
                                                          jint button, jint button_state) {

    weston_handle_t *weston_handle = get_weston_handle(handle);
    assert(weston_handle);

    input_event_t event = {
        .type = WINFUSION_EVENT_BUTTON,
        .data.button = {
                .button = button,
                .button_state = button_state
        }
    };
    push_input_event(weston_handle, &event);
}

JNIEXPORT void JNICALL
Java_com_winfusion_core_wayland_WestonInput_performAxis(JNIEnv *env, jobject thiz, jlong handle,
                                                        jint axis_type, jfloat value,
                                                        jboolean has_discrete, jint discrete) {

    weston_handle_t *weston_handle = get_weston_handle(handle);
    assert(weston_handle);

    input_event_t event = {
        .type = WINFUSION_EVENT_AXIS,
        .data.axis = {
                .axis_type = axis_type,
                .value = value,
                .has_discrete = has_discrete,
                .discrete = discrete
        }
    };
    push_input_event(weston_handle, &event);
}

JNIEXPORT void JNICALL
Java_com_winfusion_core_wayland_WestonInput_updateText(JNIEnv *env, jobject thiz, jlong handle,
                                                       jbyteArray preedit_bytes,
                                                       jint cursor_begin, jint cursor_end,
                                                       jbyteArray commit_bytes) {
    weston_handle_t *weston_handle = get_weston_handle(handle);
    input_event_t event = {
        .type = WINFUSION_EVENT_TEXT,
        .data.text = {
            .cursor_begin = cursor_begin,
            .cursor_end = cursor_end
        }
    };

    (void) thiz;
    assert(weston_handle);
    if (preedit_bytes && !(event.data.text.preedit = copy_utf8(env, preedit_bytes)))
        return;
    if (commit_bytes && !(event.data.text.commit = copy_utf8(env, commit_bytes))) {
        free(event.data.text.preedit);
        return;
    }
    push_input_event(weston_handle, &event);
}

static char *copy_utf8(JNIEnv *env, jbyteArray bytes) {
    jsize length = (*env)->GetArrayLength(env, bytes);
    char *copy = malloc((size_t) length + 1);

    if (!copy)
        return NULL;
    (*env)->GetByteArrayRegion(env, bytes, 0, length, (jbyte *) copy);
    if ((*env)->ExceptionCheck(env)) {
        free(copy);
        return NULL;
    }
    copy[length] = '\0';
    return copy;
}

static inline weston_handle_t *get_weston_handle(jlong handle) {
    return (weston_handle_t *) handle;
}

int input_event_handler(int fd, uint32_t mask, void *data) {
    weston_handle_t *weston_handle = (weston_handle_t *) data;
    uint64_t val;
    ssize_t s = read(fd, &val, sizeof(val));
    input_event_t event;
    struct weston_winfusion_backend_api *api = &weston_handle->backend_api;
    ring_buffer_t *rb = &weston_handle->input_rb;

    if (s != sizeof(val))
        return 1;

    while (rb_Pop(rb, &event)) {
        switch (event.type) {
            case WINFUSION_EVENT_TOUCH:
                assert(api->input_touch);
                api->input_touch(api->backend, event.data.touch.touch_id,
                                 event.data.touch.touch_type, event.data.touch.x,
                                 event.data.touch.y);
                break;
            case WINFUSION_EVENT_KEYBOARD:
                assert(api->input_keyboard);
                api->input_keyboard(api->backend, event.data.keyboard.key,
                                    event.data.keyboard.key_state);
                break;
            case WINFUSION_EVENT_POINTER:
                assert(api->input_pointer);
                api->input_pointer(api->backend, event.data.pointer.pointer_type,
                                   event.data.pointer.x, event.data.pointer.y);
                break;
            case WINFUSION_EVENT_BUTTON:
                assert(api->input_button);
                api->input_button(api->backend, event.data.button.button,
                                  event.data.button.button_state);
                break;
            case WINFUSION_EVENT_AXIS:
                assert(api->input_axis);
                api->input_axis(api->backend, event.data.axis.axis_type,
                                event.data.axis.value, event.data.axis.has_discrete,
                                event.data.axis.discrete);
                break;
            case WINFUSION_EVENT_TEXT:
                winfusion_text_backend_update(weston_handle->text_backend,
                        event.data.text.preedit, event.data.text.cursor_begin,
                        event.data.text.cursor_end, event.data.text.commit);
                free(event.data.text.preedit);
                free(event.data.text.commit);
                break;
            case WINFUSION_EVENT_CLIPBOARD:
                winfusion_clipboard_set_text(weston_handle->clipboard_backend,
                        event.data.clipboard.text,
                        (size_t) event.data.clipboard.length);
                free(event.data.clipboard.text);
                break;
            default:
                assert(0 && "Got an unsupported input event type.");
        }
    }

    return 1;
}

static inline void push_input_event(weston_handle_t *handle, input_event_t *event) {
    bool accepting;

    pthread_mutex_lock(&handle->input_event_mutex);
    accepting = handle->input_events_accepting;
    if (!accepting || !rb_Push(&handle->input_rb, event)) {
        pthread_mutex_unlock(&handle->input_event_mutex);
        if (event->type == WINFUSION_EVENT_TEXT) {
            free(event->data.text.preedit);
            free(event->data.text.commit);
        }
        if (event->type == WINFUSION_EVENT_CLIPBOARD)
            free(event->data.clipboard.text);
        /* A dropped event leaves no trace, and it is the difference between
         * "the app never sent it" and "the compositor never took it": a main
         * loop that has stopped draining the queue takes the input away with
         * it, and the report that comes back is "the mouse does nothing at
         * all". One line per 256 drops says how long it has been going on
         * without drowning the log. */
        if ((dropped_input_events++ & 0xff) == 0)
            LOGW(TAG, "input event dropped (%s, queue %d): %u dropped so far",
                 accepting ? "queue full" : "not accepting",
                 INPUT_EVENT_QUEUE_SIZE, dropped_input_events);
        return;
    }
    pthread_mutex_unlock(&handle->input_event_mutex);

    static const uint64_t val = 1;
    ssize_t result;

    do {
        result = write(handle->input_event_fd, &val, sizeof(val));
    } while (result < 0 && errno == EINTR);
}

void discard_pending_input_events(weston_handle_t *handle) {
    input_event_t event;

    pthread_mutex_lock(&handle->input_event_mutex);
    while (rb_Pop(&handle->input_rb, &event)) {
        if (event.type == WINFUSION_EVENT_TEXT) {
            free(event.data.text.preedit);
            free(event.data.text.commit);
        }
        if (event.type == WINFUSION_EVENT_CLIPBOARD)
            free(event.data.clipboard.text);
    }
    pthread_mutex_unlock(&handle->input_event_mutex);
}
