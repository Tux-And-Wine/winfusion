#include <shm/drivers/task_manager_driver.h>

#include <errno.h>
#include <pthread.h>
#include <stdlib.h>
#include <string.h>

#define TASK_MANAGER_IPC_HELLO_SIZE UINT32_C(16)
#define TASK_MANAGER_IPC_PROCESS_SIZE UINT32_C(88)
#define TASK_MANAGER_IPC_KILL_SIZE UINT32_C(72)
#define TASK_MANAGER_IPC_AFFINITY_SIZE UINT32_C(72)
#define TASK_MANAGER_IPC_EXEC_SIZE UINT32_C(128)
#define TASK_MANAGER_IPC_BRING_SIZE UINT32_C(72)
#define TASK_MANAGER_IPC_STATUS_SIZE UINT32_C(16)
#define TASK_MANAGER_IPC_LIST_DONE_SIZE UINT32_C(8)
#define TASK_MANAGER_IPC_SERVER_POLL_NS UINT64_C(100000000)

_Static_assert(sizeof(TaskManagerIPCProcess) == TASK_MANAGER_IPC_PROCESS_SIZE,
               "TaskManagerIPCProcess size");
_Static_assert(sizeof(TaskManagerIPCKill) == TASK_MANAGER_IPC_KILL_SIZE,
               "TaskManagerIPCKill size");
_Static_assert(sizeof(TaskManagerIPCAffinity) == TASK_MANAGER_IPC_AFFINITY_SIZE,
               "TaskManagerIPCAffinity size");
_Static_assert(sizeof(TaskManagerIPCExec) == TASK_MANAGER_IPC_EXEC_SIZE,
               "TaskManagerIPCExec size");
_Static_assert(sizeof(TaskManagerIPCBringFront) == TASK_MANAGER_IPC_BRING_SIZE,
               "TaskManagerIPCBringFront size");

struct TaskManagerIPCClient {
    SHMRingRegion *ring;
    SHMClient *transport;
    pthread_mutex_t mutex;
    uint64_t nextSerial;
    uint64_t expectedSerial;
    uint64_t session;
    uint32_t capabilities;
    uint32_t closed;
    bool ownsRing;
    bool helloReceived;
};

struct TaskManagerIPCServer {
    SHMRingRegion *ring;
    TaskManagerIPCSink sink;
    void *userData;
    pthread_mutex_t mutex;
    uint64_t expectedSerial;
    uint64_t nextSerial;
    uint64_t session;
    uint32_t capabilities;
    uint32_t stopping;
    uint32_t closed;
    bool helloReceived;
    bool sinkClosed;
};

static void put_u16(uint8_t *target, uint16_t value) {
    target[0] = (uint8_t) value;
    target[1] = (uint8_t) (value >> 8);
}

static uint16_t get_u16(const uint8_t *source) {
    return (uint16_t) source[0] | ((uint16_t) source[1] << 8);
}

static void put_u32(uint8_t *target, uint32_t value) {
    target[0] = (uint8_t) value;
    target[1] = (uint8_t) (value >> 8);
    target[2] = (uint8_t) (value >> 16);
    target[3] = (uint8_t) (value >> 24);
}

static uint32_t get_u32(const uint8_t *source) {
    return (uint32_t) source[0] |
           ((uint32_t) source[1] << 8) |
           ((uint32_t) source[2] << 16) |
           ((uint32_t) source[3] << 24);
}

static void put_u64(uint8_t *target, uint64_t value) {
    for (int i = 0; i < 8; i++)
        target[i] = (uint8_t) (value >> (i * 8));
}

static uint64_t get_u64(const uint8_t *source) {
    uint64_t value = 0;

    for (int i = 0; i < 8; i++)
        value |= (uint64_t) source[i] << (i * 8);
    return value;
}

static void copy_name(char *target, size_t targetSize, const char *source) {
    size_t length = 0;

    if (!target || !targetSize)
        return;
    if (source) {
        while (source[length] && length + 1 < targetSize)
            length++;
        memcpy(target, source, length);
    }
    memset(target + length, 0, targetSize - length);
}

