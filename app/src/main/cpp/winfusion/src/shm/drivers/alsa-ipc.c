#include <shm/drivers/alsa_driver.h>

#include <errno.h>
#include <pthread.h>
#include <stdlib.h>
#include <string.h>

#define ALSA_IPC_HELLO_SIZE 16
#define ALSA_IPC_HELLO_REPLY_SIZE 20
#define ALSA_IPC_PREPARE_SIZE 20
#define ALSA_IPC_WRITE_SIZE 12
#define ALSA_IPC_STATUS_SIZE 16
#define ALSA_IPC_REPLY_TIMEOUT_NS UINT64_C(5000000000)

#define ALSA_STATE_UNPREPARED UINT32_C(0)
#define ALSA_STATE_PREPARED UINT32_C(1)
#define ALSA_STATE_RUNNING UINT32_C(2)
#define ALSA_STATE_PAUSED UINT32_C(3)
#define ALSA_STATE_STOPPED UINT32_C(4)
#define ALSA_STATE_CLOSED UINT32_C(5)

struct AlsaIPCClient {
    SHMRingRegion *ring;
    SHMClient *transport;
    pthread_mutex_t mutex;
    uint8_t *bulk;
    uint32_t bulkSize;
    uint32_t frameBytes;
    uint32_t bufferFrames;
    uint32_t lastStatus;
    uint32_t lastDetail;
    uint64_t nextSerial;
    uint64_t session;
    bool ownsRing;
    bool closed;
};

