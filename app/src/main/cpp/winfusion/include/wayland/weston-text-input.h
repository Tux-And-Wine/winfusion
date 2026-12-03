#ifndef WINFUSION_WESTON_TEXT_INPUT_H
#define WINFUSION_WESTON_TEXT_INPUT_H

#include <stdbool.h>
#include <stdint.h>

struct weston_compositor;
struct winfusion_text_backend;

/* 宿主回调。合成器跑在本进程里，所以这里不需要 wayland 客户端，
 * 直接留一个函数指针表给 weston.c 挂上。
 *
 * state_changed：当前 seat 上「谁在收文本输入」这件事变了。两个东西一起报，
 * 因为宿主真正要判断的是「输入法该不该弹」，而那需要两个条件都齐：
 *
 *   focused  客户端把 zwp_text_input_v3 置成了 enable。注意 wine 是「窗口拿到
 *            键盘焦点就 enable」，所以单看这一项只能说明这个窗口*能*收字。
 *   x/y/width/height
 *            客户端最后报上来的光标矩形（zwp_text_input_v3.set_cursor_rectangle），
 *            坐标是那个 surface 自己的像素。非零才说明光标真的落在一个可编辑位置里
 *            ——EDIT 控件拿到光标时会 ShowCaret / ImmSetCompositionWindow，
 *            wine 会把子窗口升到 GA_ROOT 再发这个请求，所以门是过得去的。
 *            enable 时客户端通常先发一个 0,0,0,0，那是占位，不算光标。
 *
 * 宿主据此决定弹不弹输入法：有光标才弹，失焦才收，「聚焦但没光标」什么都不做。 */
struct winfusion_text_backend_host {
    void *data;
    void (*state_changed)(void *data, bool focused, int32_t x, int32_t y,
                          int32_t width, int32_t height);
};

struct winfusion_text_backend *winfusion_text_backend_create(
        struct weston_compositor *compositor);
void winfusion_text_backend_destroy(struct winfusion_text_backend *backend);
void winfusion_text_backend_set_host(struct winfusion_text_backend *backend,
        const struct winfusion_text_backend_host *host);
void winfusion_text_backend_update(struct winfusion_text_backend *backend,
        const char *preedit, int32_t cursor_begin, int32_t cursor_end,
        const char *commit);

#endif