static TaskManagerIPCResult map_ring_result(SHMRingResult result) {
    switch (result) {
        case SHM_RING_OK:
            return TASK_MANAGER_IPC_OK;
        case SHM_RING_WOULD_BLOCK:
            return TASK_MANAGER_IPC_WOULD_BLOCK;
        case SHM_RING_BUSY:
            return TASK_MANAGER_IPC_BUSY;
        case SHM_RING_TIMED_OUT:
            return TASK_MANAGER_IPC_TIMED_OUT;
        case SHM_RING_DISCONNECTED:
            return TASK_MANAGER_IPC_DISCONNECTED;
        case SHM_RING_PROTOCOL_ERROR:
            return TASK_MANAGER_IPC_PROTOCOL_ERROR;
        case SHM_RING_INVALID_ARGUMENT:
            return TASK_MANAGER_IPC_INVALID_ARGUMENT;
        case SHM_RING_SYSTEM_ERROR:
        default:
            return TASK_MANAGER_IPC_SYSTEM_ERROR;
    }
}

bool task_manager_ipc_region_size(size_t *size_out) {
    return shm_ring_region_size(TASK_MANAGER_IPC_RING_CAPACITY, size_out);
}

static TaskManagerIPCResult client_hello(TaskManagerIPCClient *client,
                                         uint64_t timeout_ns) {
    SHMRingEvent request;
    SHMRingEvent reply;
    TaskManagerIPCResult result;

    memset(&request, 0, sizeof(request));
    request.opcode = TASK_MANAGER_IPC_OPCODE_HELLO;
    request.payloadSize = TASK_MANAGER_IPC_HELLO_SIZE;
    request.serial = 1;
    put_u32(request.payload, TASK_MANAGER_IPC_MAGIC);
    put_u16(request.payload + 4, TASK_MANAGER_IPC_VERSION_MAJOR);
    put_u16(request.payload + 6, TASK_MANAGER_IPC_VERSION_MINOR);
    put_u32(request.payload + 8, TASK_MANAGER_IPC_CAPS_V1);
    put_u32(request.payload + 12, TASK_MANAGER_IPC_CAPS_V1);

    result = map_ring_result(shm_ring_send(client->ring, &request, timeout_ns));
    if (result != TASK_MANAGER_IPC_OK)
        return result;
    result = map_ring_result(shm_ring_receive(client->ring, &reply, timeout_ns));
    if (result != TASK_MANAGER_IPC_OK)
        return result;
    if (reply.opcode != TASK_MANAGER_IPC_OPCODE_HELLO ||
        reply.flags != SHM_RING_EVENT_REPLY || reply.serial != 1 ||
        !reply.objectId || reply.payloadSize != TASK_MANAGER_IPC_HELLO_SIZE ||
        get_u32(reply.payload) != TASK_MANAGER_IPC_MAGIC ||
        get_u16(reply.payload + 4) != TASK_MANAGER_IPC_VERSION_MAJOR ||
        get_u16(reply.payload + 6) != TASK_MANAGER_IPC_VERSION_MINOR)
        return TASK_MANAGER_IPC_PROTOCOL_ERROR;

    client->nextSerial = 2;
    client->expectedSerial = 1;
    client->session = reply.objectId;
    client->capabilities = get_u32(reply.payload + 8);
    client->helloReceived = true;
    return TASK_MANAGER_IPC_OK;
}

TaskManagerIPCResult task_manager_ipc_client_attach(
        TaskManagerIPCClient **client_out, SHMRingRegion *ring,
        uint64_t timeout_ns) {
    TaskManagerIPCClient *client;
    TaskManagerIPCResult result;

    if (!client_out || !ring)
        return TASK_MANAGER_IPC_INVALID_ARGUMENT;
    *client_out = NULL;
    result = map_ring_result(shm_ring_wait_peer_ready(ring, timeout_ns));
    if (result != TASK_MANAGER_IPC_OK)
        return result;
    client = calloc(1, sizeof(*client));
    if (!client)
        return TASK_MANAGER_IPC_SYSTEM_ERROR;
    if (pthread_mutex_init(&client->mutex, NULL)) {
        free(client);
        return TASK_MANAGER_IPC_SYSTEM_ERROR;
    }
    client->ring = ring;
    result = client_hello(client, timeout_ns);
    if (result != TASK_MANAGER_IPC_OK) {
        shm_ring_close(ring, TASK_MANAGER_IPC_CLOSE_PROTOCOL);
        pthread_mutex_destroy(&client->mutex);
        free(client);
        return result;
    }
    *client_out = client;
    return TASK_MANAGER_IPC_OK;
}

