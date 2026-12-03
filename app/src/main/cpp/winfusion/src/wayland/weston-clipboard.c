/* pipe2 与 O_CLOEXEC 要 _GNU_SOURCE / _DEFAULT_SOURCE，放在所有 include 之前 */
#define _GNU_SOURCE 1

#include <wayland/weston-clipboard.h>

#include <common/log.h>

#include <libweston/libweston.h>
#include <wlr-data-control-unstable-v1-server-protocol.h>
#include <wayland-server-core.h>

#include <errno.h>
#include <fcntl.h>
#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>

/* 只搬纯文本。wine 那张格式表里对应文本的 MIME 就这一项（映射 CF_UNICODETEXT），
 * 它进出都是不带结尾 NUL 的 UTF-8，见 wine 侧 export_unicode_text / import_unicode_text。 */
#define MIME_TEXT "text/plain;charset=utf-8"

/* 一次剪贴板最多 1 MiB。正常文本剪贴板几十 KB 顶天，超了当成没内容，
 * 免得某个程序复制了几十 MB 就把宿主进程拖着一起死。 */
#define CLIPBOARD_TEXT_LIMIT ((size_t) 1 << 20)
#define CLIPBOARD_READ_CHUNK 4096
#define TAG "WinfusionClipboard"

/* 这几条剪贴板日志故意用 W 级：log.h 没有 INFO，而用户抓 logcat 默认只到 W，
 * 用 D 就等于看不到。频率很低（一次复制/粘贴各一条），不会淹日志。 */

struct clipboard_text {
    char *data;
    size_t length;
    size_t capacity;
};

struct clipboard_write {
    struct wl_list link;
    struct clipboard_text payload;    /* 拷贝一份：传输途中剪贴板还可能被换掉 */
    size_t offset;
    int fd;
    struct wl_event_source *source;
};

/* 容器那边 set_selection 上来的 source。我们立刻把文本拉进缓存，
 * 之后谁要粘都从缓存给，不再回客户端要第二次。 */
struct clipboard_source {
    struct wl_resource *resource;
    struct winfusion_clipboard_backend *backend;
    struct wl_list link;
    bool offers_text;
    bool used;
    int read_fd;
    struct wl_event_source *read_source;
    struct clipboard_text pending;
};

/* 发给某个客户端的 offer。每个客户端一个资源，不能共用。 */
struct clipboard_offer {
    struct wl_resource *resource;
    struct winfusion_clipboard_backend *backend;
    struct wl_list link;
};

struct clipboard_device {
    struct wl_resource *resource;
    struct winfusion_clipboard_backend *backend;
    struct wl_list link;
};

struct winfusion_clipboard_backend {
    struct weston_compositor *compositor;
    struct weston_seat *seat;
    struct wl_global *global;
    struct wl_list devices;
    struct wl_list sources;
    struct wl_list offers;
    struct wl_list writes;
    struct clipboard_text host_text;       /* 安卓推下来的 */
    struct clipboard_text container_text;  /* 容器复制出来的 */
    const struct winfusion_clipboard_backend_host *host;
};

static struct wl_event_loop *clipboard_loop(
        struct winfusion_clipboard_backend *backend) {
    return wl_display_get_event_loop(backend->compositor->wl_display);
}

static void clipboard_text_clear(struct clipboard_text *text) {
    free(text->data);
    text->data = NULL;
    text->length = 0;
    text->capacity = 0;
}

static bool clipboard_text_append(struct clipboard_text *text,
                                  const char *data, size_t length) {
    size_t room = CLIPBOARD_TEXT_LIMIT - text->length;
    size_t capacity;
    char *grown;

    if (length > room)
        length = room;
    if (length == 0)
        return false;

    if (text->length + length + 1 > text->capacity) {
        capacity = text->capacity ? text->capacity * 2 : CLIPBOARD_READ_CHUNK * 4;
        if (capacity < text->length + length + 1)
            capacity = text->length + length + 1;
        grown = realloc(text->data, capacity);
        if (!grown)
            return false;
        text->data = grown;
        text->capacity = capacity;
    }
    memcpy(text->data + text->length, data, length);
    text->length += length;
    text->data[text->length] = '\0';
    return true;
}

/* ---------------------------------------------------------------- 写出方向
 * 宿主的文本交给客户端。fd 是非阻塞管道，一次写不完就挂可写事件接着写，
 * 绝不在合成器线程上阻塞：客户端不读的话，卡住的是它自己，不是合成循环。
 */

