#include <shm/drivers/game_controller_driver.h>

#include <pthread.h>
#include <stdlib.h>
#include <string.h>

#define GAME_CONTROLLER_IPC_HELLO_SIZE UINT32_C(16)
#define GAME_CONTROLLER_IPC_STATE_SIZE UINT32_C(40)
#define GAME_CONTROLLER_IPC_RUMBLE_SIZE UINT32_C(16)
#define GAME_CONTROLLER_IPC_SERVER_POLL_NS UINT64_C(100000000)

typedef char GameControllerIPCStateSize[
        sizeof(GameControllerIPCState) == GAME_CONTROLLER_IPC_STATE_SIZE ? 1 : -1];
typedef char GameControllerIPCRumbleSize[
        sizeof(GameControllerIPCRumble) == GAME_CONTROLLER_IPC_RUMBLE_SIZE ? 1 : -1];

struct GameControllerIPCClient {
    SHMRingRegion *ring;
    SHMClient *transport;
    pthread_mutex_t sendMutex;
    pthread_mutex_t receiveMutex;
    uint64_t nextSerial;
    uint64_t nextStateSerial;
    uint64_t session;
    uint32_t capabilities;
    uint32_t closed;
    bool ownsRing;
};

struct GameControllerIPCServer {
    SHMRingRegion *ring;
    GameControllerIPCSink sink;
    void *userData;
    pthread_mutex_t mutex;
    GameControllerIPCState states[GAME_CONTROLLER_IPC_MAX_CONTROLLERS];
    bool hasState[GAME_CONTROLLER_IPC_MAX_CONTROLLERS];
    bool dirtyState[GAME_CONTROLLER_IPC_MAX_CONTROLLERS];
    uint64_t expectedSerial;
    uint64_t nextStateSerial;
    uint32_t nextPendingController;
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
    int i;

    for (i = 0; i < 8; i++)
        target[i] = (uint8_t) (value >> (i * 8));
}

static uint64_t get_u64(const uint8_t *source) {
    uint64_t value = 0;
    int i;

    for (i = 0; i < 8; i++)
        value |= (uint64_t) source[i] << (i * 8);
    return value;
}

static GameControllerIPCResult map_ring_result(SHMRingResult result) {
    switch (result) {
        case SHM_RING_OK:
            return GAME_CONTROLLER_IPC_OK;
        case SHM_RING_WOULD_BLOCK:
            return GAME_CONTROLLER_IPC_WOULD_BLOCK;
        case SHM_RING_BUSY:
            return GAME_CONTROLLER_IPC_BUSY;
        case SHM_RING_TIMED_OUT:
            return GAME_CONTROLLER_IPC_TIMED_OUT;
        case SHM_RING_DISCONNECTED:
            return GAME_CONTROLLER_IPC_DISCONNECTED;
        case SHM_RING_PROTOCOL_ERROR:
            return GAME_CONTROLLER_IPC_PROTOCOL_ERROR;
        case SHM_RING_INVALID_ARGUMENT:
            return GAME_CONTROLLER_IPC_INVALID_ARGUMENT;
        case SHM_RING_SYSTEM_ERROR:
            return GAME_CONTROLLER_IPC_SYSTEM_ERROR;
    }
    return GAME_CONTROLLER_IPC_SYSTEM_ERROR;
}

static bool state_valid(const GameControllerIPCState *state) {
    return state && state->controllerId < GAME_CONTROLLER_IPC_MAX_CONTROLLERS &&
           state->connected <= 1 && state->hat <= 8;
}

static bool rumble_valid(const GameControllerIPCRumble *rumble) {
    return rumble &&
           rumble->controllerId < GAME_CONTROLLER_IPC_MAX_CONTROLLERS;
}

bool game_controller_ipc_region_size(size_t *size_out) {
    return shm_ring_region_size(GAME_CONTROLLER_IPC_RING_CAPACITY, size_out);
}

static GameControllerIPCResult client_terminal_result(
        GameControllerIPCClient *client, GameControllerIPCResult result) {
    if (result >= GAME_CONTROLLER_IPC_DISCONNECTED) {
        __atomic_store_n(&client->closed, 1, __ATOMIC_RELEASE);
        shm_ring_close(client->ring,
                       result == GAME_CONTROLLER_IPC_PROTOCOL_ERROR ?
                       GAME_CONTROLLER_IPC_CLOSE_PROTOCOL :
                       GAME_CONTROLLER_IPC_CLOSE_INTERNAL);
    }
    return result;
}

