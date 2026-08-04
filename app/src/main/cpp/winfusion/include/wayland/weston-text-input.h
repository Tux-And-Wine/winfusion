#ifndef WINFUSION_WESTON_TEXT_INPUT_H
#define WINFUSION_WESTON_TEXT_INPUT_H

#include <stdbool.h>
#include <stdint.h>

struct weston_compositor;
struct winfusion_text_backend;

struct winfusion_text_backend *winfusion_text_backend_create(
        struct weston_compositor *compositor);
void winfusion_text_backend_destroy(struct winfusion_text_backend *backend);
void winfusion_text_backend_update(struct winfusion_text_backend *backend,
        const char *preedit, int32_t cursor_begin, int32_t cursor_end,
        const char *commit);

#endif