static void clipboard_write_destroy(struct clipboard_write *write) {
    if (write->source)
        wl_event_source_remove(write->source);
    if (write->fd >= 0)
        close(write->fd);
    clipboard_text_clear(&write->payload);
    wl_list_remove(&write->link);
    free(write);
}

/* 返回 1 表示还没写完、要等可写事件；0 表示结束（写完或对端断了） */
static int clipboard_write_flush(struct clipboard_write *pending) {
    while (pending->offset < pending->payload.length) {
        ssize_t written = write(pending->fd, pending->payload.data + pending->offset,
                                pending->payload.length - pending->offset);
        if (written > 0) {
            pending->offset += (size_t) written;
            continue;
        }
        if (written < 0 && errno == EINTR)
            continue;
        if (written < 0 && (errno == EAGAIN || errno == EWOULDBLOCK))
            return 1;   /* 还剩一点，等可写事件 */
        return 0;       /* 出错或者对端关了，别再写 */
    }
    return 0;
}

static int clipboard_write_writable(int fd, uint32_t mask, void *data) {
    struct clipboard_write *write = data;

    (void) fd;
    (void) mask;
    if (clipboard_write_flush(write) == 0)
        clipboard_write_destroy(write);   /* 里面已经把事件源摘掉了 */
    return 1;
}

static void clipboard_start_write(struct winfusion_clipboard_backend *backend,
                                  const struct clipboard_text *source_text,
                                  int fd) {
    struct clipboard_write *write;

    if (fd < 0 || !source_text->data || source_text->length == 0) {
        if (fd >= 0)
            close(fd);
        return;
    }

    write = calloc(1, sizeof(*write));
    if (!write) {
        close(fd);
        return;
    }
    if (!clipboard_text_append(&write->payload, source_text->data, source_text->length)) {
        clipboard_text_clear(&write->payload);
        free(write);
        close(fd);
        return;
    }
    write->fd = fd;
    /* 客户端给的是一根阻塞管道（wine 就是 pipe 之后 read_all）。一次性置成非阻塞：
     * 超过管道容量的内容不至于把合成循环写停，改由可写事件接着补。 */
    fcntl(fd, F_SETFL, O_NONBLOCK);
    wl_list_insert(&backend->writes, &write->link);

    if (clipboard_write_flush(write) != 0) {
        write->source = wl_event_loop_add_fd(clipboard_loop(backend), fd,
                                            WL_EVENT_WRITABLE,
                                            clipboard_write_writable, write);
        if (!write->source)
            clipboard_write_destroy(write);
    } else {
        clipboard_write_destroy(write);
    }
}

/* ---------------------------------------------------------------- 读入方向
 * 容器复制了东西：立刻把它 offer 的文本要过来缓存，这样"安卓什么时候粘"与
 * "容器里的程序还活着吗"就解耦了；而且只有我们主动来读，才不会像
 * 让安卓侧现读那样把合成循环挂住。
 */

static void clipboard_source_stop_read(struct clipboard_source *source) {
    if (source->read_source) {
        wl_event_source_remove(source->read_source);
        source->read_source = NULL;
    }
    if (source->read_fd >= 0) {
        close(source->read_fd);
        source->read_fd = -1;
    }
}

static void clipboard_source_finish(struct clipboard_source *source) {
    struct winfusion_clipboard_backend *backend = source->backend;

    clipboard_source_stop_read(source);
    if (!source->pending.data || source->pending.length == 0) {
        clipboard_text_clear(&source->pending);
        return;
    }

    /* 这份文本现在同时是"整个 wayland 侧的剪贴板"和"要交给安卓的内容" */
    clipboard_text_clear(&backend->container_text);
    backend->container_text = source->pending;
    source->pending.data = NULL;
    source->pending.length = 0;
    source->pending.capacity = 0;
    LOGW(TAG, "clipboard text pulled from container: %zu bytes",
         backend->container_text.length);

    if (backend->host && backend->host->text_copied)
        backend->host->text_copied(backend->host->data,
                                   backend->container_text.data,
                                   backend->container_text.length);
}

