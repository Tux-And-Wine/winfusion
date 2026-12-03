#include <wayland/weston-text-input.h>

#include <libweston/libweston.h>
#include <text-input-unstable-v3-server-protocol.h>
#include <wayland-server-core.h>

#include <stdbool.h>
#include <stdint.h>
#include <stdlib.h>

struct winfusion_text_input {
    struct wl_resource *resource;
    struct wl_list link;
    struct winfusion_text_backend *backend;
    struct weston_surface *entered_surface;
    uint32_t commit_count;
    bool pending_enabled;
    bool enabled;
    /* 客户端最后一次报上来的光标矩形，surface 自己的像素。 */
    int32_t cursor_x;
    int32_t cursor_y;
    int32_t cursor_width;
    int32_t cursor_height;
};

struct winfusion_text_backend {
    struct weston_compositor *compositor;
    struct weston_seat *seat;
    struct weston_surface *focused_surface;
    struct winfusion_text_input *active;
    struct wl_global *global;
    struct wl_list inputs;
    struct wl_listener keyboard_focus_listener;
    const struct winfusion_text_backend_host *host;
    /* 上一次报给宿主的状态。只在真的变了时才回调，避免每次焦点抖动都去动输入法。 */
    bool host_focused;
    int32_t host_x;
    int32_t host_y;
    int32_t host_width;
    int32_t host_height;
};

/* 「现在有没有窗口在收文本」= 有一个已 enter 且已 enable 的活动输入，
 * 连带把它报过的光标矩形一起交出去（没 enable 就报全 0，表示没有光标）。
 * enable 与矩形都是客户端在 commit 里结算的，所以本函数在它们之后调。 */
static void sync_host(struct winfusion_text_backend *backend) {
    struct winfusion_text_input *input;
    bool focused;
    int32_t x, y, width, height;

    if (!backend)
        return;
    input = backend->active;
    focused = input && input->enabled;
    x = focused ? input->cursor_x : 0;
    y = focused ? input->cursor_y : 0;
    width = focused ? input->cursor_width : 0;
    height = focused ? input->cursor_height : 0;

    if (focused == backend->host_focused && x == backend->host_x &&
        y == backend->host_y && width == backend->host_width &&
        height == backend->host_height)
        return;
    backend->host_focused = focused;
    backend->host_x = x;
    backend->host_y = y;
    backend->host_width = width;
    backend->host_height = height;
    if (backend->host && backend->host->state_changed)
        backend->host->state_changed(backend->host->data, focused, x, y, width, height);
}

static void sync_focus(struct winfusion_text_backend *backend,
                       struct weston_surface *surface) {
    struct winfusion_text_input *input;

    if (backend->focused_surface == surface)
        return;

    wl_list_for_each(input, &backend->inputs, link) {
        if (!input->entered_surface)
            continue;
        zwp_text_input_v3_send_leave(input->resource,
                                     input->entered_surface->resource);
        input->entered_surface = NULL;
        input->enabled = false;
        input->pending_enabled = false;
        /* 光标矩形跟着 leave 作废：下一个窗口不一定会再发，留着旧值会误弹输入法 */
        input->cursor_x = 0;
        input->cursor_y = 0;
        input->cursor_width = 0;
        input->cursor_height = 0;
    }
    backend->active = NULL;
    backend->focused_surface = surface;
    /* 换窗口就是要重新走一遍 leave/enter/enable，先按「没人收输入」报出去。
     * 客户端随后自己 commit，sync_host 会在结算成 true 时再报一次。 */
    sync_host(backend);

    if (!surface || !surface->resource)
        return;

    wl_list_for_each(input, &backend->inputs, link) {
        if (wl_resource_get_client(input->resource) !=
            wl_resource_get_client(surface->resource))
            continue;
        input->entered_surface = surface;
        zwp_text_input_v3_send_enter(input->resource, surface->resource);
    }
}

static void handle_keyboard_focus(struct wl_listener *listener, void *data) {
    struct winfusion_text_backend *backend =
            wl_container_of(listener, backend, keyboard_focus_listener);
    struct weston_keyboard *keyboard = data;

    sync_focus(backend, keyboard->focus);
}

static void text_input_destroy(struct wl_client *client,
                               struct wl_resource *resource) {
    (void) client;
    wl_resource_destroy(resource);
}

static void text_input_enable(struct wl_client *client,
                              struct wl_resource *resource) {
    struct winfusion_text_input *input = wl_resource_get_user_data(resource);

    (void) client;
    if (input && input->entered_surface)
        input->pending_enabled = true;
}

