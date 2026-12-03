#ifndef WINFUSION_WESTON_CLIPBOARD_H
#define WINFUSION_WESTON_CLIPBOARD_H

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

struct weston_compositor;
struct winfusion_clipboard_backend;

/* 宿主回调。与 text-input 同一套做法：合成器跑在本进程里，服务端内部直接留函数指针，
 * 不需要安卓侧再当一个 wayland 客户端。
 *
 * text_copied：容器里的程序往剪贴板写了纯文本。text 是 UTF-8、不带结尾 NUL，
 * 生命周期只在本次回调内有效，宿主要用就自己复制一份。
 *
 * 只报文本：wine 那张格式表里对应文本的 MIME 就只有 text/plain;charset=utf-8 一项
 * （映射到 CF_UNICODETEXT），图片/富文本这类先不碰。 */
struct winfusion_clipboard_backend_host {
    void *data;
    void (*text_copied)(void *data, const char *text, size_t length);
};

struct winfusion_clipboard_backend *winfusion_clipboard_backend_create(
        struct weston_compositor *compositor);
void winfusion_clipboard_backend_destroy(struct winfusion_clipboard_backend *backend);
void winfusion_clipboard_backend_set_host(struct winfusion_clipboard_backend *backend,
        const struct winfusion_clipboard_backend_host *host);

/* 宿主把安卓剪贴板的文本推进来，容器里的程序就能粘。
 * 传 NULL 或 length 为 0 表示清空。length 是 UTF-8 字节数。
 * 返回 false 表示内容超限被拒（见实现里的上限）。 */
bool winfusion_clipboard_set_text(struct winfusion_clipboard_backend *backend,
        const char *text, size_t length);

#endif /* WINFUSION_WESTON_CLIPBOARD_H */