struct AlsaIPCServer {
    SHMRingRegion *ring;
    AlsaIPCSink sink;
    void *userData;
    uint8_t *bulk;
    uint32_t bulkSize;
    uint32_t state;
    uint32_t frameBytes;
    uint32_t bufferFrames;
    uint64_t expectedSerial;
    uint64_t session;
    uint32_t stopping;
    bool helloReceived;
    bool closed;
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

static AlsaIPCResult map_ring_result(SHMRingResult result) {
    switch (result) {
        case SHM_RING_OK:
            return ALSA_IPC_OK;
        case SHM_RING_WOULD_BLOCK:
            return ALSA_IPC_WOULD_BLOCK;
        case SHM_RING_BUSY:
            return ALSA_IPC_BUSY;
        case SHM_RING_TIMED_OUT:
            return ALSA_IPC_TIMED_OUT;
        case SHM_RING_DISCONNECTED:
            return ALSA_IPC_DISCONNECTED;
        case SHM_RING_PROTOCOL_ERROR:
            return ALSA_IPC_PROTOCOL_ERROR;
        case SHM_RING_INVALID_ARGUMENT:
            return ALSA_IPC_INVALID_ARGUMENT;
        case SHM_RING_SYSTEM_ERROR:
        default:
            return ALSA_IPC_SYSTEM_ERROR;
    }
}

static bool format_valid(uint32_t format) {
    return format == ALSA_IPC_FORMAT_S16_LE ||
           format == ALSA_IPC_FORMAT_FLOAT_LE;
}

static bool configuration_valid(uint32_t format, uint32_t channels,
                                 uint32_t rate, uint32_t buffer_frames,
                                 uint32_t period_frames,
                                 uint32_t *frame_bytes_out) {
    uint32_t sample_bytes;

    if (!format_valid(format) || channels < ALSA_IPC_CHANNELS_MIN ||
        channels > ALSA_IPC_CHANNELS_MAX || rate < ALSA_IPC_RATE_MIN ||
        rate > ALSA_IPC_RATE_MAX || !buffer_frames || !period_frames ||
        period_frames > buffer_frames)
        return false;
    sample_bytes = format == ALSA_IPC_FORMAT_S16_LE ? 2 : 4;
    *frame_bytes_out = sample_bytes * channels;
    return buffer_frames <= ALSA_IPC_BULK_SIZE / *frame_bytes_out;
}

bool alsa_ipc_ring_size(size_t *size_out) {
    return shm_ring_region_size(ALSA_IPC_RING_CAPACITY, size_out);
}

bool alsa_ipc_region_size(size_t *size_out) {
    size_t ring_size;

    if (!size_out || !alsa_ipc_ring_size(&ring_size) ||
        ring_size > SIZE_MAX - ALSA_IPC_BULK_SIZE)
        return false;
    *size_out = ring_size + ALSA_IPC_BULK_SIZE;
    return true;
}

void *alsa_ipc_bulk_from_mapping(void *mapping, size_t mapping_size) {
    size_t ring_size;
    size_t region_size;

    if (!mapping || !alsa_ipc_ring_size(&ring_size) ||
        !alsa_ipc_region_size(&region_size) || mapping_size < region_size)
        return NULL;
    return (uint8_t *) mapping + ring_size;
}

static AlsaIPCResult parse_status(AlsaIPCClient *client,
                                  const SHMRingEvent *reply,
                                  uint64_t serial, uint32_t opcode) {
    uint16_t allowed_flags = SHM_RING_EVENT_REPLY | SHM_RING_EVENT_ERROR;
    uint32_t code;
    uint32_t detail;

    if (reply->opcode != ALSA_IPC_OPCODE_STATUS ||
        !(reply->flags & SHM_RING_EVENT_REPLY) ||
        (reply->flags & ~allowed_flags) || reply->serial != serial ||
        reply->objectId != client->session ||
        reply->payloadSize != ALSA_IPC_STATUS_SIZE ||
        get_u32(reply->payload + 12))
        return ALSA_IPC_PROTOCOL_ERROR;
    code = get_u32(reply->payload);
    detail = get_u32(reply->payload + 4);
    if (get_u32(reply->payload + 8) != opcode ||
        (!!(reply->flags & SHM_RING_EVENT_ERROR) !=
         (code != ALSA_IPC_STATUS_OK)) || code > ALSA_IPC_STATUS_INTERNAL)
        return ALSA_IPC_PROTOCOL_ERROR;
    __atomic_store_n(&client->lastStatus, code, __ATOMIC_RELEASE);
    __atomic_store_n(&client->lastDetail, detail, __ATOMIC_RELEASE);
    if (code == ALSA_IPC_STATUS_OK)
        return ALSA_IPC_OK;
    if (code == ALSA_IPC_STATUS_BAD_STATE)
        return ALSA_IPC_BAD_STATE;
    if (code == ALSA_IPC_STATUS_SINK_FAILED)
        return ALSA_IPC_SINK_ERROR;
    return ALSA_IPC_REMOTE_ERROR;
}

static AlsaIPCResult client_terminal_result(AlsaIPCClient *client,
                                             AlsaIPCResult result) {
    if (result != ALSA_IPC_OK && result != ALSA_IPC_BAD_STATE &&
        result != ALSA_IPC_SINK_ERROR && result != ALSA_IPC_REMOTE_ERROR) {
        client->closed = true;
        shm_ring_close(client->ring,
                       result == ALSA_IPC_PROTOCOL_ERROR ?
                       ALSA_IPC_CLOSE_PROTOCOL : ALSA_IPC_CLOSE_INTERNAL);
    }
    return result;
}

static AlsaIPCResult client_send_and_receive(AlsaIPCClient *client,
                                              SHMRingEvent *request,
                                              uint64_t timeout_ns) {
    SHMRingEvent reply;
    AlsaIPCResult result;

    result = map_ring_result(shm_ring_send(client->ring, request, timeout_ns));
    if (result != ALSA_IPC_OK)
        return client_terminal_result(client, result);
    result = map_ring_result(shm_ring_receive(client->ring, &reply, timeout_ns));
    if (result != ALSA_IPC_OK)
        return client_terminal_result(client, result);
    result = parse_status(client, &reply, request->serial, request->opcode);
    return client_terminal_result(client, result);
}

static AlsaIPCResult client_hello(AlsaIPCClient *client,
                                  uint64_t timeout_ns) {
    SHMRingEvent request;
    SHMRingEvent reply;
    AlsaIPCResult result;

    memset(&request, 0, sizeof(request));
    request.opcode = ALSA_IPC_OPCODE_HELLO;
    request.serial = 1;
    request.payloadSize = ALSA_IPC_HELLO_SIZE;
    put_u32(request.payload, ALSA_IPC_MAGIC);
    put_u16(request.payload + 4, ALSA_IPC_VERSION_MAJOR);
    put_u16(request.payload + 6, ALSA_IPC_VERSION_MINOR);
    put_u32(request.payload + 8, ALSA_IPC_CAPS_V1);
    put_u32(request.payload + 12, ALSA_IPC_CAPS_V1);
    result = map_ring_result(shm_ring_send(client->ring, &request, timeout_ns));
    if (result != ALSA_IPC_OK)
        return result;
    result = map_ring_result(shm_ring_receive(client->ring, &reply, timeout_ns));
    if (result != ALSA_IPC_OK)
        return result;
    if (reply.opcode != ALSA_IPC_OPCODE_HELLO ||
        reply.flags != SHM_RING_EVENT_REPLY || reply.serial != 1 ||
        !reply.objectId || reply.payloadSize != ALSA_IPC_HELLO_REPLY_SIZE ||
         get_u32(reply.payload) != ALSA_IPC_MAGIC ||
         get_u16(reply.payload + 4) != ALSA_IPC_VERSION_MAJOR ||
         get_u16(reply.payload + 6) > ALSA_IPC_VERSION_MINOR ||
         get_u32(reply.payload + 8) != ALSA_IPC_CAPS_V1 ||
        get_u32(reply.payload + 12) != ALSA_IPC_BULK_SIZE ||
        get_u32(reply.payload + 16) != ALSA_IPC_RING_CAPACITY)
        return ALSA_IPC_PROTOCOL_ERROR;
    client->session = reply.objectId;
    client->nextSerial = 2;
    return ALSA_IPC_OK;
}

AlsaIPCResult alsa_ipc_client_attach(AlsaIPCClient **client_out,
                                     SHMRingRegion *ring, void *bulk,
                                     size_t bulk_size, uint64_t timeout_ns) {
    AlsaIPCClient *client;
    AlsaIPCResult result;

    if (!client_out || !ring || !bulk || bulk_size != ALSA_IPC_BULK_SIZE)
        return ALSA_IPC_INVALID_ARGUMENT;
    *client_out = NULL;
    result = map_ring_result(shm_ring_wait_peer_ready(ring, timeout_ns));
    if (result != ALSA_IPC_OK)
        return result;
    client = calloc(1, sizeof(*client));
    if (!client)
        return ALSA_IPC_SYSTEM_ERROR;
    if (pthread_mutex_init(&client->mutex, NULL)) {
        free(client);
        return ALSA_IPC_SYSTEM_ERROR;
    }
    client->ring = ring;
    client->bulk = bulk;
    client->bulkSize = (uint32_t) bulk_size;
    result = client_hello(client, timeout_ns);
    if (result != ALSA_IPC_OK) {
        shm_ring_close(ring, ALSA_IPC_CLOSE_PROTOCOL);
        pthread_mutex_destroy(&client->mutex);
        free(client);
        return result;
    }
    *client_out = client;
    return ALSA_IPC_OK;
}

AlsaIPCResult alsa_ipc_client_connect_from_env(AlsaIPCClient **client_out,
                                               uint64_t timeout_ns) {
    AlsaIPCClient *client = NULL;
    SHMClient *transport = NULL;
    SHMRingRegion *ring = NULL;
    AlsaIPCResult result = ALSA_IPC_SYSTEM_ERROR;
    void *mapping;
    void *bulk;
    size_t region_size;

    if (!client_out || !alsa_ipc_region_size(&region_size))
        return ALSA_IPC_INVALID_ARGUMENT;
    *client_out = NULL;
    transport = shm_client_create();
    if (!transport)
        return ALSA_IPC_SYSTEM_ERROR;
    if (!shm_client_connect_from_env(transport, ALSA_IPC_CLIENT_TYPE,
                                     region_size))
        goto error;
    mapping = shm_client_get_shared_memory(transport);
    bulk = alsa_ipc_bulk_from_mapping(mapping, region_size);
    if (!bulk) {
        result = ALSA_IPC_PROTOCOL_ERROR;
        goto error;
    }
    result = map_ring_result(
            shm_ring_client_attach_from_shm_client(&ring, transport));
    if (result != ALSA_IPC_OK)
        goto error;
    result = alsa_ipc_client_attach(&client, ring, bulk,
                                    ALSA_IPC_BULK_SIZE, timeout_ns);
    if (result != ALSA_IPC_OK)
        goto error;
    client->transport = transport;
    client->ownsRing = true;
    *client_out = client;
    return ALSA_IPC_OK;

error:
    if (ring) {
        shm_ring_close(ring, ALSA_IPC_CLOSE_PROTOCOL);
        shm_ring_detach(ring);
    }
    shm_client_try_disconnect(transport);
    shm_client_try_destroy(transport);
    return result;
}

static AlsaIPCResult client_lock(AlsaIPCClient *client) {
    if (!client)
        return ALSA_IPC_INVALID_ARGUMENT;
    if (pthread_mutex_lock(&client->mutex))
        return ALSA_IPC_SYSTEM_ERROR;
    if (client->closed) {
        pthread_mutex_unlock(&client->mutex);
        return ALSA_IPC_DISCONNECTED;
    }
    return ALSA_IPC_OK;
}

static AlsaIPCResult next_request(AlsaIPCClient *client,
                                  SHMRingEvent *request, uint32_t opcode) {
    if (client->nextSerial == UINT64_MAX)
        return client_terminal_result(client, ALSA_IPC_PROTOCOL_ERROR);
    memset(request, 0, sizeof(*request));
    request->opcode = opcode;
    request->serial = client->nextSerial++;
    request->objectId = client->session;
    return ALSA_IPC_OK;
}

static AlsaIPCResult client_empty_command(AlsaIPCClient *client,
                                          uint32_t opcode,
                                          uint64_t timeout_ns) {
    SHMRingEvent request;
    AlsaIPCResult result = client_lock(client);

    if (result != ALSA_IPC_OK)
        return result;
    result = next_request(client, &request, opcode);
    if (result == ALSA_IPC_OK)
        result = client_send_and_receive(client, &request, timeout_ns);
    pthread_mutex_unlock(&client->mutex);
    return result;
}

AlsaIPCResult alsa_ipc_client_prepare(AlsaIPCClient *client, uint32_t format,
                                      uint32_t channels, uint32_t rate,
                                      uint32_t buffer_frames,
                                      uint32_t period_frames,
                                      uint64_t timeout_ns) {
    SHMRingEvent request;
    AlsaIPCResult result;
    uint32_t frame_bytes;

    if (!configuration_valid(format, channels, rate, buffer_frames,
                             period_frames, &frame_bytes))
        return ALSA_IPC_INVALID_ARGUMENT;
    result = client_lock(client);
    if (result != ALSA_IPC_OK)
        return result;
    result = next_request(client, &request, ALSA_IPC_OPCODE_PREPARE);
    if (result == ALSA_IPC_OK) {
        request.payloadSize = ALSA_IPC_PREPARE_SIZE;
        put_u32(request.payload, format);
        put_u32(request.payload + 4, channels);
        put_u32(request.payload + 8, rate);
        put_u32(request.payload + 12, buffer_frames);
        put_u32(request.payload + 16, period_frames);
        result = client_send_and_receive(client, &request, timeout_ns);
        if (result == ALSA_IPC_OK) {
            client->frameBytes = frame_bytes;
            client->bufferFrames = buffer_frames;
        }
    }
    pthread_mutex_unlock(&client->mutex);
    return result;
}

AlsaIPCResult alsa_ipc_client_start(AlsaIPCClient *client,
                                    uint64_t timeout_ns) {
    return client_empty_command(client, ALSA_IPC_OPCODE_START, timeout_ns);
}

AlsaIPCResult alsa_ipc_client_stop(AlsaIPCClient *client,
                                   uint64_t timeout_ns) {
    return client_empty_command(client, ALSA_IPC_OPCODE_STOP, timeout_ns);
}

AlsaIPCResult alsa_ipc_client_pause(AlsaIPCClient *client,
                                    uint64_t timeout_ns) {
    return client_empty_command(client, ALSA_IPC_OPCODE_PAUSE, timeout_ns);
}

AlsaIPCResult alsa_ipc_client_resume(AlsaIPCClient *client,
                                     uint64_t timeout_ns) {
    return client_empty_command(client, ALSA_IPC_OPCODE_RESUME, timeout_ns);
}

AlsaIPCResult alsa_ipc_client_write(AlsaIPCClient *client, const void *data,
                                    uint32_t offset, uint32_t bytes,
                                    uint32_t frames, uint64_t timeout_ns) {
    SHMRingEvent request;
    AlsaIPCResult result;

    if (!data || !bytes || !frames)
        return ALSA_IPC_INVALID_ARGUMENT;
    result = client_lock(client);
    if (result != ALSA_IPC_OK)
        return result;
    if (!client->frameBytes || bytes > client->bulkSize ||
        frames > UINT32_MAX / client->frameBytes ||
        bytes != frames * client->frameBytes) {
        pthread_mutex_unlock(&client->mutex);
        return ALSA_IPC_INVALID_ARGUMENT;
    }
    memcpy(client->bulk, data, bytes);
    __atomic_thread_fence(__ATOMIC_RELEASE);
    result = next_request(client, &request, ALSA_IPC_OPCODE_WRITE);
    if (result == ALSA_IPC_OK) {
        request.payloadSize = ALSA_IPC_WRITE_SIZE;
        put_u32(request.payload, offset);
        put_u32(request.payload + 4, bytes);
        put_u32(request.payload + 8, frames);
        result = client_send_and_receive(client, &request, timeout_ns);
    }
    pthread_mutex_unlock(&client->mutex);
    return result;
}

AlsaIPCResult alsa_ipc_client_drain(AlsaIPCClient *client,
                                    uint64_t timeout_ns) {
    return client_empty_command(client, ALSA_IPC_OPCODE_DRAIN, timeout_ns);
}

AlsaIPCResult alsa_ipc_client_pointer(AlsaIPCClient *client,
                                      uint32_t *frame_out,
                                      uint64_t timeout_ns) {
    SHMRingEvent request;
    AlsaIPCResult result;

    if (!frame_out)
        return ALSA_IPC_INVALID_ARGUMENT;
    result = client_lock(client);
    if (result != ALSA_IPC_OK)
        return result;
    result = next_request(client, &request, ALSA_IPC_OPCODE_POINTER);
    if (result == ALSA_IPC_OK) {
        result = client_send_and_receive(client, &request, timeout_ns);
        if (result == ALSA_IPC_OK) {
            uint32_t frame = __atomic_load_n(&client->lastDetail,
                                             __ATOMIC_ACQUIRE);

            if (!client->bufferFrames || frame >= client->bufferFrames)
                result = client_terminal_result(client,
                                                ALSA_IPC_PROTOCOL_ERROR);
            else
                *frame_out = frame;
        }
    }
    pthread_mutex_unlock(&client->mutex);
    return result;
}

AlsaIPCResult alsa_ipc_client_close(AlsaIPCClient *client,
                                    uint64_t timeout_ns) {
    SHMRingEvent request;
    AlsaIPCResult result;

    if (!client)
        return ALSA_IPC_INVALID_ARGUMENT;
    if (pthread_mutex_lock(&client->mutex))
        return ALSA_IPC_SYSTEM_ERROR;
    if (client->closed) {
        pthread_mutex_unlock(&client->mutex);
        return ALSA_IPC_OK;
    }
    result = next_request(client, &request, ALSA_IPC_OPCODE_CLOSE);
    if (result == ALSA_IPC_OK)
        result = client_send_and_receive(client, &request, timeout_ns);
    client->closed = true;
    shm_ring_close(client->ring, ALSA_IPC_CLOSE_NORMAL);
    pthread_mutex_unlock(&client->mutex);
    return result;
}

uint32_t alsa_ipc_client_bulk_capacity(const AlsaIPCClient *client) {
    return client ? client->bulkSize : 0;
}

uint32_t alsa_ipc_client_last_status(const AlsaIPCClient *client) {
    return client ? __atomic_load_n(&client->lastStatus, __ATOMIC_ACQUIRE) :
           ALSA_IPC_STATUS_INTERNAL;
}

uint32_t alsa_ipc_client_last_detail(const AlsaIPCClient *client) {
    return client ? __atomic_load_n(&client->lastDetail, __ATOMIC_ACQUIRE) : 0;
}

int alsa_ipc_result_errno(const AlsaIPCClient *client, AlsaIPCResult result) {
    switch (result) {
        case ALSA_IPC_OK:
            return 0;
        case ALSA_IPC_WOULD_BLOCK:
            return EAGAIN;
        case ALSA_IPC_BUSY:
            return EBUSY;
        case ALSA_IPC_TIMED_OUT:
            return ETIMEDOUT;
        case ALSA_IPC_DISCONNECTED:
            return ENOTCONN;
        case ALSA_IPC_PROTOCOL_ERROR:
            return EPROTO;
        case ALSA_IPC_BAD_STATE:
            return EBADFD;
        case ALSA_IPC_SINK_ERROR: {
            uint32_t detail = alsa_ipc_client_last_detail(client);

            if (detail > 0 && detail <= 4095)
                return (int) detail;
            return EIO;
        }
        case ALSA_IPC_REMOTE_ERROR:
            return EINVAL;
        case ALSA_IPC_INVALID_ARGUMENT:
            return EINVAL;
        case ALSA_IPC_SYSTEM_ERROR:
        default:
            return EIO;
    }
}

void alsa_ipc_client_destroy(AlsaIPCClient *client) {
    if (!client)
        return;
    if (client->ownsRing) {
        if (!client->closed)
            shm_ring_close(client->ring, ALSA_IPC_CLOSE_SHUTDOWN);
        shm_ring_detach(client->ring);
        shm_client_try_disconnect(client->transport);
        shm_client_try_destroy(client->transport);
    }
    pthread_mutex_destroy(&client->mutex);
    free(client);
}

static uint32_t sink_detail(int result) {
    if (!result)
        return 0;
    if (result < 0)
        return result == INT32_MIN ? EIO : (uint32_t) -result;
    return (uint32_t) result;
}

static void server_close_sink(AlsaIPCServer *server) {
    if (!server->sinkClosed) {
        server->sinkClosed = true;
        server->state = ALSA_STATE_CLOSED;
        if (server->sink.closed)
            server->sink.closed(server->userData);
    }
}

static AlsaIPCResult server_send_event(AlsaIPCServer *server,
                                       SHMRingEvent *event) {
    return map_ring_result(shm_ring_send(server->ring, event,
                                         ALSA_IPC_REPLY_TIMEOUT_NS));
}

static AlsaIPCResult server_send_status(AlsaIPCServer *server,
                                        const SHMRingEvent *request,
                                        AlsaIPCStatusCode code,
                                        uint32_t detail) {
    SHMRingEvent reply;

    memset(&reply, 0, sizeof(reply));
    reply.opcode = ALSA_IPC_OPCODE_STATUS;
    reply.flags = SHM_RING_EVENT_REPLY;
    if (code != ALSA_IPC_STATUS_OK)
        reply.flags |= SHM_RING_EVENT_ERROR;
    reply.serial = request->serial;
    reply.objectId = server->session;
    reply.payloadSize = ALSA_IPC_STATUS_SIZE;
    put_u32(reply.payload, code);
    put_u32(reply.payload + 4, detail);
    put_u32(reply.payload + 8, request->opcode);
    put_u32(reply.payload + 12, 0);
    return server_send_event(server, &reply);
}

static AlsaIPCResult server_protocol_error(AlsaIPCServer *server) {
    shm_ring_close(server->ring, ALSA_IPC_CLOSE_PROTOCOL);
    server->closed = true;
    return ALSA_IPC_PROTOCOL_ERROR;
}

static AlsaIPCResult server_handle_hello(AlsaIPCServer *server,
                                         const SHMRingEvent *request) {
    SHMRingEvent reply;
    uint32_t offered;
    uint32_t required;

    if (server->helloReceived || request->flags || request->serial != 1 ||
        request->objectId || request->payloadSize != ALSA_IPC_HELLO_SIZE ||
        get_u32(request->payload) != ALSA_IPC_MAGIC)
        return server_protocol_error(server);
    if (get_u16(request->payload + 4) != ALSA_IPC_VERSION_MAJOR ||
        get_u16(request->payload + 6) > ALSA_IPC_VERSION_MINOR)
        return server_protocol_error(server);
    offered = get_u32(request->payload + 8);
    required = get_u32(request->payload + 12);
    if ((required & ~ALSA_IPC_CAPS_V1) ||
        (offered & ALSA_IPC_CAPS_V1) != ALSA_IPC_CAPS_V1)
        return server_protocol_error(server);
    memset(&reply, 0, sizeof(reply));
    reply.opcode = ALSA_IPC_OPCODE_HELLO;
    reply.flags = SHM_RING_EVENT_REPLY;
    reply.serial = request->serial;
    reply.objectId = server->session;
    reply.payloadSize = ALSA_IPC_HELLO_REPLY_SIZE;
    put_u32(reply.payload, ALSA_IPC_MAGIC);
    put_u16(reply.payload + 4, ALSA_IPC_VERSION_MAJOR);
    put_u16(reply.payload + 6, get_u16(request->payload + 6));
    put_u32(reply.payload + 8, ALSA_IPC_CAPS_V1);
    put_u32(reply.payload + 12, ALSA_IPC_BULK_SIZE);
    put_u32(reply.payload + 16, ALSA_IPC_RING_CAPACITY);
    server->helloReceived = true;
    server->expectedSerial = 2;
    return server_send_event(server, &reply);
}

static AlsaIPCResult server_validate_request(AlsaIPCServer *server,
                                             const SHMRingEvent *request) {
    if (!server->helloReceived)
        return server_protocol_error(server);
    if (request->objectId != server->session ||
        request->serial != server->expectedSerial ||
        request->serial == UINT64_MAX)
        return server_protocol_error(server);
    server->expectedSerial++;
    return ALSA_IPC_OK;
}

static AlsaIPCResult server_sink_status(AlsaIPCServer *server,
                                        const SHMRingEvent *request,
                                        int sink_result) {
    return server_send_status(server, request,
                              sink_result ? ALSA_IPC_STATUS_SINK_FAILED :
                              ALSA_IPC_STATUS_OK,
                              sink_detail(sink_result));
}

static AlsaIPCResult server_bad_state(AlsaIPCServer *server,
                                      const SHMRingEvent *request) {
    return server_send_status(server, request, ALSA_IPC_STATUS_BAD_STATE,
                              server->state);
}

static AlsaIPCResult server_handle_prepare(AlsaIPCServer *server,
                                           const SHMRingEvent *request) {
    uint32_t format;
    uint32_t channels;
    uint32_t rate;
    uint32_t buffer_frames;
    uint32_t period_frames;
    uint32_t frame_bytes;
    int sink_result;

    if (request->payloadSize != ALSA_IPC_PREPARE_SIZE)
        return server_send_status(server, request,
                                  ALSA_IPC_STATUS_BAD_LENGTH,
                                  request->payloadSize);
    if (server->state == ALSA_STATE_CLOSED)
        return server_bad_state(server, request);
    format = get_u32(request->payload);
    channels = get_u32(request->payload + 4);
    rate = get_u32(request->payload + 8);
    buffer_frames = get_u32(request->payload + 12);
    period_frames = get_u32(request->payload + 16);
    if (!format_valid(format))
        return server_send_status(server, request,
                                  ALSA_IPC_STATUS_BAD_FORMAT, format);
    if (channels < ALSA_IPC_CHANNELS_MIN ||
        channels > ALSA_IPC_CHANNELS_MAX)
        return server_send_status(server, request,
                                  ALSA_IPC_STATUS_BAD_CHANNELS, channels);
    if (rate < ALSA_IPC_RATE_MIN || rate > ALSA_IPC_RATE_MAX)
        return server_send_status(server, request,
                                  ALSA_IPC_STATUS_BAD_RATE, rate);
    if (!configuration_valid(format, channels, rate, buffer_frames,
                             period_frames, &frame_bytes))
        return server_send_status(server, request,
                                  ALSA_IPC_STATUS_BAD_BUFFER,
                                  buffer_frames);
    sink_result = server->sink.prepare(server->userData, format, channels,
                                       rate, buffer_frames, period_frames);
    if (!sink_result) {
        server->frameBytes = frame_bytes;
        server->bufferFrames = buffer_frames;
        server->state = ALSA_STATE_PREPARED;
    }
    return server_sink_status(server, request, sink_result);
}

static AlsaIPCResult server_handle_write(AlsaIPCServer *server,
                                          const SHMRingEvent *request) {
    uint32_t offset;
    uint32_t bytes;
    uint32_t frames;
    int sink_result;

    if (request->payloadSize != ALSA_IPC_WRITE_SIZE)
        return server_send_status(server, request,
                                  ALSA_IPC_STATUS_BAD_LENGTH,
                                  request->payloadSize);
    if (server->state != ALSA_STATE_PREPARED &&
        server->state != ALSA_STATE_RUNNING)
        return server_bad_state(server, request);
    offset = get_u32(request->payload);
    bytes = get_u32(request->payload + 4);
    frames = get_u32(request->payload + 8);
    if (!bytes || !frames || !server->frameBytes || bytes > server->bulkSize ||
        offset >= server->bufferFrames || frames > server->bufferFrames ||
        frames > UINT32_MAX / server->frameBytes ||
        bytes != frames * server->frameBytes)
        return server_send_status(server, request,
                                   ALSA_IPC_STATUS_BAD_WRITE, bytes);
    __atomic_thread_fence(__ATOMIC_ACQUIRE);
    sink_result = server->sink.write(server->userData, server->bulk, offset,
                                     bytes, frames);
    return server_sink_status(server, request, sink_result);
}

static AlsaIPCResult server_handle_request(AlsaIPCServer *server,
                                           const SHMRingEvent *request) {
    AlsaIPCResult result;
    uint32_t pointer_frame;
    int sink_result;

    if (request->opcode == ALSA_IPC_OPCODE_HELLO)
        return server_handle_hello(server, request);
    result = server_validate_request(server, request);
    if (result != ALSA_IPC_OK)
        return result;
    if (request->flags)
        return server_send_status(server, request,
                                  ALSA_IPC_STATUS_BAD_FLAGS,
                                  request->flags);
    if (request->opcode != ALSA_IPC_OPCODE_PREPARE &&
        request->opcode != ALSA_IPC_OPCODE_WRITE && request->payloadSize)
        return server_send_status(server, request,
                                  ALSA_IPC_STATUS_BAD_LENGTH,
                                  request->payloadSize);
    switch (request->opcode) {
        case ALSA_IPC_OPCODE_PREPARE:
            return server_handle_prepare(server, request);
        case ALSA_IPC_OPCODE_START:
            if (server->state != ALSA_STATE_PREPARED)
                return server_bad_state(server, request);
            sink_result = server->sink.start(server->userData);
            if (!sink_result)
                server->state = ALSA_STATE_RUNNING;
            return server_sink_status(server, request, sink_result);
        case ALSA_IPC_OPCODE_STOP:
            if (server->state != ALSA_STATE_PREPARED &&
                server->state != ALSA_STATE_RUNNING &&
                server->state != ALSA_STATE_PAUSED &&
                server->state != ALSA_STATE_STOPPED)
                return server_bad_state(server, request);
            sink_result = server->sink.stop(server->userData);
            if (!sink_result)
                server->state = ALSA_STATE_PREPARED;
            return server_sink_status(server, request, sink_result);
        case ALSA_IPC_OPCODE_PAUSE:
            if (server->state != ALSA_STATE_RUNNING)
                return server_bad_state(server, request);
            sink_result = server->sink.pause(server->userData);
            if (!sink_result)
                server->state = ALSA_STATE_PAUSED;
            return server_sink_status(server, request, sink_result);
        case ALSA_IPC_OPCODE_RESUME:
            if (server->state != ALSA_STATE_PAUSED)
                return server_bad_state(server, request);
            sink_result = server->sink.resume(server->userData);
            if (!sink_result)
                server->state = ALSA_STATE_RUNNING;
            return server_sink_status(server, request, sink_result);
        case ALSA_IPC_OPCODE_WRITE:
            return server_handle_write(server, request);
        case ALSA_IPC_OPCODE_DRAIN:
            if (server->state != ALSA_STATE_PREPARED &&
                server->state != ALSA_STATE_RUNNING)
                return server_bad_state(server, request);
            return server_sink_status(server, request,
                                      server->sink.drain(server->userData));
        case ALSA_IPC_OPCODE_POINTER:
            if (server->state != ALSA_STATE_PREPARED &&
                server->state != ALSA_STATE_RUNNING &&
                server->state != ALSA_STATE_PAUSED &&
                server->state != ALSA_STATE_STOPPED)
                return server_bad_state(server, request);
            pointer_frame = 0;
            sink_result = server->sink.pointer(server->userData,
                                               &pointer_frame);
            if (sink_result)
                return server_sink_status(server, request, sink_result);
            if (pointer_frame >= server->bufferFrames)
                return server_send_status(server, request,
                                          ALSA_IPC_STATUS_INTERNAL,
                                          pointer_frame);
            return server_send_status(server, request, ALSA_IPC_STATUS_OK,
                                      pointer_frame);
        case ALSA_IPC_OPCODE_CLOSE:
            server_close_sink(server);
            result = server_send_status(server, request,
                                        ALSA_IPC_STATUS_OK, 0);
            server->closed = true;
            return result;
        default:
            return server_send_status(server, request,
                                      ALSA_IPC_STATUS_BAD_OPCODE,
                                      request->opcode);
    }
}

AlsaIPCResult alsa_ipc_server_create(AlsaIPCServer **server_out,
                                     SHMRingRegion *ring, void *bulk,
                                     size_t bulk_size, const AlsaIPCSink *sink,
                                     void *user_data) {
    AlsaIPCServer *server;

    if (!server_out || !ring || !bulk || bulk_size != ALSA_IPC_BULK_SIZE ||
        !sink || !sink->prepare || !sink->start || !sink->stop ||
        !sink->pause || !sink->resume || !sink->write || !sink->drain ||
        !sink->pointer)
        return ALSA_IPC_INVALID_ARGUMENT;
    *server_out = NULL;
    server = calloc(1, sizeof(*server));
    if (!server)
        return ALSA_IPC_SYSTEM_ERROR;
    server->ring = ring;
    server->bulk = bulk;
    server->bulkSize = (uint32_t) bulk_size;
    server->sink = *sink;
    server->userData = user_data;
    server->expectedSerial = 1;
    server->state = ALSA_STATE_UNPREPARED;
    server->session = shm_ring_generation(ring);
    if (!server->session) {
        free(server);
        return ALSA_IPC_PROTOCOL_ERROR;
    }
    *server_out = server;
    return ALSA_IPC_OK;
}

static AlsaIPCResult server_terminal_result(AlsaIPCServer *server,
                                            AlsaIPCResult result) {
    shm_ring_close(server->ring,
                   result == ALSA_IPC_PROTOCOL_ERROR ?
                   ALSA_IPC_CLOSE_PROTOCOL : ALSA_IPC_CLOSE_INTERNAL);
    server->closed = true;
    server_close_sink(server);
    return result;
}

AlsaIPCResult alsa_ipc_server_run(AlsaIPCServer *server) {
    SHMRingEvent request;
    AlsaIPCResult result;

    if (!server)
        return ALSA_IPC_INVALID_ARGUMENT;
    while (!__atomic_load_n(&server->stopping, __ATOMIC_ACQUIRE) &&
           !server->closed) {
        result = map_ring_result(shm_ring_receive(
                server->ring, &request, SHM_RING_TIMEOUT_INFINITE));
        if (result == ALSA_IPC_DISCONNECTED)
            break;
        if (result != ALSA_IPC_OK)
            return server_terminal_result(server, result);
        result = server_handle_request(server, &request);
        if (result != ALSA_IPC_OK)
            return server_terminal_result(server, result);
    }
    server_close_sink(server);
    return ALSA_IPC_OK;
}

void alsa_ipc_server_stop(AlsaIPCServer *server) {
    if (!server)
        return;
    __atomic_store_n(&server->stopping, 1, __ATOMIC_RELEASE);
    shm_ring_close(server->ring, ALSA_IPC_CLOSE_SHUTDOWN);
}

void alsa_ipc_server_destroy(AlsaIPCServer *server) {
    if (!server)
        return;
    server_close_sink(server);
    free(server);
}
