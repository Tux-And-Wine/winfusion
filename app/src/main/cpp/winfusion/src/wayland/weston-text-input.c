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
};

struct winfusion_text_backend {
    struct weston_compositor *compositor;
    struct weston_seat *seat;
    struct weston_surface *focused_surface;
    struct winfusion_text_input *active;
    struct wl_global *global;
    struct wl_list inputs;
    struct wl_listener keyboard_focus_listener;
};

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
    }
    backend->active = NULL;
    backend->focused_surface = surface;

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
    (void) client;
    (void) resource;
    (void) x;
    (void) y;
    (void) width;
    (void) height;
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
    if (!input->entered_surface ||
        input->entered_surface != backend->focused_surface) {
        input->enabled = false;
        if (backend->active == input)
            backend->active = NULL;
        return;
    }

    input->enabled = input->pending_enabled;
    if (!input->enabled) {
        if (backend->active == input)
            backend->active = NULL;
    } else if (!backend->active || backend->active == input) {
        backend->active = input;
    }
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

    if (!input)
        return;
    if (input->backend && input->backend->active == input)
        input->backend->active = NULL;
    wl_list_remove(&input->link);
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

void winfusion_text_backend_destroy(struct winfusion_text_backend *backend) {
    struct winfusion_text_input *input, *tmp;

    if (!backend)
        return;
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