static GameControllerIPCResult client_hello(GameControllerIPCClient *client,
                                             uint64_t timeout_ns) {
    SHMRingEvent request;
    SHMRingEvent reply;
    GameControllerIPCResult result;

    memset(&request, 0, sizeof(request));
    request.opcode = GAME_CONTROLLER_IPC_OPCODE_HELLO;
    request.serial = 1;
    request.payloadSize = GAME_CONTROLLER_IPC_HELLO_SIZE;
    put_u32(request.payload, GAME_CONTROLLER_IPC_MAGIC);
    put_u16(request.payload + 4, GAME_CONTROLLER_IPC_VERSION_MAJOR);
    put_u16(request.payload + 6, GAME_CONTROLLER_IPC_VERSION_MINOR);
    put_u32(request.payload + 8, GAME_CONTROLLER_IPC_CAPS_V1);
    put_u32(request.payload + 12, GAME_CONTROLLER_IPC_CAPS_V1);

    result = map_ring_result(shm_ring_send(client->ring, &request, timeout_ns));
    if (result != GAME_CONTROLLER_IPC_OK)
        return result;
    result = map_ring_result(shm_ring_receive(client->ring, &reply, timeout_ns));
    if (result != GAME_CONTROLLER_IPC_OK)
        return result;
    if (reply.opcode != GAME_CONTROLLER_IPC_OPCODE_HELLO ||
        reply.flags != SHM_RING_EVENT_REPLY || reply.serial != 1 ||
        !reply.objectId || reply.payloadSize != GAME_CONTROLLER_IPC_HELLO_SIZE ||
        get_u32(reply.payload) != GAME_CONTROLLER_IPC_MAGIC ||
        get_u16(reply.payload + 4) != GAME_CONTROLLER_IPC_VERSION_MAJOR ||
        get_u16(reply.payload + 6) != GAME_CONTROLLER_IPC_VERSION_MINOR ||
        get_u32(reply.payload + 8) != GAME_CONTROLLER_IPC_CAPS_V1 ||
        get_u32(reply.payload + 12) != GAME_CONTROLLER_IPC_MAX_CONTROLLERS)
        return GAME_CONTROLLER_IPC_PROTOCOL_ERROR;

    client->nextSerial = 2;
    client->nextStateSerial = 1;
    client->session = reply.objectId;
    client->capabilities = get_u32(reply.payload + 8);
    return GAME_CONTROLLER_IPC_OK;
}

GameControllerIPCResult game_controller_ipc_client_attach(
        GameControllerIPCClient **client_out, SHMRingRegion *ring,
        uint64_t timeout_ns) {
    GameControllerIPCClient *client;
    GameControllerIPCResult result;

    if (!client_out || !ring)
        return GAME_CONTROLLER_IPC_INVALID_ARGUMENT;
    *client_out = NULL;
    result = map_ring_result(shm_ring_wait_peer_ready(ring, timeout_ns));
    if (result != GAME_CONTROLLER_IPC_OK)
        return result;
    client = calloc(1, sizeof(*client));
    if (!client)
        return GAME_CONTROLLER_IPC_SYSTEM_ERROR;
    if (pthread_mutex_init(&client->sendMutex, NULL)) {
        free(client);
        return GAME_CONTROLLER_IPC_SYSTEM_ERROR;
    }
    if (pthread_mutex_init(&client->receiveMutex, NULL)) {
        pthread_mutex_destroy(&client->sendMutex);
        free(client);
        return GAME_CONTROLLER_IPC_SYSTEM_ERROR;
    }
    client->ring = ring;
    result = client_hello(client, timeout_ns);
    if (result != GAME_CONTROLLER_IPC_OK) {
        shm_ring_close(ring, GAME_CONTROLLER_IPC_CLOSE_PROTOCOL);
        pthread_mutex_destroy(&client->receiveMutex);
        pthread_mutex_destroy(&client->sendMutex);
        free(client);
        return result;
    }
    *client_out = client;
    return GAME_CONTROLLER_IPC_OK;
}