TaskManagerIPCResult task_manager_ipc_client_connect_from_env(
        TaskManagerIPCClient **client_out, uint64_t timeout_ns) {
    TaskManagerIPCClient *client = NULL;
    SHMClient *transport = NULL;
    SHMRingRegion *ring = NULL;
    TaskManagerIPCResult result = TASK_MANAGER_IPC_SYSTEM_ERROR;
    size_t region_size;

    if (!client_out || !task_manager_ipc_region_size(&region_size))
        return TASK_MANAGER_IPC_INVALID_ARGUMENT;
    *client_out = NULL;
    transport = shm_client_create();
    if (!transport)
        return TASK_MANAGER_IPC_SYSTEM_ERROR;
    if (!shm_client_connect_from_env(transport, TASK_MANAGER_IPC_CLIENT_TYPE,
                                     region_size))
        goto error;
    result = map_ring_result(
            shm_ring_client_attach_from_shm_client(&ring, transport));
    if (result != TASK_MANAGER_IPC_OK)
        goto error;
    result = task_manager_ipc_client_attach(&client, ring, timeout_ns);
    if (result != TASK_MANAGER_IPC_OK)
        goto error;
    client->transport = transport;
    client->ownsRing = true;
    *client_out = client;
    return TASK_MANAGER_IPC_OK;

error:
    if (ring) {
        shm_ring_close(ring, TASK_MANAGER_IPC_CLOSE_PROTOCOL);
        shm_ring_detach(ring);
    }
    shm_client_try_disconnect(transport);
    shm_client_try_destroy(transport);
    return result;
}

static TaskManagerIPCResult client_send_one_way(
        TaskManagerIPCClient *client, uint32_t opcode, const void *payload,
        uint32_t payload_size, uint64_t timeout_ns) {
    SHMRingEvent event;
    TaskManagerIPCResult result;

    if (!client || (!payload && payload_size) ||
        payload_size > SHM_RING_EVENT_PAYLOAD_SIZE)
        return TASK_MANAGER_IPC_INVALID_ARGUMENT;
    if (pthread_mutex_lock(&client->mutex))
        return TASK_MANAGER_IPC_SYSTEM_ERROR;
    if (__atomic_load_n(&client->closed, __ATOMIC_ACQUIRE)) {
        pthread_mutex_unlock(&client->mutex);
        return TASK_MANAGER_IPC_DISCONNECTED;
    }
    memset(&event, 0, sizeof(event));
    event.opcode = opcode;
    event.flags = SHM_RING_EVENT_ONE_WAY;
    event.payloadSize = payload_size;
    event.serial = client->nextSerial;
    event.objectId = client->session;
    if (payload_size)
        memcpy(event.payload, payload, payload_size);
    result = map_ring_result(shm_ring_send(client->ring, &event, timeout_ns));
    if (result == TASK_MANAGER_IPC_OK)
        client->nextSerial++;
    pthread_mutex_unlock(&client->mutex);
    return result;
}

TaskManagerIPCResult task_manager_ipc_client_publish_process(
        TaskManagerIPCClient *client, const TaskManagerIPCProcess *process,
        uint32_t index, uint32_t count, uint64_t timeout_ns) {
    uint8_t payload[TASK_MANAGER_IPC_PROCESS_SIZE + 8];

    if (!client || !process || count == 0 || index >= count ||
        count > TASK_MANAGER_IPC_MAX_PROCESSES)
        return TASK_MANAGER_IPC_INVALID_ARGUMENT;
    memset(payload, 0, sizeof(payload));
    put_u32(payload, index);
    put_u32(payload + 4, count);
    put_u32(payload + 8, process->pid);
    put_u32(payload + 12, process->affinityMask);
    put_u64(payload + 16, process->memoryUsage);
    put_u32(payload + 24, process->wow64Process);
    put_u32(payload + 28, process->reserved);
    memcpy(payload + 32, process->name, TASK_MANAGER_IPC_NAME_SIZE);
    return client_send_one_way(client, TASK_MANAGER_IPC_OPCODE_PROCESS, payload,
                               TASK_MANAGER_IPC_PROCESS_SIZE + 8, timeout_ns);
}