static void text_input_disable(struct wl_client *client,
                               struct wl_resource *resource) {
    struct winfusion_text_input *input = wl_resource_get_user_data(resource);

    (void) client;
    if (input)
        input->pending_enabled = false;
}

static void text_input_set_surrounding_text(struct wl_client *client,
                                            struct wl_resource *resource,
                                            const char *text,
                                            int32_t cursor,
                                            int32_t anchor) {
    (void) client;
    (void) resource;
    (void) text;
    (void) cursor;
    (void) anchor;
}

static void text_input_set_text_change_cause(struct wl_client *client,
                                             struct wl_resource *resource,
                                             uint32_t cause) {
    (void) client;
    (void) resource;
    (void) cause;
}

static void text_input_set_content_type(struct wl_client *client,
                                        struct wl_resource *resource,
                                        uint32_t hint,
                                        uint32_t purpose) {
    (void) client;
    (void) resource;
    (void) hint;
    (void) purpose;
}

static void text_input_set_cursor_rectangle(struct wl_client *client,
                                            struct wl_resource *resource,
                                            int32_t x, int32_t y,
                                            int32_t width, int32_t height) {
    struct winfusion_text_input *input = wl_resource_get_user_data(resource);

    (void) client;
    if (!input)
        return;
    input->cursor_x = x;
    input->cursor_y = y;
    input->cursor_width = width;
    input->cursor_height = height;
    /* 光标落进输入框就是这个请求（EDIT 拿到光标时 wine 会 ShowCaret /
     * ImmSetCompositionWindow，并把子窗口升到 GA_ROOT 过掉那道 focused_hwnd 门）。
     * 宿主靠它区分「这个窗口能收字」和「光标真的在输入框里」。 */
    sync_host(input->backend);
}

static void text_input_commit(struct wl_client *client,
                              struct wl_resource *resource) {
    struct winfusion_text_input *input = wl_resource_get_user_data(resource);
    struct winfusion_text_backend *backend;

    (void) client;
    if (!input)
        return;

    input->commit_count++;
    backend = input->backend;
    if (!backend)
        return;
    if (!input->entered_surface ||
        input->entered_surface != backend->focused_surface) {
        input->enabled = false;
        if (backend->active == input)
            backend->active = NULL;
        /* 协议要求客户端每次 commit 都能收到一个 done。这里没状态可发，
         * 就发一个空的：客户端只是等确认，不会因为状态没变而做什么。 */
        zwp_text_input_v3_send_done(resource, input->commit_count);
        sync_host(backend);
        return;
    }

    input->enabled = input->pending_enabled;
    if (!input->enabled) {
        if (backend->active == input)
            backend->active = NULL;
    } else if (!backend->active || backend->active == input) {
        backend->active = input;
    }
    sync_host(backend);
}

static const struct zwp_text_input_v3_interface text_input_implementation = {
    text_input_destroy,
    text_input_enable,
    text_input_disable,
    text_input_set_surrounding_text,
    text_input_set_text_change_cause,
    text_input_set_content_type,
    text_input_set_cursor_rectangle,
    text_input_commit
};

static void destroy_text_input_resource(struct wl_resource *resource) {
    struct winfusion_text_input *input = wl_resource_get_user_data(resource);

    struct winfusion_text_backend *backend;

    if (!input)
        return;
    backend = input->backend;
    if (backend && backend->active == input)
        backend->active = NULL;
    wl_list_remove(&input->link);
    /* 客户端断开时把状态报回去，否则宿主一直以为还有人等着收文本。
     * backend 正在销毁时 host 已先被置空，sync_host 只更新标志、不会回调。 */
    if (backend)
        sync_host(backend);
    free(input);
}

static void manager_destroy(struct wl_client *client,
                            struct wl_resource *resource) {
    (void) client;
    wl_resource_destroy(resource);
}

