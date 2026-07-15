#define _GNU_SOURCE

#include <jni.h>
#include <stdlib.h>
#include <string.h>
#include <errno.h>
#include <fcntl.h>
#include <limits.h>
#include <stddef.h>
#include <stdio.h>
#include <unistd.h>
#include <stdbool.h>
#include <stdint.h>
#include <sys/socket.h>
#include <sys/epoll.h>
#include <sys/eventfd.h>
#include <sys/file.h>
#include <sys/stat.h>
#include <shm/shm-server.h>
#include <shm/shm-client.h>
#include <common/log.h>

#define TAG "JNIShmServer"
#define SHMExceptionClassName "com/winfusion/core/shm/exception/SHMServerException"
#define SHM_REQUIRE_DRIVER_METHOD "JNIOnClientRequireDriver"
#define SHM_REQUIRE_DRIVER_SIGNATURE "(JI)Z"
#define SHM_CLIENT_CLOSED_METHOD "JNIOnClientClosed"
#define SHM_CLIENT_CLOSED_SIGNATURE "(J)V"

#define ThrowSHMException(msg, ...) \
    throwJavaException(env, SHMExceptionClassName, msg, ##__VA_ARGS__)

#define ThrowSHMExceptionWithErrno(msg, ...) \
    throwJavaExceptionWithErrno(env, SHMExceptionClassName, msg, ##__VA_ARGS__)

typedef enum {
    SHM_SEND_COMPLETE,
    SHM_SEND_PENDING,
    SHM_SEND_FAILED
} SHMSendResult;

static bool prepare_socket_path(const char *path, size_t path_length) {
    struct sockaddr_un address;
    struct stat path_stat;
    struct stat current_stat;
    socklen_t address_length;
    int probe_fd;
    int connect_result;
    int connect_errno;

    if (lstat(path, &path_stat) == -1)
        return errno == ENOENT;
    if (!S_ISSOCK(path_stat.st_mode)) {
        errno = EEXIST;
        return false;
    }

    probe_fd = socket(AF_UNIX,
                      SOCK_STREAM | SOCK_NONBLOCK | SOCK_CLOEXEC, 0);
    if (probe_fd == -1)
        return false;

    memset(&address, 0, sizeof(address));
    address.sun_family = AF_UNIX;
    memcpy(address.sun_path, path, path_length + 1);
    address_length = (socklen_t) (offsetof(struct sockaddr_un, sun_path) +
                                  path_length + 1);
    connect_result = connect(probe_fd, (struct sockaddr *) &address,
                             address_length);
    connect_errno = errno;
    close(probe_fd);

    if (!connect_result || connect_errno == EINPROGRESS ||
        connect_errno == EALREADY || connect_errno == EAGAIN ||
        connect_errno == EISCONN) {
        errno = EADDRINUSE;
        return false;
    }
    if (connect_errno != ECONNREFUSED && connect_errno != ENOENT) {
        errno = connect_errno;
        return false;
    }
    if (lstat(path, &current_stat) == -1)
        return errno == ENOENT;
    if (current_stat.st_dev != path_stat.st_dev ||
        current_stat.st_ino != path_stat.st_ino) {
        errno = EAGAIN;
        return false;
    }
    return unlink(path) == 0 || errno == ENOENT;
}

static void unlink_server_socket(SHMServerData *data) {
    struct stat path_stat;

    if (!data || !data->socketBound)
        return;
    if (!lstat(data->socketPath, &path_stat) &&
        S_ISSOCK(path_stat.st_mode) &&
        path_stat.st_dev == data->socketDevice &&
        path_stat.st_ino == data->socketInode)
        unlink(data->socketPath);
    data->socketBound = false;
}

static SHMClientData *find_client(SHMServerData *data, uint64_t client_id) {
    SHMClientData *client;

    for (client = data->clients; client; client = client->next) {
        if (client->id == client_id)
            return client;
    }
    return NULL;
}

static uint64_t allocate_client_id(SHMServerData *data) {
    uint64_t client_id;

    for (size_t i = 0; i <= data->clientCount; i++) {
        client_id = data->nextClientId++;
        if (!data->nextClientId)
            data->nextClientId = 1;
        if (client_id && !find_client(data, client_id))
            return client_id;
    }
    return 0;
}

static bool call_java_require_driver(JNIEnv *env, jobject thiz,
                                     jmethodID method, uint64_t client_id,
                                     uint16_t client_type) {
    jboolean accepted;

    accepted = (*env)->CallBooleanMethod(env, thiz, method,
                                         (jlong) client_id,
                                         (jint) client_type);
    if ((*env)->ExceptionCheck(env)) {
        (*env)->ExceptionDescribe(env);
        (*env)->ExceptionClear(env);
        return false;
    }
    return accepted;
}

static void call_java_client_closed(JNIEnv *env, jobject thiz,
                                    jmethodID method, uint64_t client_id) {
    (*env)->CallVoidMethod(env, thiz, method, (jlong) client_id);
    if ((*env)->ExceptionCheck(env)) {
        (*env)->ExceptionDescribe(env);
        (*env)->ExceptionClear(env);
    }
}

static void close_client(SHMServerData *data, SHMClientData *client,
                         JNIEnv *env, jobject thiz, jmethodID closed_method,
                         bool notify) {
    SHMClientData **link;
    int client_fd;
    uint64_t client_id;

    if (!client)
        return;

    link = &data->clients;
    while (*link && *link != client)
        link = &(*link)->next;
    if (*link == client)
        *link = client->next;

    if (data->clientCount)
        data->clientCount--;
    client_fd = client->source.fd;
    client_id = client->id;
    if (data->epoll_fd >= 0)
        epoll_ctl(data->epoll_fd, EPOLL_CTL_DEL, client_fd, NULL);
    if (client_fd >= 0)
        close(client_fd);
    if (client->pendingFd >= 0)
        close(client->pendingFd);
    free(client);

    if (notify && closed_method)
        call_java_client_closed(env, thiz, closed_method, client_id);
    LOGD(TAG, "A client disconnected: %llu", (unsigned long long) client_id);
}

static void close_all_clients(SHMServerData *data, JNIEnv *env, jobject thiz,
                              jmethodID closed_method, bool notify) {
    while (data->clients)
        close_client(data, data->clients, env, thiz, closed_method, notify);
}

static bool process_client_bytes(JNIEnv *env, jobject thiz,
                                 jmethodID require_method,
                                 SHMClientData *client,
                                 const uint8_t *bytes, size_t length) {
    uint16_t request_size;
    uint16_t request_type;
    size_t copy_size;

    while (length) {
        if (client->requestReceived) {
            LOGE(TAG, "Client requested more than one driver: %llu",
                 (unsigned long long) client->id);
            return false;
        }

        if (client->requestUsed < 2) {
            copy_size = 2 - client->requestUsed;
            if (copy_size > length)
                copy_size = length;
            memcpy(client->request + client->requestUsed, bytes, copy_size);
            client->requestUsed += copy_size;
            bytes += copy_size;
            length -= copy_size;
            if (client->requestUsed < 2)
                continue;
        }

        request_size = get_request_size(client->request);
        if (request_size != CLIENT_REQUEST_SIZE_1 ||
            request_size > sizeof(client->request)) {
            LOGE(TAG, "Invalid request size: %u", request_size);
            return false;
        }

        copy_size = request_size - client->requestUsed;
        if (copy_size > length)
            copy_size = length;
        memcpy(client->request + client->requestUsed, bytes, copy_size);
        client->requestUsed += copy_size;
        bytes += copy_size;
        length -= copy_size;
        if (client->requestUsed < request_size)
            continue;

        if (get_request_version(client->request) != CLIENT_REQUEST_VERSION_1) {
            LOGE(TAG, "Unsupported client version: %u",
                 get_request_version(client->request));
            return false;
        }

        request_type = get_request_type(client->request);
        if (request_type < CLIENT_REQUEST_TYPE_MIN ||
            request_type > CLIENT_REQUEST_TYPE_MAX) {
            LOGE(TAG, "Invalid client type: %u", request_type);
            return false;
        }

        if (!call_java_require_driver(env, thiz, require_method,
                                      client->id, request_type))
            return false;

        client->requestReceived = true;
        client->requestUsed = 0;
    }
    return true;
}

static bool read_client(JNIEnv *env, jobject thiz, jmethodID require_method,
                        SHMClientData *client) {
    uint8_t buffer[256];
    ssize_t length;

    while (true) {
        length = recv(client->source.fd, buffer, sizeof(buffer), 0);
        if (length > 0) {
            if (!process_client_bytes(env, thiz, require_method, client,
                                      buffer, (size_t) length))
                return false;
            continue;
        }
        if (!length)
            return false;
        if (errno == EINTR)
            continue;
        if (errno == EAGAIN || errno == EWOULDBLOCK)
            return true;
        LOGE(TAG, "Failed to read client %llu: %s",
             (unsigned long long) client->id, strerror(errno));
        return false;
    }
}

static bool accept_clients(SHMServerData *data) {
    SHMClientData *client;
    struct epoll_event event;
    int client_fd;
    int accepted_count = 0;

    while (accepted_count < MAX_EPOLL_EVENT) {
        client_fd = accept4(data->serverSource.fd, NULL, NULL,
                            SOCK_NONBLOCK | SOCK_CLOEXEC);
        if (client_fd == -1) {
            if (errno == EINTR)
                continue;
            if (errno == EAGAIN || errno == EWOULDBLOCK)
                return true;
            LOGE(TAG, "Failed to accept client: %s", strerror(errno));
            return false;
        }

        accepted_count++;
        if (data->clientCount >= MAX_SHM_CLIENTS) {
            close(client_fd);
            continue;
        }

        client = calloc(1, sizeof(*client));
        if (!client) {
            close(client_fd);
            errno = ENOMEM;
            return false;
        }
        client->source.type = SHM_EVENT_CLIENT;
        client->source.fd = client_fd;
        client->pendingFd = -1;
        client->id = allocate_client_id(data);
        if (!client->id) {
            close(client_fd);
            free(client);
            errno = EOVERFLOW;
            return false;
        }

        memset(&event, 0, sizeof(event));
        event.events = EPOLLIN | EPOLLRDHUP | EPOLLET;
        event.data.ptr = &client->source;
        if (epoll_ctl(data->epoll_fd, EPOLL_CTL_ADD, client_fd, &event) == -1) {
            LOGE(TAG, "Failed to add client to epoll: %s", strerror(errno));
            close(client_fd);
            free(client);
            return false;
        }

        client->next = data->clients;
        data->clients = client;
        data->clientCount++;
        LOGD(TAG, "A client connected: %llu",
             (unsigned long long) client->id);
    }
    return true;
}

static bool update_client_events(SHMServerData *data, SHMClientData *client,
                                 bool writable) {
    struct epoll_event event;

    memset(&event, 0, sizeof(event));
    event.events = EPOLLIN | EPOLLRDHUP | EPOLLET;
    if (writable)
        event.events |= EPOLLOUT;
    event.data.ptr = &client->source;
    return epoll_ctl(data->epoll_fd, EPOLL_CTL_MOD,
                     client->source.fd, &event) == 0;
}

static SHMSendResult send_client_fd(SHMClientData *client, int memory_fd) {
    struct msghdr message;
    struct iovec io;
    struct cmsghdr *control_message;
    union {
        struct cmsghdr alignment;
        char buffer[CMSG_SPACE(sizeof(memory_fd))];
    } control;
    char response = SHM_SERVER_FD_RESPONSE;
    ssize_t sent;

    memset(&message, 0, sizeof(message));
    memset(&control, 0, sizeof(control));
    io.iov_base = &response;
    io.iov_len = sizeof(response);
    message.msg_iov = &io;
    message.msg_iovlen = 1;
    message.msg_control = control.buffer;
    message.msg_controllen = sizeof(control.buffer);

    control_message = CMSG_FIRSTHDR(&message);
    if (!control_message) {
        errno = EIO;
        return SHM_SEND_FAILED;
    }
    control_message->cmsg_level = SOL_SOCKET;
    control_message->cmsg_type = SCM_RIGHTS;
    control_message->cmsg_len = CMSG_LEN(sizeof(memory_fd));
    memcpy(CMSG_DATA(control_message), &memory_fd, sizeof(memory_fd));

    do {
        sent = sendmsg(client->source.fd, &message,
                       MSG_DONTWAIT | MSG_NOSIGNAL);
    } while (sent == -1 && errno == EINTR);
    if (sent == sizeof(response))
        return SHM_SEND_COMPLETE;
    if (sent == -1 && (errno == EAGAIN || errno == EWOULDBLOCK))
        return SHM_SEND_PENDING;
    if (sent >= 0)
        errno = EIO;
    return SHM_SEND_FAILED;
}

static bool queue_client_fd(SHMServerData *data, SHMClientData *client,
                            int memory_fd) {
    SHMSendResult result;
    int retained_fd;

    if (client->pendingFd >= 0) {
        errno = EBUSY;
        return false;
    }

    retained_fd = fcntl(memory_fd, F_DUPFD_CLOEXEC, 0);
    if (retained_fd == -1)
        return false;

    result = send_client_fd(client, retained_fd);
    if (result == SHM_SEND_COMPLETE) {
        close(retained_fd);
        return true;
    }
    if (result == SHM_SEND_PENDING) {
        client->pendingFd = retained_fd;
        if (update_client_events(data, client, true))
            return true;
        client->pendingFd = -1;
    }
    close(retained_fd);
    return false;
}

static bool flush_client_fd(SHMServerData *data, SHMClientData *client) {
    SHMSendResult result;

    if (client->pendingFd < 0)
        return true;

    result = send_client_fd(client, client->pendingFd);
    if (result == SHM_SEND_PENDING)
        return true;
    if (result == SHM_SEND_FAILED)
        return false;

    close(client->pendingFd);
    client->pendingFd = -1;
    return update_client_events(data, client, false);
}

JNIEXPORT jlong JNICALL
Java_com_winfusion_core_shm_SHMServer_createServerSocket(JNIEnv *env, jobject thiz,
                                                         jstring path) {
    SHMServerData *data = NULL;
    struct sockaddr_un server_addr;
    struct stat path_stat;
    const char *socket_path = NULL;
    char lock_path[PATH_MAX];
    socklen_t address_length;
    size_t socket_path_length;
    jsize path_length;
    int lock_path_length;
    int server_fd = -1;

    if (!path) {
        ThrowSHMException("Socket path can't be null.");
        return 0;
    }

    path_length = (*env)->GetStringUTFLength(env, path);
    if (path_length <= 0 || (size_t) path_length >= sizeof(server_addr.sun_path)) {
        ThrowSHMException("Socket path is invalid or too long.");
        return 0;
    }
    socket_path_length = (size_t) path_length;

    data = calloc(1, sizeof(*data));
    if (!data) {
        ThrowSHMExceptionWithErrno("Failed to allocate SHM server data.");
        return 0;
    }
    data->socketLockFd = -1;
    data->epoll_fd = -1;
    data->serverSource.type = SHM_EVENT_SERVER;
    data->serverSource.fd = -1;
    data->controlSource.type = SHM_EVENT_CONTROL;
    data->controlSource.fd = -1;
    data->nextClientId = 1;

    socket_path = (*env)->GetStringUTFChars(env, path, NULL);
    if (!socket_path)
        goto error;

    lock_path_length = snprintf(lock_path, sizeof(lock_path), "%s.lock",
                                socket_path);
    if (lock_path_length < 0 ||
        (size_t) lock_path_length >= sizeof(lock_path)) {
        ThrowSHMException("Socket lock path is too long.");
        goto error;
    }
    data->socketLockFd = open(lock_path, O_CREAT | O_RDWR | O_CLOEXEC, 0600);
    if (data->socketLockFd == -1 ||
        flock(data->socketLockFd, LOCK_EX | LOCK_NB) == -1) {
        ThrowSHMExceptionWithErrno("Failed to lock server socket path.");
        goto error;
    }

    server_fd = socket(AF_UNIX,
                       SOCK_STREAM | SOCK_NONBLOCK | SOCK_CLOEXEC, 0);
    if (server_fd == -1) {
        ThrowSHMExceptionWithErrno("Failed to create server socket.");
        goto error;
    }

    if (!prepare_socket_path(socket_path, socket_path_length)) {
        ThrowSHMExceptionWithErrno("Failed to prepare server socket path.");
        goto error;
    }

    memset(&server_addr, 0, sizeof(server_addr));
    server_addr.sun_family = AF_UNIX;
    memcpy(server_addr.sun_path, socket_path, socket_path_length + 1);
    address_length = (socklen_t) (offsetof(struct sockaddr_un, sun_path) +
                                  socket_path_length + 1);
    memcpy(data->socketPath, socket_path, socket_path_length + 1);
    if (bind(server_fd, (struct sockaddr *) &server_addr, address_length) == -1) {
        ThrowSHMExceptionWithErrno("Failed to bind server socket.");
        goto error;
    }

    if (lstat(data->socketPath, &path_stat) == -1) {
        ThrowSHMExceptionWithErrno("Failed to inspect bound server socket.");
        goto error;
    }
    if (!S_ISSOCK(path_stat.st_mode)) {
        errno = EAGAIN;
        ThrowSHMExceptionWithErrno("Bound server socket path was replaced.");
        goto error;
    }
    data->socketDevice = path_stat.st_dev;
    data->socketInode = path_stat.st_ino;
    data->socketBound = true;
    data->serverSource.fd = server_fd;

    (*env)->ReleaseStringUTFChars(env, path, socket_path);
    return (jlong) data;

error:
    unlink_server_socket(data);
    if (server_fd >= 0)
        close(server_fd);
    if (data && data->socketLockFd >= 0)
        close(data->socketLockFd);
    if (socket_path)
        (*env)->ReleaseStringUTFChars(env, path, socket_path);
    free(data);
    return 0;
}

JNIEXPORT jboolean JNICALL
Java_com_winfusion_core_shm_SHMServer_createEpollAndCtrl(JNIEnv *env, jobject thiz,
                                                         jlong handle) {
    SHMServerData *data = (SHMServerData *) handle;
    struct epoll_event event;
    int epoll_fd = -1;
    int control_fd = -1;

    if (!data || data->serverSource.fd < 0) {
        ThrowSHMException("Bad SHM server handle.");
        return false;
    }
    if (data->epoll_fd >= 0 || data->controlSource.fd >= 0) {
        ThrowSHMException("SHM server has been initialized already.");
        return false;
    }

    if (listen(data->serverSource.fd, MAX_SHM_CLIENTS) == -1) {
        ThrowSHMExceptionWithErrno("Failed to listen on server socket.");
        return false;
    }

    epoll_fd = epoll_create1(EPOLL_CLOEXEC);
    if (epoll_fd == -1) {
        ThrowSHMExceptionWithErrno("Failed to create epoll.");
        goto error;
    }

    control_fd = eventfd(0, EFD_NONBLOCK | EFD_CLOEXEC);
    if (control_fd == -1) {
        ThrowSHMExceptionWithErrno("Failed to create shutdown eventfd.");
        goto error;
    }

    data->controlSource.fd = control_fd;
    memset(&event, 0, sizeof(event));
    event.events = EPOLLIN;
    event.data.ptr = &data->controlSource;
    if (epoll_ctl(epoll_fd, EPOLL_CTL_ADD, control_fd, &event) == -1) {
        ThrowSHMExceptionWithErrno("Failed to add shutdown eventfd to epoll.");
        goto error;
    }

    memset(&event, 0, sizeof(event));
    event.events = EPOLLIN;
    event.data.ptr = &data->serverSource;
    if (epoll_ctl(epoll_fd, EPOLL_CTL_ADD,
                  data->serverSource.fd, &event) == -1) {
        ThrowSHMExceptionWithErrno("Failed to add server socket to epoll.");
        goto error;
    }

    data->epoll_fd = epoll_fd;
    LOGD(TAG, "SHM server listening at %s", data->socketPath);
    return true;

error:
    data->controlSource.fd = -1;
    if (control_fd >= 0)
        close(control_fd);
    if (epoll_fd >= 0)
        close(epoll_fd);
    return false;
}

JNIEXPORT void JNICALL
Java_com_winfusion_core_shm_SHMServer_epollLoop(JNIEnv *env, jobject thiz,
                                                jlong handle) {
    SHMServerData *data = (SHMServerData *) handle;
    struct epoll_event events[MAX_EPOLL_EVENT];
    SHMEventSource *source;
    SHMClientData *client;
    jclass clazz;
    jmethodID require_method;
    jmethodID closed_method;
    eventfd_t control_value;
    uint32_t event_flags;
    bool keep_client;
    bool running = true;
    int event_count;
    int control_result;
    int loop_errno = 0;

    if (!data || data->serverSource.fd < 0 || data->epoll_fd < 0 ||
        data->controlSource.fd < 0) {
        ThrowSHMException("Bad SHM server handle.");
        return;
    }

    clazz = (*env)->GetObjectClass(env, thiz);
    if (!clazz)
        return;
    require_method = (*env)->GetMethodID(env, clazz,
                                         SHM_REQUIRE_DRIVER_METHOD,
                                         SHM_REQUIRE_DRIVER_SIGNATURE);
    closed_method = (*env)->GetMethodID(env, clazz,
                                        SHM_CLIENT_CLOSED_METHOD,
                                        SHM_CLIENT_CLOSED_SIGNATURE);
    if (!require_method || !closed_method) {
        if ((*env)->ExceptionCheck(env))
            (*env)->ExceptionClear(env);
        (*env)->DeleteLocalRef(env, clazz);
        ThrowSHMException("Failed to resolve SHM server callbacks.");
        return;
    }

    LOGD(TAG, "SHM epoll loop started.");
    while (running) {
        event_count = epoll_wait(data->epoll_fd, events,
                                 MAX_EPOLL_EVENT, -1);
        if (event_count == -1) {
            if (errno == EINTR)
                continue;
            loop_errno = errno;
            break;
        }

        for (int i = 0; i < event_count; i++) {
            source = events[i].data.ptr;
            if (!source || source->type != SHM_EVENT_CONTROL)
                continue;
            do {
                control_result = eventfd_read(source->fd, &control_value);
            } while (control_result == -1 && errno == EINTR);
            if (control_result == -1 && errno != EAGAIN &&
                errno != EWOULDBLOCK)
                LOGE(TAG, "Failed to read shutdown eventfd: %s", strerror(errno));
            running = false;
            break;
        }
        if (!running)
            break;

        for (int i = 0; i < event_count && running; i++) {
            source = events[i].data.ptr;
            if (!source || source->type == SHM_EVENT_CONTROL)
                continue;
            event_flags = events[i].events;

            if (source->type == SHM_EVENT_SERVER) {
                if (!accept_clients(data)) {
                    loop_errno = errno;
                    running = false;
                }
                continue;
            }

            client = (SHMClientData *) source;
            keep_client = true;
            if (event_flags & EPOLLIN)
                keep_client = read_client(env, thiz, require_method, client);
            if (keep_client && event_flags & EPOLLOUT)
                keep_client = flush_client_fd(data, client);
            if (event_flags & (EPOLLERR | EPOLLHUP | EPOLLRDHUP))
                keep_client = false;
            if (!keep_client)
                close_client(data, client, env, thiz, closed_method, true);
        }
    }

    close_all_clients(data, env, thiz, closed_method, true);
    (*env)->DeleteLocalRef(env, clazz);
    LOGD(TAG, "Epoll loop end.");

    if (loop_errno) {
        errno = loop_errno;
        ThrowSHMExceptionWithErrno("Failed to wait for SHM events.");
    }
}

JNIEXPORT void JNICALL
Java_com_winfusion_core_shm_SHMServer_sendEpollShutDown(JNIEnv *env, jobject thiz,
                                                        jlong handle) {
    SHMServerData *data = (SHMServerData *) handle;

    if (!data || data->controlSource.fd < 0)
        return;
    while (eventfd_write(data->controlSource.fd,
                         EPOLL_CTRL_SHUTDOWN) == -1) {
        if (errno == EINTR)
            continue;
        if (errno != EAGAIN)
            LOGE(TAG, "Failed to send epoll shutdown: %s", strerror(errno));
        break;
    }
}

JNIEXPORT void JNICALL
Java_com_winfusion_core_shm_SHMServer_doClean(JNIEnv *env, jobject thiz,
                                              jlong handle) {
    SHMServerData *data = (SHMServerData *) handle;
    SHMClientData *client;

    if (!data)
        return;

    while (data->clients) {
        client = data->clients;
        data->clients = client->next;
        if (client->source.fd >= 0)
            close(client->source.fd);
        if (client->pendingFd >= 0)
            close(client->pendingFd);
        free(client);
    }
    data->clientCount = 0;

    if (data->epoll_fd >= 0)
        close(data->epoll_fd);
    if (data->controlSource.fd >= 0)
        close(data->controlSource.fd);
    if (data->serverSource.fd >= 0)
        close(data->serverSource.fd);
    unlink_server_socket(data);
    if (data->socketLockFd >= 0)
        close(data->socketLockFd);
    free(data);
}

JNIEXPORT void JNICALL
Java_com_winfusion_core_shm_SHMServer_sendSharedMemoryToClient(
        JNIEnv *env, jobject thiz, jlong handle, jlong client_id, jint mem_fd) {
    SHMServerData *data = (SHMServerData *) handle;
    SHMClientData *client;

    if (!data) {
        ThrowSHMException("Bad SHM server handle.");
        return;
    }
    client = find_client(data, (uint64_t) client_id);
    if (!client) {
        ThrowSHMException("Unknown SHM client: %lld.", (long long) client_id);
        return;
    }
    if (mem_fd < 0 || fcntl(mem_fd, F_GETFD) == -1) {
        ThrowSHMExceptionWithErrno("Invalid shared memory fd: %d.", mem_fd);
        return;
    }
    if (!queue_client_fd(data, client, mem_fd))
        ThrowSHMExceptionWithErrno(
                "Failed to queue shared memory fd %d for client %lld.",
                mem_fd, (long long) client_id);
}