static int clipboard_source_readable(int fd, uint32_t mask, void *data) {
    struct clipboard_source *source = data;
    char chunk[CLIPBOARD_READ_CHUNK];

    (void) fd;
    (void) mask;
    for (;;) {
        ssize_t n = read(source->read_fd, chunk, sizeof(chunk));

        if (n > 0) {
            if (!clipboard_text_append(&source->pending, chunk, (size_t) n))
                continue;      /* 满了就丢掉多余的，等 EOF */
            if (source->pending.length >= CLIPBOARD_TEXT_LIMIT)
                break;         /* 到上限，剩下的不读了 */
            continue;
        }
        if (n == 0)
            break;             /* 对端写完关了管道 */
        if (n < 0 && errno == EINTR)
            continue;
        if (n < 0 && (errno == EAGAIN || errno == EWOULDBLOCK))
            return 1;          /* 还没写完，等下一次事件 */
        break;                 /* 出错，按结束处理 */
    }
    clipboard_source_finish(source);
    return 1;
}

static void clipboard_source_pull(struct clipboard_source *source) {
    struct winfusion_clipboard_backend *backend = source->backend;
    int fds[2];

    if (source->read_fd >= 0 || !source->offers_text)
        return;
    if (pipe2(fds, O_CLOEXEC | O_NONBLOCK) != 0)
        return;

    /* 事件参数顺序是 (mime_type, fd)，见协议 XML 的 send 事件 */
    zwlr_data_control_source_v1_send_send(source->resource, MIME_TEXT, fds[1]);
    close(fds[1]);
    source->read_fd = fds[0];
    source->read_source = wl_event_loop_add_fd(clipboard_loop(backend), fds[0],
                                              WL_EVENT_READABLE,
                                              clipboard_source_readable, source);
    if (!source->read_source) {
        clipboard_source_stop_read(source);
        return;
    }
    /* wine 是在自己的事件派发里同步写完再关 fd 的，小文本可能这一趟就读干净了，
     * 不等事件先自己读一次。这个调用可能会把 source 收尾，后面不再碰它。 */
    clipboard_source_readable(fds[0], WL_EVENT_READABLE, source);
}

/* ---------------------------------------------------------------- offer
 * 每个客户端一份 offer 资源。内容取当前生效的那一侧：宿主的文本优先，
 * 没有就用刚从容器拉到的文本。
 */

static const struct clipboard_text *current_selection(
        struct winfusion_clipboard_backend *backend) {
    if (backend->host_text.data)
        return &backend->host_text;
    if (backend->container_text.data)
        return &backend->container_text;
    return NULL;
}

static void destroy_offer_resource(struct wl_resource *resource) {
    struct clipboard_offer *offer = wl_resource_get_user_data(resource);

    if (!offer)
        return;
    wl_list_remove(&offer->link);
    free(offer);
}

static void offer_receive(struct wl_client *client, struct wl_resource *resource,
                          const char *mime_type, int32_t fd) {
    struct clipboard_offer *offer = wl_resource_get_user_data(resource);
    const struct clipboard_text *text;

    (void) client;
    if (!offer) {
        close(fd);
        return;
    }
    text = current_selection(offer->backend);
    LOGW(TAG, "clipboard receive from client: mime=%s have_text=%d len=%zu",
         mime_type ? mime_type : "(null)", text != NULL,
         text ? text->length : (size_t) 0);
    if (!text || strcmp(mime_type, MIME_TEXT) != 0) {
        close(fd);
        return;
    }
    clipboard_start_write(offer->backend, text, fd);
}

static void offer_destroy(struct wl_client *client, struct wl_resource *resource) {
    (void) client;
    wl_resource_destroy(resource);
}

static const struct zwlr_data_control_offer_v1_interface offer_interface = {
    .receive = offer_receive,
    .destroy = offer_destroy
};

/* offer 是服务端用新_id 发出去的对象，id 必须由服务端现分配：wl_resource_create 的
 * 第 4 个参数传 **0** 才表示"帮我分配一个"（见 wayland-server.c 里 `if (id == 0)
 * wl_map_insert_new(...)`）。传 -1 会被当成 uint32_t 的 0xFFFFFFFF，插不进 client 的
 * object map，wl_client_add_resource 直接 post "no memory" 把这条连接打断——
 * 断的是桌面进程，整个容器跟着退出。 */