TaskManagerIPCResult task_manager_ipc_client_list_done(
        TaskManagerIPCClient *client, uint32_t count, uint64_t timeout_ns) {
    uint8_t payload[TASK_MANAGER_IPC_LIST_DONE_SIZE];

    if (!client || count > TASK_MANAGER_IPC_MAX_PROCESSES)
        return TASK_MANAGER_IPC_INVALID_ARGUMENT;
    memset(payload, 0, sizeof(payload));
    put_u32(payload, count);
    return client_send_one_way(client, TASK_MANAGER_IPC_OPCODE_LIST_DONE, payload,
                               TASK_MANAGER_IPC_LIST_DONE_SIZE, timeout_ns);
}

TaskManagerIPCResult task_manager_ipc_client_receive_command(
        TaskManagerIPCClient *client, SHMRingEvent *event_out,
        uint64_t timeout_ns) {
    TaskManagerIPCResult result;

    if (!client || !event_out)
        return TASK_MANAGER_IPC_INVALID_ARGUMENT;
    if (pthread_mutex_lock(&client->mutex))
        return TASK_MANAGER_IPC_SYSTEM_ERROR;
    if (__atomic_load_n(&client->closed, __ATOMIC_ACQUIRE)) {
        pthread_mutex_unlock(&client->mutex);
        return TASK_MANAGER_IPC_DISCONNECTED;
    }
    result = map_ring_result(shm_ring_receive(client->ring, event_out, timeout_ns));
    if (result == TASK_MANAGER_IPC_OK) {
        if (event_out->objectId != client->session ||
            event_out->flags != SHM_RING_EVENT_ONE_WAY ||
            event_out->serial != client->expectedSerial) {
            result = TASK_MANAGER_IPC_PROTOCOL_ERROR;
        } else {
            client->expectedSerial++;
        }
    }
    if (result == TASK_MANAGER_IPC_DISCONNECTED ||
        result == TASK_MANAGER_IPC_PROTOCOL_ERROR)
        __atomic_store_n(&client->closed, 1, __ATOMIC_RELEASE);
    pthread_mutex_unlock(&client->mutex);
    return result;
}

TaskManagerIPCResult task_manager_ipc_client_close(
        TaskManagerIPCClient *client, uint64_t timeout_ns) {
    TaskManagerIPCResult result;

    if (!client)
        return TASK_MANAGER_IPC_INVALID_ARGUMENT;
    result = client_send_one_way(client, TASK_MANAGER_IPC_OPCODE_CLOSE, NULL, 0,
                                 timeout_ns);
    shm_ring_close(client->ring, TASK_MANAGER_IPC_CLOSE_NORMAL);
    __atomic_store_n(&client->closed, 1, __ATOMIC_RELEASE);
    return result == TASK_MANAGER_IPC_DISCONNECTED ? TASK_MANAGER_IPC_OK : result;
}

void task_manager_ipc_client_destroy(TaskManagerIPCClient *client) {
    if (!client)
        return;
    if (client->ownsRing && client->ring) {
        shm_ring_close(client->ring, TASK_MANAGER_IPC_CLOSE_SHUTDOWN);
        shm_ring_detach(client->ring);
    }
    if (client->transport) {
        shm_client_try_disconnect(client->transport);
        shm_client_try_destroy(client->transport);
    }
    pthread_mutex_destroy(&client->mutex);
    free(client);
}

static void server_close_sink(TaskManagerIPCServer *server) {
    if (!server->sinkClosed) {
        server->sinkClosed = true;
        if (server->sink.closed)
            server->sink.closed(server->userData);
    }
}

static TaskManagerIPCResult server_protocol_error(TaskManagerIPCServer *server) {
    shm_ring_close(server->ring, TASK_MANAGER_IPC_CLOSE_PROTOCOL);
    __atomic_store_n(&server->closed, 1, __ATOMIC_RELEASE);
    return TASK_MANAGER_IPC_PROTOCOL_ERROR;
}