GameControllerIPCResult game_controller_ipc_client_connect_from_env(
        GameControllerIPCClient **client_out, uint64_t timeout_ns) {
    GameControllerIPCClient *client = NULL;
    SHMClient *transport = NULL;
    SHMRingRegion *ring = NULL;
    GameControllerIPCResult result = GAME_CONTROLLER_IPC_SYSTEM_ERROR;
    size_t region_size;

    if (!client_out || !game_controller_ipc_region_size(&region_size))
        return GAME_CONTROLLER_IPC_INVALID_ARGUMENT;
    *client_out = NULL;
    transport = shm_client_create();
    if (!transport)
        return GAME_CONTROLLER_IPC_SYSTEM_ERROR;
    if (!shm_client_connect_from_env(transport, GAME_CONTROLLER_IPC_CLIENT_TYPE,
                                     region_size))
        goto error;
    result = map_ring_result(
            shm_ring_client_attach_from_shm_client(&ring, transport));
    if (result != GAME_CONTROLLER_IPC_OK)
        goto error;
    result = game_controller_ipc_client_attach(&client, ring, timeout_ns);
    if (result != GAME_CONTROLLER_IPC_OK)
        goto error;
    client->transport = transport;
    client->ownsRing = true;
    *client_out = client;
    return GAME_CONTROLLER_IPC_OK;

error:
    if (ring) {
        shm_ring_close(ring, GAME_CONTROLLER_IPC_CLOSE_PROTOCOL);
        shm_ring_detach(ring);
    }
    shm_client_try_disconnect(transport);
    shm_client_try_destroy(transport);
    return result;
}

GameControllerIPCResult game_controller_ipc_client_connect(
        GameControllerIPCClient **client_out, uint64_t timeout_ns) {
    return game_controller_ipc_client_connect_from_env(client_out, timeout_ns);
}

GameControllerIPCResult game_controller_ipc_client_receive_state(
        GameControllerIPCClient *client, GameControllerIPCState *state_out,
        uint64_t timeout_ns) {
    SHMRingEvent event;
    GameControllerIPCState state;
    GameControllerIPCResult result;

    if (!client || !state_out)
        return GAME_CONTROLLER_IPC_INVALID_ARGUMENT;
    if (pthread_mutex_lock(&client->receiveMutex))
        return GAME_CONTROLLER_IPC_SYSTEM_ERROR;
    if (__atomic_load_n(&client->closed, __ATOMIC_ACQUIRE)) {
        pthread_mutex_unlock(&client->receiveMutex);
        return GAME_CONTROLLER_IPC_DISCONNECTED;
    }
    result = map_ring_result(shm_ring_receive(client->ring, &event, timeout_ns));
    if (result != GAME_CONTROLLER_IPC_OK) {
        result = client_terminal_result(client, result);
        pthread_mutex_unlock(&client->receiveMutex);
        return result;
    }
    if (event.opcode != GAME_CONTROLLER_IPC_OPCODE_STATE ||
        event.flags != SHM_RING_EVENT_ONE_WAY ||
        event.payloadSize != GAME_CONTROLLER_IPC_STATE_SIZE ||
        event.objectId != client->session || event.serial == UINT64_MAX ||
        event.serial != client->nextStateSerial ||
        get_u32(event.payload + 36)) {
        result = client_terminal_result(client,
                                        GAME_CONTROLLER_IPC_PROTOCOL_ERROR);
        pthread_mutex_unlock(&client->receiveMutex);
        return result;
    }

    memset(&state, 0, sizeof(state));
    state.controllerId = get_u32(event.payload);
    state.connected = get_u32(event.payload + 4);
    state.sequence = get_u64(event.payload + 8);
    state.buttons = get_u32(event.payload + 16);
    state.hat = get_u32(event.payload + 20);
    state.leftX = (int16_t) get_u16(event.payload + 24);
    state.leftY = (int16_t) get_u16(event.payload + 26);
    state.rightX = (int16_t) get_u16(event.payload + 28);
    state.rightY = (int16_t) get_u16(event.payload + 30);
    state.leftTrigger = get_u16(event.payload + 32);
    state.rightTrigger = get_u16(event.payload + 34);
    if (!state_valid(&state)) {
        result = client_terminal_result(client,
                                        GAME_CONTROLLER_IPC_PROTOCOL_ERROR);
        pthread_mutex_unlock(&client->receiveMutex);
        return result;
    }
    client->nextStateSerial++;
    *state_out = state;
    pthread_mutex_unlock(&client->receiveMutex);
    return GAME_CONTROLLER_IPC_OK;
}