static void manager_get_text_input(struct wl_client *client,
                                   struct wl_resource *resource,
                                   uint32_t id,
                                   struct wl_resource *seat_resource) {
    struct winfusion_text_backend *backend = wl_resource_get_user_data(resource);
    struct weston_seat *seat = wl_resource_get_user_data(seat_resource);
    struct winfusion_text_input *input;

    if (!backend || seat != backend->seat)
        return;

    input = calloc(1, sizeof(*input));
    if (!input) {
        wl_client_post_no_memory(client);
        return;
    }
    input->resource = wl_resource_create(client, &zwp_text_input_v3_interface,
                                         1, id);
    if (!input->resource) {
        free(input);
        wl_client_post_no_memory(client);
        return;
    }
    input->backend = backend;
    wl_list_insert(&backend->inputs, &input->link);
    wl_resource_set_implementation(input->resource, &text_input_implementation,
                                   input, destroy_text_input_resource);

    if (backend->focused_surface && backend->focused_surface->resource &&
        wl_resource_get_client(backend->focused_surface->resource) == client) {
        input->entered_surface = backend->focused_surface;
        zwp_text_input_v3_send_enter(input->resource,
                                     backend->focused_surface->resource);
    }
}

static const struct zwp_text_input_manager_v3_interface manager_implementation = {
    manager_destroy,
    manager_get_text_input
};

static void bind_manager(struct wl_client *client, void *data,
                         uint32_t version, uint32_t id) {
    struct wl_resource *resource = wl_resource_create(
            client, &zwp_text_input_manager_v3_interface,
            version > 1 ? 1 : version, id);

    if (!resource) {
        wl_client_post_no_memory(client);
        return;
    }
    wl_resource_set_implementation(resource, &manager_implementation, data, NULL);
}

struct winfusion_text_backend *winfusion_text_backend_create(
        struct weston_compositor *compositor) {
    struct winfusion_text_backend *backend;
    struct weston_seat *seat;
    struct weston_keyboard *keyboard;

    if (!compositor || wl_list_empty(&compositor->seat_list))
        return NULL;

    backend = calloc(1, sizeof(*backend));
    if (!backend)
        return NULL;
    backend->compositor = compositor;
    seat = wl_container_of(compositor->seat_list.next, seat, link);
    backend->seat = seat;
    keyboard = weston_seat_get_keyboard(backend->seat);
    if (!keyboard) {
        free(backend);
        return NULL;
    }
    wl_list_init(&backend->inputs);
    backend->keyboard_focus_listener.notify = handle_keyboard_focus;
    wl_signal_add(&keyboard->focus_signal, &backend->keyboard_focus_listener);
    backend->focused_surface = keyboard->focus;
    backend->global = wl_global_create(compositor->wl_display,
            &zwp_text_input_manager_v3_interface, 1, backend, bind_manager);
    if (!backend->global) {
        wl_list_remove(&backend->keyboard_focus_listener.link);
        free(backend);
        return NULL;
    }
    return backend;
}

/* 挂上 / 摘掉宿主回调。挂的时候按当前状态补报一次（传 NULL 就是摘掉，不报）：
 * 循环还没跑起来时不会有客户端请求，这一趟通常什么也不发，留着是为了让
 * 「挂上之后状态一定与 backend 一致」这条成立，不再依赖调用时机。 */
void winfusion_text_backend_set_host(struct winfusion_text_backend *backend,
        const struct winfusion_text_backend_host *host) {
    if (!backend)
        return;
    backend->host = host;
    backend->host_focused = false;
    backend->host_x = 0;
    backend->host_y = 0;
    backend->host_width = 0;
    backend->host_height = 0;
    if (host)
        sync_host(backend);
}

void winfusion_text_backend_destroy(struct winfusion_text_backend *backend) {
    struct winfusion_text_input *input, *tmp;

    if (!backend)
        return;
    /* 先摘掉宿主回调：下面销毁资源会走到 sync_host，那时 Java 侧的对象
     * 可能已经在拆了，回调进去就是访问已释放的东西。 */
    backend->host = NULL;
    if (backend->global)
        wl_global_destroy(backend->global);
    wl_list_for_each_safe(input, tmp, &backend->inputs, link)
        wl_resource_destroy(input->resource);
    wl_list_remove(&backend->keyboard_focus_listener.link);
    free(backend);
}

void winfusion_text_backend_update(struct winfusion_text_backend *backend,
        const char *preedit, int32_t cursor_begin, int32_t cursor_end,
        const char *commit) {
    struct winfusion_text_input *input;

    if (!backend || !(input = backend->active) || !input->enabled ||
        !input->entered_surface ||
        input->entered_surface != backend->focused_surface)
        return;

    if (preedit)
        zwp_text_input_v3_send_preedit_string(input->resource, preedit,
                                              cursor_begin, cursor_end);
    if (commit)
        zwp_text_input_v3_send_commit_string(input->resource, commit);
    zwp_text_input_v3_send_done(input->resource, input->commit_count);
}