static TaskManagerIPCResult server_handle_hello(TaskManagerIPCServer *server,
                                                const SHMRingEvent *request) {
    SHMRingEvent reply;
    TaskManagerIPCResult result;
    uint32_t offered;
    uint32_t required;
    uint32_t capabilities;

    if (server->helloReceived || request->flags || request->serial != 1 ||
        request->objectId ||
        request->payloadSize != TASK_MANAGER_IPC_HELLO_SIZE ||
        get_u32(request->payload) != TASK_MANAGER_IPC_MAGIC ||
        get_u16(request->payload + 4) != TASK_MANAGER_IPC_VERSION_MAJOR ||
        get_u16(request->payload + 6) > TASK_MANAGER_IPC_VERSION_MINOR)
        return server_protocol_error(server);

    offered = get_u32(request->payload + 8);
    required = get_u32(request->payload + 12);
    capabilities = offered & TASK_MANAGER_IPC_CAPS_V1;
    if (required & ~capabilities)
        return server_protocol_error(server);

    memset(&reply, 0, sizeof(reply));
    reply.opcode = TASK_MANAGER_IPC_OPCODE_HELLO;
    reply.flags = SHM_RING_EVENT_REPLY;
    reply.payloadSize = TASK_MANAGER_IPC_HELLO_SIZE;
    reply.serial = request->serial;
    reply.objectId = server->session;
    put_u32(reply.payload, TASK_MANAGER_IPC_MAGIC);
    put_u16(reply.payload + 4, TASK_MANAGER_IPC_VERSION_MAJOR);
    put_u16(reply.payload + 6, TASK_MANAGER_IPC_VERSION_MINOR);
    put_u32(reply.payload + 8, capabilities);
    put_u32(reply.payload + 12, TASK_MANAGER_IPC_MAX_PROCESSES);
    result = map_ring_result(shm_ring_send(server->ring, &reply,
                                           TASK_MANAGER_IPC_TIMEOUT_INFINITE));
    if (result != TASK_MANAGER_IPC_OK)
        return result;
    server->capabilities = capabilities;
    server->expectedSerial = 2;
    server->nextSerial = 1;
    server->helloReceived = true;
    return TASK_MANAGER_IPC_OK;
}

static TaskManagerIPCResult server_validate_request(
        TaskManagerIPCServer *server, const SHMRingEvent *request) {
    if (!server->helloReceived || request->objectId != server->session ||
        request->serial == UINT64_MAX ||
        request->serial != server->expectedSerial ||
        request->flags != SHM_RING_EVENT_ONE_WAY)
        return server_protocol_error(server);
    server->expectedSerial++;
    return TASK_MANAGER_IPC_OK;
}

static TaskManagerIPCResult server_handle_request(
        TaskManagerIPCServer *server, const SHMRingEvent *request) {
    TaskManagerIPCProcess process;
    TaskManagerIPCResult result;
    uint32_t index;
    uint32_t count;

    if (request->opcode == TASK_MANAGER_IPC_OPCODE_HELLO) {
        if (pthread_mutex_lock(&server->mutex))
            return TASK_MANAGER_IPC_SYSTEM_ERROR;
        result = server_handle_hello(server, request);
        pthread_mutex_unlock(&server->mutex);
        return result;
    }
    result = server_validate_request(server, request);
    if (result != TASK_MANAGER_IPC_OK)
        return result;

    switch (request->opcode) {
        case TASK_MANAGER_IPC_OPCODE_PROCESS:
            if (!(server->capabilities & TASK_MANAGER_IPC_CAP_LIST) ||
                request->payloadSize != TASK_MANAGER_IPC_PROCESS_SIZE + 8)
                return server_protocol_error(server);
            index = get_u32(request->payload);
            count = get_u32(request->payload + 4);
            if (!count || count > TASK_MANAGER_IPC_MAX_PROCESSES || index >= count)
                return server_protocol_error(server);
            memset(&process, 0, sizeof(process));
            process.pid = get_u32(request->payload + 8);
            process.affinityMask = get_u32(request->payload + 12);
            process.memoryUsage = get_u64(request->payload + 16);
            process.wow64Process = get_u32(request->payload + 24);
            process.reserved = get_u32(request->payload + 28);
            memcpy(process.name, request->payload + 32, TASK_MANAGER_IPC_NAME_SIZE);
            process.name[TASK_MANAGER_IPC_NAME_SIZE - 1] = '\0';
            if (server->sink.process)
                server->sink.process(server->userData, &process, index, count);
            return TASK_MANAGER_IPC_OK;
        case TASK_MANAGER_IPC_OPCODE_LIST_DONE:
            if (!(server->capabilities & TASK_MANAGER_IPC_CAP_LIST) ||
                request->payloadSize != TASK_MANAGER_IPC_LIST_DONE_SIZE)
                return server_protocol_error(server);
            count = get_u32(request->payload);
            if (count > TASK_MANAGER_IPC_MAX_PROCESSES)
                return server_protocol_error(server);
            if (server->sink.list_done)
                server->sink.list_done(server->userData, count);
            return TASK_MANAGER_IPC_OK;
        case TASK_MANAGER_IPC_OPCODE_CLOSE:
            if (request->payloadSize)
                return server_protocol_error(server);
            server_close_sink(server);
            __atomic_store_n(&server->closed, 1, __ATOMIC_RELEASE);
            shm_ring_close(server->ring, TASK_MANAGER_IPC_CLOSE_NORMAL);
            return TASK_MANAGER_IPC_OK;
        default:
            return server_protocol_error(server);
    }
}