GameControllerIPCResult game_controller_ipc_client_send_rumble(
        GameControllerIPCClient *client,
        const GameControllerIPCRumble *rumble, uint64_t timeout_ns) {
    SHMRingEvent event;
    GameControllerIPCResult result;

    if (!client || !rumble_valid(rumble))
        return GAME_CONTROLLER_IPC_INVALID_ARGUMENT;
    if (pthread_mutex_lock(&client->sendMutex))
        return GAME_CONTROLLER_IPC_SYSTEM_ERROR;
    if (__atomic_load_n(&client->closed, __ATOMIC_ACQUIRE)) {
        pthread_mutex_unlock(&client->sendMutex);
        return GAME_CONTROLLER_IPC_DISCONNECTED;
    }
    if (!(client->capabilities & GAME_CONTROLLER_IPC_CAP_RUMBLE) ||
        client->nextSerial == UINT64_MAX) {
        result = client_terminal_result(client,
                                        GAME_CONTROLLER_IPC_PROTOCOL_ERROR);
        pthread_mutex_unlock(&client->sendMutex);
        return result;
    }

    memset(&event, 0, sizeof(event));
    event.opcode = GAME_CONTROLLER_IPC_OPCODE_RUMBLE;
    event.flags = SHM_RING_EVENT_ONE_WAY;
    event.payloadSize = GAME_CONTROLLER_IPC_RUMBLE_SIZE;
    event.serial = client->nextSerial;
    event.objectId = client->session;
    put_u32(event.payload, rumble->controllerId);
    put_u16(event.payload + 4, rumble->low);
    put_u16(event.payload + 6, rumble->high);
    put_u16(event.payload + 8, rumble->leftTrigger);
    put_u16(event.payload + 10, rumble->rightTrigger);
    put_u32(event.payload + 12, rumble->durationMs);
    result = map_ring_result(shm_ring_send(client->ring, &event, timeout_ns));
    if (result == GAME_CONTROLLER_IPC_OK)
        client->nextSerial++;
    else
        result = client_terminal_result(client, result);
    pthread_mutex_unlock(&client->sendMutex);
    return result;
}

GameControllerIPCResult game_controller_ipc_client_close(
        GameControllerIPCClient *client, uint64_t timeout_ns) {
    SHMRingEvent event;
    GameControllerIPCResult result;

    if (!client)
        return GAME_CONTROLLER_IPC_INVALID_ARGUMENT;
    if (pthread_mutex_lock(&client->sendMutex))
        return GAME_CONTROLLER_IPC_SYSTEM_ERROR;
    if (__atomic_load_n(&client->closed, __ATOMIC_ACQUIRE)) {
        pthread_mutex_unlock(&client->sendMutex);
        return GAME_CONTROLLER_IPC_OK;
    }
    if (client->nextSerial == UINT64_MAX) {
        result = GAME_CONTROLLER_IPC_PROTOCOL_ERROR;
    } else {
        memset(&event, 0, sizeof(event));
        event.opcode = GAME_CONTROLLER_IPC_OPCODE_CLOSE;
        event.flags = SHM_RING_EVENT_ONE_WAY;
        event.serial = client->nextSerial++;
        event.objectId = client->session;
        result = map_ring_result(shm_ring_send(client->ring, &event,
                                               timeout_ns));
    }
    __atomic_store_n(&client->closed, 1, __ATOMIC_RELEASE);
    shm_ring_close(client->ring, GAME_CONTROLLER_IPC_CLOSE_NORMAL);
    pthread_mutex_unlock(&client->sendMutex);
    return result;
}

void game_controller_ipc_client_destroy(GameControllerIPCClient *client) {
    if (!client)
        return;
    if (client->ownsRing) {
        if (!__atomic_load_n(&client->closed, __ATOMIC_ACQUIRE))
            shm_ring_close(client->ring, GAME_CONTROLLER_IPC_CLOSE_SHUTDOWN);
        shm_ring_detach(client->ring);
        shm_client_try_disconnect(client->transport);
        shm_client_try_destroy(client->transport);
    }
    pthread_mutex_destroy(&client->receiveMutex);
    pthread_mutex_destroy(&client->sendMutex);
    free(client);
}

static void server_close_sink(GameControllerIPCServer *server) {
    if (!server->sinkClosed) {
        server->sinkClosed = true;
        if (server->sink.closed)
            server->sink.closed(server->userData);
    }
}