static struct clipboard_offer *create_offer(
        struct winfusion_clipboard_backend *backend, struct wl_client *client) {
    struct clipboard_offer *offer = calloc(1, sizeof(*offer));

    if (!offer)
        return NULL;
    offer->resource = wl_resource_create(client, &zwlr_data_control_offer_v1_interface,
                                         1, 0);
    if (!offer->resource) {
        free(offer);
        return NULL;
    }
    offer->backend = backend;
    wl_list_insert(&backend->offers, &offer->link);
    wl_resource_set_implementation(offer->resource, &offer_interface, offer,
                                   destroy_offer_resource);
    return offer;
}

/* 把当前 selection 播给某一个客户端（新连上来的设备、或者刚换的内容） */
static void broadcast_to_device(struct winfusion_clipboard_backend *backend,
                                struct clipboard_device *device) {
    struct clipboard_offer *offer;

    if (!current_selection(backend))
        return;
    offer = create_offer(backend, wl_resource_get_client(device->resource));
    if (!offer)
        return;
    /* 顺序不能换：必须先 data_offer 把对象建出来，再往它上面发 offer(mime)，
     * 最后 selection。反过来发的话客户端收到 mime 时这个 proxy 还不存在，
     * 那条事件直接丢掉——wine 的 data_offer->types 就是空的，于是
     * handle_selection 只 EmptyClipboard、一个格式都不登记，粘出来是空的。 */
    zwlr_data_control_device_v1_send_data_offer(device->resource, offer->resource);
    zwlr_data_control_offer_v1_send_offer(offer->resource, MIME_TEXT);
    zwlr_data_control_device_v1_send_selection(device->resource, offer->resource);
}

/* 内容换了只改 selection，**不能**把旧的 offer 资源销毁掉。
 *
 * 协议里 offer 的生命周期归客户端：客户端收到新 offer 之后自己去 destroy 旧的那个
 * （wine 就是这份逻辑：wayland_data_offer_destroy 里对上次那个
 * clipboard_zwlr_data_control_offer_v1 调 destroy）。服务端提前替它销毁，客户端那一次
 * destroy 就是"对一个已经不存在的对象发请求"，libwayland 直接按协议错误断开连接——
 * 桌面进程带着整个容器的剪贴板一起没，表现就是复制一下画面退出。
 *
 * 所以旧 offer 一律留着，等客户端自己销毁；只有后端销毁时才兜底清一次
 * （见 winfusion_clipboard_backend_destroy）。 */

static unsigned int device_count(struct winfusion_clipboard_backend *backend) {
    struct clipboard_device *device;
    unsigned int count = 0;

    wl_list_for_each(device, &backend->devices, link)
        count++;
    return count;
}

/* 安卓推下来的新内容播给所有已连的客户端 */
static void broadcast_host_selection(struct winfusion_clipboard_backend *backend) {
    struct clipboard_device *device;

    wl_list_for_each(device, &backend->devices, link)
        broadcast_to_device(backend, device);
}

/* ---------------------------------------------------------------- device */

static void destroy_device_resource(struct wl_resource *resource) {
    struct clipboard_device *device = wl_resource_get_user_data(resource);

    if (!device)
        return;
    wl_list_remove(&device->link);
    free(device);
}

static void device_set_selection(struct wl_client *client,
                                 struct wl_resource *device_resource,
                                 struct wl_resource *source_resource) {
    struct clipboard_device *device = wl_resource_get_user_data(device_resource);
    struct winfusion_clipboard_backend *backend;
    struct clipboard_source *source = NULL;
    struct clipboard_device *other;

    (void) client;
    if (!device)
        return;
    backend = device->backend;

    if (source_resource) {
        source = wl_resource_get_user_data(source_resource);
        if (!source)
            return;
        if (source->used) {
            wl_resource_post_error(device_resource,
                                   ZWLR_DATA_CONTROL_DEVICE_V1_ERROR_USED_SOURCE,
                                   "source already used");
            return;
        }
        source->used = true;
    }

    /* 容器自己复制了东西，安卓推下来的那份就作废，否则 current_selection
     * 会一直端出旧内容 */
    clipboard_text_clear(&backend->host_text);
    clipboard_text_clear(&backend->container_text);

    wl_list_for_each(other, &backend->devices, link) {
        struct clipboard_offer *offer;

        /* 刚发这个请求的客户端要跳过：它自己那份数据自己清楚，再回给它一个
         * 不带 winewayland tag 的新 offer，wine 会当成"外部复制了东西"，
         * 于是 EmptyClipboard 把发起方刚拿到的数据当场清掉。 */
        if (source && wl_resource_get_client(other->resource) ==
                      wl_resource_get_client(source->resource))
            continue;

        offer = create_offer(backend, wl_resource_get_client(other->resource));
        if (!offer)
            continue;
        /* 同 broadcast_to_device：data_offer 必须排在 offer(mime) 前面 */
        zwlr_data_control_device_v1_send_data_offer(other->resource, offer->resource);
        if (source && source->offers_text)
            zwlr_data_control_offer_v1_send_offer(offer->resource, MIME_TEXT);
        zwlr_data_control_device_v1_send_selection(other->resource,
                source ? offer->resource : NULL);
    }

    if (source)
        clipboard_source_pull(source);
}