TaskManagerIPCResult task_manager_ipc_server_create(
        TaskManagerIPCServer **server_out, SHMRingRegion *ring,
        const TaskManagerIPCSink *sink, void *user_data) {
    TaskManagerIPCServer *server;

    if (!server_out || !ring || !sink)
        return TASK_MANAGER_IPC_INVALID_ARGUMENT;
    *server_out = NULL;
    server = calloc(1, sizeof(*server));
    if (!server)
        return TASK_MANAGER_IPC_SYSTEM_ERROR;
    if (pthread_mutex_init(&server->mutex, NULL)) {
        free(server);
        return TASK_MANAGER_IPC_SYSTEM_ERROR;
    }
    server->ring = ring;
    server->sink = *sink;
    server->userData = user_data;
    server->expectedSerial = 1;
    server->nextSerial = 1;
    server->session = shm_ring_generation(ring);
    if (!server->session) {
        pthread_mutex_destroy(&server->mutex);
        free(server);
        return TASK_MANAGER_IPC_PROTOCOL_ERROR;
    }
    *server_out = server;
    return TASK_MANAGER_IPC_OK;
}

static TaskManagerIPCResult server_terminal_result(
        TaskManagerIPCServer *server, TaskManagerIPCResult result) {
    shm_ring_close(server->ring,
                   result == TASK_MANAGER_IPC_PROTOCOL_ERROR ?
                   TASK_MANAGER_IPC_CLOSE_PROTOCOL :
                   TASK_MANAGER_IPC_CLOSE_INTERNAL);
    __atomic_store_n(&server->closed, 1, __ATOMIC_RELEASE);
    server_close_sink(server);
    return result;
}

TaskManagerIPCResult task_manager_ipc_server_run(TaskManagerIPCServer *server) {
    SHMRingEvent request;
    TaskManagerIPCResult result;

    if (!server)
        return TASK_MANAGER_IPC_INVALID_ARGUMENT;
    while (!__atomic_load_n(&server->stopping, __ATOMIC_ACQUIRE) &&
           !__atomic_load_n(&server->closed, __ATOMIC_ACQUIRE)) {
        result = map_ring_result(shm_ring_receive(
                server->ring, &request, TASK_MANAGER_IPC_SERVER_POLL_NS));
        if (result == TASK_MANAGER_IPC_TIMED_OUT)
            continue;
        if (result == TASK_MANAGER_IPC_DISCONNECTED)
            break;
        if (result != TASK_MANAGER_IPC_OK)
            return server_terminal_result(server, result);
        result = server_handle_request(server, &request);
        if (result != TASK_MANAGER_IPC_OK)
            return server_terminal_result(server, result);
    }
    server_close_sink(server);
    return TASK_MANAGER_IPC_OK;
}

static TaskManagerIPCResult server_send_command(
        TaskManagerIPCServer *server, uint32_t opcode, const void *payload,
        uint32_t payload_size) {
    SHMRingEvent event;
    TaskManagerIPCResult result;

    if (!server)
        return TASK_MANAGER_IPC_INVALID_ARGUMENT;
    if (pthread_mutex_lock(&server->mutex))
        return TASK_MANAGER_IPC_SYSTEM_ERROR;
    if (!server->helloReceived ||
        __atomic_load_n(&server->closed, __ATOMIC_ACQUIRE) ||
        __atomic_load_n(&server->stopping, __ATOMIC_ACQUIRE)) {
        pthread_mutex_unlock(&server->mutex);
        return TASK_MANAGER_IPC_DISCONNECTED;
    }
    memset(&event, 0, sizeof(event));
    event.opcode = opcode;
    event.flags = SHM_RING_EVENT_ONE_WAY;
    event.payloadSize = payload_size;
    event.serial = server->nextSerial;
    event.objectId = server->session;
    if (payload_size)
        memcpy(event.payload, payload, payload_size);
    result = map_ring_result(shm_ring_send(server->ring, &event,
                                           TASK_MANAGER_IPC_TIMEOUT_INFINITE));
    if (result == TASK_MANAGER_IPC_OK)
        server->nextSerial++;
    pthread_mutex_unlock(&server->mutex);
    return result;
}