static GameControllerIPCResult server_protocol_error(
        GameControllerIPCServer *server) {
    shm_ring_close(server->ring, GAME_CONTROLLER_IPC_CLOSE_PROTOCOL);
    __atomic_store_n(&server->closed, 1, __ATOMIC_RELEASE);
    return GAME_CONTROLLER_IPC_PROTOCOL_ERROR;
}

static GameControllerIPCResult server_send_state_locked(
        GameControllerIPCServer *server,
        const GameControllerIPCState *state, uint64_t timeout_ns) {
    SHMRingEvent event;
    GameControllerIPCResult result;

    if (server->nextStateSerial == UINT64_MAX)
        return GAME_CONTROLLER_IPC_PROTOCOL_ERROR;
    memset(&event, 0, sizeof(event));
    event.opcode = GAME_CONTROLLER_IPC_OPCODE_STATE;
    event.flags = SHM_RING_EVENT_ONE_WAY;
    event.payloadSize = GAME_CONTROLLER_IPC_STATE_SIZE;
    event.serial = server->nextStateSerial;
    event.objectId = server->session;
    put_u32(event.payload, state->controllerId);
    put_u32(event.payload + 4, state->connected);
    put_u64(event.payload + 8, state->sequence);
    put_u32(event.payload + 16, state->buttons);
    put_u32(event.payload + 20, state->hat);
    put_u16(event.payload + 24, (uint16_t) state->leftX);
    put_u16(event.payload + 26, (uint16_t) state->leftY);
    put_u16(event.payload + 28, (uint16_t) state->rightX);
    put_u16(event.payload + 30, (uint16_t) state->rightY);
    put_u16(event.payload + 32, state->leftTrigger);
    put_u16(event.payload + 34, state->rightTrigger);
    put_u32(event.payload + 36, 0);
    result = map_ring_result(shm_ring_send(server->ring, &event, timeout_ns));
    if (result == GAME_CONTROLLER_IPC_OK)
        server->nextStateSerial++;
    return result;
}

static GameControllerIPCResult server_flush_pending_locked(
        GameControllerIPCServer *server) {
    GameControllerIPCResult result;
    uint32_t controller_id;
    uint32_t i;

    if (!server->helloReceived ||
        !(server->capabilities & GAME_CONTROLLER_IPC_CAP_STATE))
        return GAME_CONTROLLER_IPC_OK;
    for (i = 0; i < GAME_CONTROLLER_IPC_MAX_CONTROLLERS; i++) {
        controller_id = (server->nextPendingController + i) %
                        GAME_CONTROLLER_IPC_MAX_CONTROLLERS;
        if (!server->dirtyState[controller_id])
            continue;
        result = server_send_state_locked(server, &server->states[controller_id],
                                          0);
        if (result == GAME_CONTROLLER_IPC_WOULD_BLOCK) {
            server->nextPendingController = controller_id;
            return GAME_CONTROLLER_IPC_OK;
        }
        if (result != GAME_CONTROLLER_IPC_OK)
            return result;
        server->dirtyState[controller_id] = false;
        server->nextPendingController =
                (controller_id + 1) % GAME_CONTROLLER_IPC_MAX_CONTROLLERS;
        i = UINT32_MAX;
    }
    return GAME_CONTROLLER_IPC_OK;
}

static GameControllerIPCResult server_flush_pending(
        GameControllerIPCServer *server) {
    GameControllerIPCResult result;

    if (pthread_mutex_lock(&server->mutex))
        return GAME_CONTROLLER_IPC_SYSTEM_ERROR;
    result = server_flush_pending_locked(server);
    pthread_mutex_unlock(&server->mutex);
    return result;
}