static void device_set_primary_selection(struct wl_client *client,
                                         struct wl_resource *device_resource,
                                         struct wl_resource *source_resource) {
    /* 安卓只有一块剪贴板，没有 X 那套 primary（选中即复制）。
     * 接了反而会让容器里"选中一段"就冲掉宿主的剪贴板，所以直接忽略。 */
    (void) client;
    (void) device_resource;
    (void) source_resource;
}

static void device_destroy(struct wl_client *client, struct wl_resource *resource) {
    (void) client;
    wl_resource_destroy(resource);
}

static const struct zwlr_data_control_device_v1_interface device_interface = {
    .destroy = device_destroy,
    .set_selection = device_set_selection,
    .set_primary_selection = device_set_primary_selection
};

/* ---------------------------------------------------------------- source */

static void destroy_source_resource(struct wl_resource *resource) {
    struct clipboard_source *source = wl_resource_get_user_data(resource);

    if (!source)
        return;
    clipboard_source_stop_read(source);
    clipboard_text_clear(&source->pending);
    wl_list_remove(&source->link);
    free(source);
}

static void source_offer(struct wl_client *client, struct wl_resource *resource,
                         const char *mime_type) {
    struct clipboard_source *source = wl_resource_get_user_data(resource);

    (void) client;
    if (source && strcmp(mime_type, MIME_TEXT) == 0)
        source->offers_text = true;
}

static void source_destroy(struct wl_client *client, struct wl_resource *resource) {
    (void) client;
    wl_resource_destroy(resource);
}

static const struct zwlr_data_control_source_v1_interface source_interface = {
    .offer = source_offer,
    .destroy = source_destroy
};

/* ---------------------------------------------------------------- manager */

static void manager_create_data_source(struct wl_client *client,
                                       struct wl_resource *resource,
                                       uint32_t id) {
    struct winfusion_clipboard_backend *backend = wl_resource_get_user_data(resource);
    struct clipboard_source *source;

    source = calloc(1, sizeof(*source));
    if (!source) {
        wl_client_post_no_memory(client);
        return;
    }
    source->resource = wl_resource_create(client, &zwlr_data_control_source_v1_interface,
                                          1, id);
    if (!source->resource) {
        free(source);
        wl_client_post_no_memory(client);
        return;
    }
    source->backend = backend;
    source->read_fd = -1;
    wl_list_insert(&backend->sources, &source->link);
    wl_resource_set_implementation(source->resource, &source_interface, source,
                                   destroy_source_resource);
}

static void manager_get_data_device(struct wl_client *client,
                                    struct wl_resource *resource,
                                    uint32_t id,
                                    struct wl_resource *seat_resource) {
    struct winfusion_clipboard_backend *backend = wl_resource_get_user_data(resource);
    struct weston_seat *seat = wl_resource_get_user_data(seat_resource);
    struct clipboard_device *device;

    if (!backend || seat != backend->seat)
        return;

    device = calloc(1, sizeof(*device));
    if (!device) {
        wl_client_post_no_memory(client);
        return;
    }
    device->resource = wl_resource_create(client, &zwlr_data_control_device_v1_interface,
                                          1, id);
    if (!device->resource) {
        free(device);
        wl_client_post_no_memory(client);
        return;
    }
    device->backend = backend;
    wl_list_insert(&backend->devices, &device->link);
    wl_resource_set_implementation(device->resource, &device_interface, device,
                                   destroy_device_resource);

    /* 已经有内容的话马上补播一次，否则这个客户端要等到下一次复制才拿得到 */
    broadcast_to_device(backend, device);
}

static void manager_destroy(struct wl_client *client, struct wl_resource *resource) {
    (void) client;
    wl_resource_destroy(resource);
}