TaskManagerIPCResult task_manager_ipc_server_kill(
        TaskManagerIPCServer *server, const TaskManagerIPCKill *kill) {
    uint8_t payload[TASK_MANAGER_IPC_KILL_SIZE];

    if (!server || !kill ||
        (kill->mode != TASK_MANAGER_IPC_KILL_BY_PID &&
         kill->mode != TASK_MANAGER_IPC_KILL_BY_NAME))
        return TASK_MANAGER_IPC_INVALID_ARGUMENT;
    if (!(server->capabilities & TASK_MANAGER_IPC_CAP_KILL) && server->helloReceived)
        return TASK_MANAGER_IPC_INVALID_ARGUMENT;
    memset(payload, 0, sizeof(payload));
    put_u32(payload, kill->mode);
    put_u32(payload + 4, kill->pid);
    copy_name((char *) (payload + 8), TASK_MANAGER_IPC_NAME_SIZE, kill->name);
    return server_send_command(server, TASK_MANAGER_IPC_OPCODE_KILL, payload,
                               TASK_MANAGER_IPC_KILL_SIZE);
}

TaskManagerIPCResult task_manager_ipc_server_exec(
        TaskManagerIPCServer *server, const TaskManagerIPCExec *exec) {
    uint8_t payload[TASK_MANAGER_IPC_EXEC_SIZE];

    if (!server || !exec || !exec->command[0])
        return TASK_MANAGER_IPC_INVALID_ARGUMENT;
    memset(payload, 0, sizeof(payload));
    copy_name((char *) payload, TASK_MANAGER_IPC_NAME_SIZE, exec->command);
    copy_name((char *) (payload + TASK_MANAGER_IPC_NAME_SIZE),
              TASK_MANAGER_IPC_NAME_SIZE, exec->parameters);
    return server_send_command(server, TASK_MANAGER_IPC_OPCODE_EXEC, payload,
                               TASK_MANAGER_IPC_EXEC_SIZE);
}

TaskManagerIPCResult task_manager_ipc_server_affinity(
        TaskManagerIPCServer *server, const TaskManagerIPCAffinity *affinity) {
    uint8_t payload[TASK_MANAGER_IPC_AFFINITY_SIZE];

    if (!server || !affinity)
        return TASK_MANAGER_IPC_INVALID_ARGUMENT;
    memset(payload, 0, sizeof(payload));
    put_u32(payload, affinity->pid);
    put_u32(payload + 4, affinity->affinityMask);
    copy_name((char *) (payload + 8), TASK_MANAGER_IPC_NAME_SIZE, affinity->name);
    return server_send_command(server, TASK_MANAGER_IPC_OPCODE_AFFINITY, payload,
                               TASK_MANAGER_IPC_AFFINITY_SIZE);
}

TaskManagerIPCResult task_manager_ipc_server_bring_front(
        TaskManagerIPCServer *server, const TaskManagerIPCBringFront *bring) {
    uint8_t payload[TASK_MANAGER_IPC_BRING_SIZE];

    if (!server || !bring || !bring->name[0])
        return TASK_MANAGER_IPC_INVALID_ARGUMENT;
    memset(payload, 0, sizeof(payload));
    copy_name((char *) payload, TASK_MANAGER_IPC_NAME_SIZE, bring->name);
    put_u64(payload + TASK_MANAGER_IPC_NAME_SIZE, bring->windowHandle);
    return server_send_command(server, TASK_MANAGER_IPC_OPCODE_BRING_FRONT, payload,
                               TASK_MANAGER_IPC_BRING_SIZE);
}

void task_manager_ipc_server_stop(TaskManagerIPCServer *server) {
    if (!server)
        return;
    __atomic_store_n(&server->stopping, 1, __ATOMIC_RELEASE);
    shm_ring_close(server->ring, TASK_MANAGER_IPC_CLOSE_SHUTDOWN);
}

void task_manager_ipc_server_destroy(TaskManagerIPCServer *server) {
    if (!server)
        return;
    server_close_sink(server);
    pthread_mutex_destroy(&server->mutex);
    free(server);
}