static GameControllerIPCResult server_handle_hello(
        GameControllerIPCServer *server, const SHMRingEvent *request) {
    SHMRingEvent reply;
    GameControllerIPCResult result;
    uint32_t offered;
    uint32_t required;
    uint32_t capabilities;
    uint32_t i;

    if (server->helloReceived || request->flags || request->serial != 1 ||
        request->objectId ||
        request->payloadSize != GAME_CONTROLLER_IPC_HELLO_SIZE ||
        get_u32(request->payload) != GAME_CONTROLLER_IPC_MAGIC ||
        get_u16(request->payload + 4) != GAME_CONTROLLER_IPC_VERSION_MAJOR ||
        get_u16(request->payload + 6) > GAME_CONTROLLER_IPC_VERSION_MINOR)
        return server_protocol_error(server);
    offered = get_u32(request->payload + 8);
    required = get_u32(request->payload + 12);
    capabilities = offered & GAME_CONTROLLER_IPC_CAPS_V1;
    if (required & ~capabilities)
        return server_protocol_error(server);

    memset(&reply, 0, sizeof(reply));
    reply.opcode = GAME_CONTROLLER_IPC_OPCODE_HELLO;
    reply.flags = SHM_RING_EVENT_REPLY;
    reply.payloadSize = GAME_CONTROLLER_IPC_HELLO_SIZE;
    reply.serial = request->serial;
    reply.objectId = server->session;
    put_u32(reply.payload, GAME_CONTROLLER_IPC_MAGIC);
    put_u16(reply.payload + 4, GAME_CONTROLLER_IPC_VERSION_MAJOR);
    put_u16(reply.payload + 6, GAME_CONTROLLER_IPC_VERSION_MINOR);
    put_u32(reply.payload + 8, capabilities);
    put_u32(reply.payload + 12, GAME_CONTROLLER_IPC_MAX_CONTROLLERS);
    result = map_ring_result(shm_ring_send(server->ring, &reply,
                                           GAME_CONTROLLER_IPC_TIMEOUT_INFINITE));
    if (result != GAME_CONTROLLER_IPC_OK)
        return result;
    server->capabilities = capabilities;
    server->expectedSerial = 2;
    server->helloReceived = true;
    for (i = 0; i < GAME_CONTROLLER_IPC_MAX_CONTROLLERS; i++) {
        if (server->hasState[i])
            server->dirtyState[i] = true;
    }
    return server_flush_pending_locked(server);
}

static GameControllerIPCResult server_validate_request(
        GameControllerIPCServer *server, const SHMRingEvent *request) {
    if (!server->helloReceived || request->objectId != server->session ||
        request->serial == UINT64_MAX ||
        request->serial != server->expectedSerial ||
        request->flags != SHM_RING_EVENT_ONE_WAY)
        return server_protocol_error(server);
    server->expectedSerial++;
    return GAME_CONTROLLER_IPC_OK;
}

static GameControllerIPCResult server_handle_request(
        GameControllerIPCServer *server, const SHMRingEvent *request) {
    GameControllerIPCRumble rumble;
    GameControllerIPCResult result;

    if (request->opcode == GAME_CONTROLLER_IPC_OPCODE_HELLO) {
        if (pthread_mutex_lock(&server->mutex))
            return GAME_CONTROLLER_IPC_SYSTEM_ERROR;
        result = server_handle_hello(server, request);
        pthread_mutex_unlock(&server->mutex);
        return result;
    }
    result = server_validate_request(server, request);
    if (result != GAME_CONTROLLER_IPC_OK)
        return result;
    switch (request->opcode) {
        case GAME_CONTROLLER_IPC_OPCODE_RUMBLE:
            if (!(server->capabilities & GAME_CONTROLLER_IPC_CAP_RUMBLE) ||
                request->payloadSize != GAME_CONTROLLER_IPC_RUMBLE_SIZE)
                return server_protocol_error(server);
            rumble.controllerId = get_u32(request->payload);
            rumble.low = get_u16(request->payload + 4);
            rumble.high = get_u16(request->payload + 6);
            rumble.leftTrigger = get_u16(request->payload + 8);
            rumble.rightTrigger = get_u16(request->payload + 10);
            rumble.durationMs = get_u32(request->payload + 12);
            if (!rumble_valid(&rumble))
                return server_protocol_error(server);
            server->sink.rumble(server->userData, &rumble);
            return GAME_CONTROLLER_IPC_OK;
        case GAME_CONTROLLER_IPC_OPCODE_CLOSE:
            if (request->payloadSize)
                return server_protocol_error(server);
            server_close_sink(server);
            __atomic_store_n(&server->closed, 1, __ATOMIC_RELEASE);
            shm_ring_close(server->ring, GAME_CONTROLLER_IPC_CLOSE_NORMAL);
            return GAME_CONTROLLER_IPC_OK;
        default:
            return server_protocol_error(server);
    }
}