static const struct zwlr_data_control_manager_v1_interface manager_interface = {
    .destroy = manager_destroy,
    .create_data_source = manager_create_data_source,
    .get_data_device = manager_get_data_device
};

static void manager_bind(struct wl_client *client, void *data,
                         uint32_t version, uint32_t id) {
    struct winfusion_clipboard_backend *backend = data;
    struct wl_resource *resource;

    (void) version;
    resource = wl_resource_create(client, &zwlr_data_control_manager_v1_interface, 1, id);
    if (!resource) {
        wl_client_post_no_memory(client);
        return;
    }
    wl_resource_set_implementation(resource, &manager_interface, backend, NULL);
}

/* ---------------------------------------------------------------- 生命周期 */

struct winfusion_clipboard_backend *winfusion_clipboard_backend_create(
        struct weston_compositor *compositor) {
    struct winfusion_clipboard_backend *backend;
    struct weston_seat *seat;

    if (!compositor || wl_list_empty(&compositor->seat_list))
        return NULL;

    backend = calloc(1, sizeof(*backend));
    if (!backend)
        return NULL;
    backend->compositor = compositor;
    seat = wl_container_of(compositor->seat_list.next, seat, link);
    backend->seat = seat;
    wl_list_init(&backend->devices);
    wl_list_init(&backend->sources);
    wl_list_init(&backend->offers);
    wl_list_init(&backend->writes);

    backend->global = wl_global_create(compositor->wl_display,
            &zwlr_data_control_manager_v1_interface, 1, backend, manager_bind);
    if (!backend->global) {
        free(backend);
        return NULL;
    }
    return backend;
}

void winfusion_clipboard_backend_set_host(struct winfusion_clipboard_backend *backend,
        const struct winfusion_clipboard_backend_host *host) {
    if (backend)
        backend->host = host;
}

void winfusion_clipboard_backend_destroy(struct winfusion_clipboard_backend *backend) {
    struct clipboard_write *write, *tmp_write;
    struct clipboard_source *source, *tmp_source;
    struct clipboard_offer *offer, *tmp_offer;
    struct clipboard_device *device, *tmp_device;

    if (!backend)
        return;
    /* 先摘宿主回调：销毁资源一路都可能再触发回调，那时 Java 侧已经在拆了 */
    backend->host = NULL;
    if (backend->global)
        wl_global_destroy(backend->global);

    wl_list_for_each_safe(write, tmp_write, &backend->writes, link)
        clipboard_write_destroy(write);
    wl_list_for_each_safe(source, tmp_source, &backend->sources, link)
        wl_resource_destroy(source->resource);
    wl_list_for_each_safe(offer, tmp_offer, &backend->offers, link)
        wl_resource_destroy(offer->resource);
    wl_list_for_each_safe(device, tmp_device, &backend->devices, link)
        wl_resource_destroy(device->resource);

    clipboard_text_clear(&backend->host_text);
    clipboard_text_clear(&backend->container_text);
    free(backend);
}

bool winfusion_clipboard_set_text(struct winfusion_clipboard_backend *backend,
        const char *text, size_t length) {
    if (!backend)
        return false;

    /* 剪贴板是"覆盖"语义，不是"追加"：这两行 clear 少一行，粘出来的就是
     * 最早那段 + 新内容的拼接（真踩过：host_text 从 11 涨到 22/33/41 字节）。 */
    clipboard_text_clear(&backend->host_text);
    clipboard_text_clear(&backend->container_text);

    /* 没有任何 wayland 客户端连着的时候推内容也是白推，但值要留着：
     * 容器可能还没起来，等它建 data device 时补播一次（见 manager_get_data_device）。 */
    if (!text || length == 0) {
        LOGW(TAG, "clipboard cleared by host (devices=%u)", device_count(backend));
        return true;
    }
    if (length > CLIPBOARD_TEXT_LIMIT) {
        LOGW(TAG, "clipboard rejected: %zu bytes over limit", length);
        return false;
    }
    if (!clipboard_text_append(&backend->host_text, text, length))
        return false;

    /* 容器里每个进程都有自己的 wayland 连接，都要收到一遍 */
    broadcast_host_selection(backend);
    LOGW(TAG, "clipboard set from host: %zu bytes, broadcast to %u device(s)",
         backend->host_text.length, device_count(backend));
    return true;
}