GameControllerIPCResult game_controller_ipc_server_create(
        GameControllerIPCServer **server_out, SHMRingRegion *ring,
        const GameControllerIPCSink *sink, void *user_data) {
    GameControllerIPCServer *server;

    if (!server_out || !ring || !sink || !sink->rumble)
        return GAME_CONTROLLER_IPC_INVALID_ARGUMENT;
    *server_out = NULL;
    server = calloc(1, sizeof(*server));
    if (!server)
        return GAME_CONTROLLER_IPC_SYSTEM_ERROR;
    if (pthread_mutex_init(&server->mutex, NULL)) {
        free(server);
        return GAME_CONTROLLER_IPC_SYSTEM_ERROR;
    }
    server->ring = ring;
    server->sink = *sink;
    server->userData = user_data;
    server->expectedSerial = 1;
    server->nextStateSerial = 1;
    server->session = shm_ring_generation(ring);
    if (!server->session) {
        pthread_mutex_destroy(&server->mutex);
        free(server);
        return GAME_CONTROLLER_IPC_PROTOCOL_ERROR;
    }
    *server_out = server;
    return GAME_CONTROLLER_IPC_OK;
}

static GameControllerIPCResult server_terminal_result(
        GameControllerIPCServer *server, GameControllerIPCResult result) {
    shm_ring_close(server->ring,
                   result == GAME_CONTROLLER_IPC_PROTOCOL_ERROR ?
                   GAME_CONTROLLER_IPC_CLOSE_PROTOCOL :
                   GAME_CONTROLLER_IPC_CLOSE_INTERNAL);
    __atomic_store_n(&server->closed, 1, __ATOMIC_RELEASE);
    server_close_sink(server);
    return result;
}

GameControllerIPCResult game_controller_ipc_server_run(
        GameControllerIPCServer *server) {
    SHMRingEvent request;
    GameControllerIPCResult result;

    if (!server)
        return GAME_CONTROLLER_IPC_INVALID_ARGUMENT;
    while (!__atomic_load_n(&server->stopping, __ATOMIC_ACQUIRE) &&
           !__atomic_load_n(&server->closed, __ATOMIC_ACQUIRE)) {
        result = server_flush_pending(server);
        if (result != GAME_CONTROLLER_IPC_OK)
            return server_terminal_result(server, result);
        result = map_ring_result(shm_ring_receive(
                server->ring, &request, GAME_CONTROLLER_IPC_SERVER_POLL_NS));
        if (result == GAME_CONTROLLER_IPC_TIMED_OUT)
            continue;
        if (result == GAME_CONTROLLER_IPC_DISCONNECTED)
            break;
        if (result != GAME_CONTROLLER_IPC_OK)
            return server_terminal_result(server, result);
        result = server_handle_request(server, &request);
        if (result != GAME_CONTROLLER_IPC_OK)
            return server_terminal_result(server, result);
    }
    server_close_sink(server);
    return GAME_CONTROLLER_IPC_OK;
}

GameControllerIPCResult game_controller_ipc_server_publish_state(
        GameControllerIPCServer *server,
        const GameControllerIPCState *state) {
    GameControllerIPCResult result;
    uint32_t controller_id;

    if (!server || !state_valid(state))
        return GAME_CONTROLLER_IPC_INVALID_ARGUMENT;
    if (pthread_mutex_lock(&server->mutex))
        return GAME_CONTROLLER_IPC_SYSTEM_ERROR;
    if (__atomic_load_n(&server->closed, __ATOMIC_ACQUIRE) ||
        __atomic_load_n(&server->stopping, __ATOMIC_ACQUIRE)) {
        pthread_mutex_unlock(&server->mutex);
        return GAME_CONTROLLER_IPC_DISCONNECTED;
    }
    controller_id = state->controllerId;
    server->states[controller_id] = *state;
    server->hasState[controller_id] = true;
    server->dirtyState[controller_id] = true;
    result = server_flush_pending_locked(server);
    pthread_mutex_unlock(&server->mutex);
    return result;
}

void game_controller_ipc_server_stop(GameControllerIPCServer *server) {
    if (!server)
        return;
    __atomic_store_n(&server->stopping, 1, __ATOMIC_RELEASE);
    shm_ring_close(server->ring, GAME_CONTROLLER_IPC_CLOSE_SHUTDOWN);
}

void game_controller_ipc_server_destroy(GameControllerIPCServer *server) {
    if (!server)
        return;
    server_close_sink(server);
    pthread_mutex_destroy(&server->mutex);
    free(server);
}
