#include <shm/drivers/midi_driver.h>

#include <errno.h>
#include <pthread.h>
#include <stdlib.h>
#include <string.h>

#define MIDI_IPC_HELLO_SIZE 16
#define MIDI_IPC_HELLO_REPLY_SIZE 20
#define MIDI_IPC_STATUS_SIZE 16
#define MIDI_IPC_REPLY_TIMEOUT_NS UINT64_C(5000000000)
#define MIDI_IPC_CLIENT_TYPE UINT16_C(1)

struct MidiIPCClient {
    SHMRingRegion *ring;
    SHMClient *transport;
    pthread_mutex_t mutex;
    uint64_t nextSerial;
    uint64_t session;
    bool ownsRing;
    bool closed;
};

struct MidiIPCServer {
    SHMRingRegion *ring;
    MidiIPCSink sink;
    void *userData;
    uint8_t *sysex;
    uint32_t sysexSize;
    uint32_t sysexReceived;
    uint64_t sysexTransfer;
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

static MidiIPCResult map_ring_result(SHMRingResult result) {
    switch (result) {
        case SHM_RING_OK:
            return MIDI_IPC_OK;
        case SHM_RING_WOULD_BLOCK:
            return MIDI_IPC_WOULD_BLOCK;
        case SHM_RING_BUSY:
            return MIDI_IPC_BUSY;
        case SHM_RING_TIMED_OUT:
            return MIDI_IPC_TIMED_OUT;
        case SHM_RING_DISCONNECTED:
            return MIDI_IPC_DISCONNECTED;
        case SHM_RING_PROTOCOL_ERROR:
            return MIDI_IPC_PROTOCOL_ERROR;
        case SHM_RING_INVALID_ARGUMENT:
            return MIDI_IPC_INVALID_ARGUMENT;
        case SHM_RING_SYSTEM_ERROR:
        default:
            return MIDI_IPC_SYSTEM_ERROR;
    }
}

static bool short_message_valid(uint8_t status, uint8_t data1,
                                uint8_t data2, uint8_t length) {
    uint8_t type = status & 0xf0;
    uint8_t expected;

    if (type < 0x80 || type > 0xe0)
        return false;
    expected = type == 0xc0 || type == 0xd0 ? 2 : 3;
    if (length != expected || data1 >= 0x80)
        return false;
    return length == 2 || data2 < 0x80;
}

static bool sysex_message_valid(const uint8_t *message, size_t size) {
    if (!message || size < 2 || size > MIDI_IPC_MAX_SYSEX_SIZE ||
        message[0] != 0xf0 || message[size - 1] != 0xf7)
        return false;
    for (size_t i = 1; i + 1 < size; i++) {
        if (message[i] >= 0x80)
            return false;
    }
    return true;
}

bool midi_ipc_region_size(size_t *size_out) {
    return shm_ring_region_size(MIDI_IPC_RING_CAPACITY, size_out);
}

static MidiIPCResult parse_status(const SHMRingEvent *reply,
                                  uint64_t serial, uint64_t session,
                                  uint32_t opcode, MidiIPCStatus *status) {
    uint16_t allowed_flags = SHM_RING_EVENT_REPLY | SHM_RING_EVENT_ERROR;

    if (reply->opcode != MIDI_IPC_OPCODE_STATUS ||
        !(reply->flags & SHM_RING_EVENT_REPLY) ||
        (reply->flags & ~allowed_flags) || reply->serial != serial ||
        reply->objectId != session || reply->payloadSize != MIDI_IPC_STATUS_SIZE ||
        get_u32(reply->payload + 12))
        return MIDI_IPC_PROTOCOL_ERROR;

    status->code = get_u32(reply->payload);
    status->detail = get_u32(reply->payload + 4);
    status->opcode = get_u32(reply->payload + 8);
    if (status->opcode != opcode ||
        (!!(reply->flags & SHM_RING_EVENT_ERROR) !=
         (status->code != MIDI_IPC_STATUS_OK)))
        return MIDI_IPC_PROTOCOL_ERROR;
    if (status->code == MIDI_IPC_STATUS_OK)
        return MIDI_IPC_OK;
    if (status->code == MIDI_IPC_STATUS_SYNTH_FAILED)
        return MIDI_IPC_SYNTH_ERROR;
    return MIDI_IPC_PROTOCOL_ERROR;
}

static MidiIPCResult client_terminal_result(MidiIPCClient *client,
                                            MidiIPCResult result) {
    if (result != MIDI_IPC_OK && result != MIDI_IPC_SYNTH_ERROR) {
        client->closed = true;
        shm_ring_close(client->ring,
                       result == MIDI_IPC_PROTOCOL_ERROR ?
                       MIDI_IPC_CLOSE_PROTOCOL : MIDI_IPC_CLOSE_INTERNAL);
    }
    return result;
}

static MidiIPCResult client_send_and_receive(MidiIPCClient *client,
                                             SHMRingEvent *request,
                                             uint64_t timeout_ns) {
    SHMRingEvent reply;
    MidiIPCStatus status;
    MidiIPCResult result;

    result = map_ring_result(shm_ring_send(client->ring, request, timeout_ns));
    if (result != MIDI_IPC_OK)
        return client_terminal_result(client, result);
    result = map_ring_result(shm_ring_receive(client->ring, &reply, timeout_ns));
    if (result != MIDI_IPC_OK)
        return client_terminal_result(client, result);
    result = parse_status(&reply, request->serial, client->session,
                          request->opcode, &status);
    return client_terminal_result(client, result);
}

static MidiIPCResult client_hello(MidiIPCClient *client,
                                  uint64_t timeout_ns) {
    SHMRingEvent request;
    SHMRingEvent reply;
    MidiIPCResult result;

    memset(&request, 0, sizeof(request));
    request.opcode = MIDI_IPC_OPCODE_HELLO;
    request.serial = 1;
    request.payloadSize = MIDI_IPC_HELLO_SIZE;
    put_u32(request.payload, MIDI_IPC_MAGIC);
    put_u16(request.payload + 4, MIDI_IPC_VERSION_MAJOR);
    put_u16(request.payload + 6, MIDI_IPC_VERSION_MINOR);
    put_u32(request.payload + 8, MIDI_IPC_CAPS_V1);
    put_u32(request.payload + 12, MIDI_IPC_CAPS_V1);

    result = map_ring_result(shm_ring_send(client->ring, &request, timeout_ns));
    if (result != MIDI_IPC_OK)
        return result;
    result = map_ring_result(shm_ring_receive(client->ring, &reply, timeout_ns));
    if (result != MIDI_IPC_OK)
        return result;
    if (reply.opcode != MIDI_IPC_OPCODE_HELLO ||
        reply.flags != SHM_RING_EVENT_REPLY || reply.serial != 1 ||
        !reply.objectId || reply.payloadSize != MIDI_IPC_HELLO_REPLY_SIZE ||
        get_u32(reply.payload) != MIDI_IPC_MAGIC ||
        get_u16(reply.payload + 4) != MIDI_IPC_VERSION_MAJOR ||
        get_u16(reply.payload + 6) != MIDI_IPC_VERSION_MINOR ||
        get_u32(reply.payload + 8) != MIDI_IPC_CAPS_V1 ||
        get_u32(reply.payload + 12) != MIDI_IPC_MAX_SYSEX_SIZE ||
        get_u32(reply.payload + 16) != MIDI_IPC_SYSEX_FRAGMENT_SIZE)
        return MIDI_IPC_PROTOCOL_ERROR;
    client->session = reply.objectId;
    client->nextSerial = 2;
    return MIDI_IPC_OK;
}

MidiIPCResult midi_ipc_client_attach(MidiIPCClient **client_out,
                                     SHMRingRegion *ring,
                                     uint64_t timeout_ns) {
    MidiIPCClient *client;
    MidiIPCResult result;

    if (!client_out || !ring)
        return MIDI_IPC_INVALID_ARGUMENT;
    *client_out = NULL;
    result = map_ring_result(shm_ring_wait_peer_ready(ring, timeout_ns));
    if (result != MIDI_IPC_OK)
        return result;
    client = calloc(1, sizeof(*client));
    if (!client)
        return MIDI_IPC_SYSTEM_ERROR;
    if (pthread_mutex_init(&client->mutex, NULL)) {
        free(client);
        return MIDI_IPC_SYSTEM_ERROR;
    }
    client->ring = ring;
    result = client_hello(client, timeout_ns);
    if (result != MIDI_IPC_OK) {
        shm_ring_close(ring, MIDI_IPC_CLOSE_PROTOCOL);
        pthread_mutex_destroy(&client->mutex);
        free(client);
        return result;
    }
    *client_out = client;
    return MIDI_IPC_OK;
}

MidiIPCResult midi_ipc_client_connect_from_env(MidiIPCClient **client_out,
                                               uint64_t timeout_ns) {
    MidiIPCClient *client = NULL;
    SHMClient *transport = NULL;
    SHMRingRegion *ring = NULL;
    MidiIPCResult result;
    size_t region_size;

    if (!client_out || !midi_ipc_region_size(&region_size))
        return MIDI_IPC_INVALID_ARGUMENT;
    *client_out = NULL;
    transport = shm_client_create();
    if (!transport)
        return MIDI_IPC_SYSTEM_ERROR;
    if (!shm_client_connect_from_env(transport, MIDI_IPC_CLIENT_TYPE,
                                     region_size)) {
        shm_client_destroy(transport);
        return MIDI_IPC_SYSTEM_ERROR;
    }
    result = map_ring_result(
            shm_ring_client_attach_from_shm_client(&ring, transport));
    if (result != MIDI_IPC_OK)
        goto error;
    result = midi_ipc_client_attach(&client, ring, timeout_ns);
    if (result != MIDI_IPC_OK)
        goto error;
    client->transport = transport;
    client->ownsRing = true;
    *client_out = client;
    return MIDI_IPC_OK;

error:
    if (ring) {
        shm_ring_close(ring, MIDI_IPC_CLOSE_PROTOCOL);
        shm_ring_detach(ring);
    }
    shm_client_try_disconnect(transport);
    shm_client_try_destroy(transport);
    return result;
}

static MidiIPCResult client_lock(MidiIPCClient *client) {
    if (!client)
        return MIDI_IPC_INVALID_ARGUMENT;
    if (pthread_mutex_lock(&client->mutex))
        return MIDI_IPC_SYSTEM_ERROR;
    if (client->closed) {
        pthread_mutex_unlock(&client->mutex);
        return MIDI_IPC_DISCONNECTED;
    }
    return MIDI_IPC_OK;
}

static MidiIPCResult next_request(MidiIPCClient *client,
                                  SHMRingEvent *request,
                                  uint32_t opcode) {
    if (client->nextSerial == UINT64_MAX)
        return client_terminal_result(client, MIDI_IPC_PROTOCOL_ERROR);
    memset(request, 0, sizeof(*request));
    request->opcode = opcode;
    request->serial = client->nextSerial++;
    request->objectId = client->session;
    return MIDI_IPC_OK;
}

MidiIPCResult midi_ipc_client_send_short(MidiIPCClient *client,
                                         uint8_t status, uint8_t data1,
                                         uint8_t data2, uint8_t length,
                                         uint64_t timeout_ns) {
    SHMRingEvent request;
    MidiIPCResult result;

    if (!short_message_valid(status, data1, data2, length))
        return MIDI_IPC_INVALID_ARGUMENT;
    result = client_lock(client);
    if (result != MIDI_IPC_OK)
        return result;
    result = next_request(client, &request, MIDI_IPC_OPCODE_SHORT);
    if (result == MIDI_IPC_OK) {
        request.payloadSize = 4;
        request.payload[0] = status;
        request.payload[1] = data1;
        request.payload[2] = data2;
        request.payload[3] = length;
        result = client_send_and_receive(client, &request, timeout_ns);
    }
    pthread_mutex_unlock(&client->mutex);
    return result;
}

MidiIPCResult midi_ipc_client_send_sysex(MidiIPCClient *client,
                                         const uint8_t *message, size_t size,
                                         uint64_t timeout_ns) {
    SHMRingEvent request;
    MidiIPCResult result;
    uint64_t transfer = 0;
    size_t offset = 0;

    if (!sysex_message_valid(message, size))
        return MIDI_IPC_INVALID_ARGUMENT;
    result = client_lock(client);
    if (result != MIDI_IPC_OK)
        return result;

    while (offset < size && result == MIDI_IPC_OK) {
        size_t fragment = size - offset;
        uint16_t flags = 0;

        if (fragment > MIDI_IPC_SYSEX_FRAGMENT_SIZE)
            fragment = MIDI_IPC_SYSEX_FRAGMENT_SIZE;
        result = next_request(client, &request, MIDI_IPC_OPCODE_SYSEX);
        if (result != MIDI_IPC_OK)
            break;
        if (!offset) {
            transfer = request.serial;
            flags |= MIDI_IPC_SYSEX_FIRST;
        }
        if (offset + fragment == size)
            flags |= MIDI_IPC_SYSEX_LAST;
        request.flags = flags & MIDI_IPC_SYSEX_LAST ?
                        0 : SHM_RING_EVENT_ONE_WAY;
        request.payloadSize = MIDI_IPC_SYSEX_HEADER_SIZE + fragment;
        put_u64(request.payload, transfer);
        put_u32(request.payload + 8, (uint32_t) size);
        put_u32(request.payload + 12, (uint32_t) offset);
        put_u16(request.payload + 16, (uint16_t) fragment);
        put_u16(request.payload + 18, flags);
        put_u32(request.payload + 20, 0);
        memcpy(request.payload + MIDI_IPC_SYSEX_HEADER_SIZE,
               message + offset, fragment);
        if (flags & MIDI_IPC_SYSEX_LAST)
            result = client_send_and_receive(client, &request, timeout_ns);
        else {
            result = map_ring_result(
                    shm_ring_send(client->ring, &request, timeout_ns));
            result = client_terminal_result(client, result);
        }
        offset += fragment;
    }

    pthread_mutex_unlock(&client->mutex);
    return result;
}

MidiIPCResult midi_ipc_client_reset(MidiIPCClient *client,
                                    uint64_t timeout_ns) {
    SHMRingEvent request;
    MidiIPCResult result = client_lock(client);

    if (result != MIDI_IPC_OK)
        return result;
    result = next_request(client, &request, MIDI_IPC_OPCODE_RESET);
    if (result == MIDI_IPC_OK)
        result = client_send_and_receive(client, &request, timeout_ns);
    pthread_mutex_unlock(&client->mutex);
    return result;
}

MidiIPCResult midi_ipc_client_close(MidiIPCClient *client,
                                    uint64_t timeout_ns) {
    SHMRingEvent request;
    MidiIPCResult result;

    if (!client)
        return MIDI_IPC_INVALID_ARGUMENT;
    if (pthread_mutex_lock(&client->mutex))
        return MIDI_IPC_SYSTEM_ERROR;
    if (client->closed) {
        pthread_mutex_unlock(&client->mutex);
        return MIDI_IPC_OK;
    }
    result = next_request(client, &request, MIDI_IPC_OPCODE_CLOSE);
    if (result == MIDI_IPC_OK)
        result = client_send_and_receive(client, &request, timeout_ns);
    client->closed = true;
    shm_ring_close(client->ring, MIDI_IPC_CLOSE_NORMAL);
    pthread_mutex_unlock(&client->mutex);
    return result;
}

void midi_ipc_client_destroy(MidiIPCClient *client) {
    if (!client)
        return;
    if (client->ownsRing) {
        if (!client->closed)
            shm_ring_close(client->ring, MIDI_IPC_CLOSE_SHUTDOWN);
        shm_ring_detach(client->ring);
        shm_client_try_disconnect(client->transport);
        shm_client_try_destroy(client->transport);
    }
    pthread_mutex_destroy(&client->mutex);
    free(client);
}

static void server_close_sink(MidiIPCServer *server) {
    if (!server->sinkClosed) {
        server->sinkClosed = true;
        if (server->sink.closed)
            server->sink.closed(server->userData);
    }
}

static void server_clear_sysex(MidiIPCServer *server) {
    free(server->sysex);
    server->sysex = NULL;
    server->sysexSize = 0;
    server->sysexReceived = 0;
    server->sysexTransfer = 0;
}

static MidiIPCResult server_send_event(MidiIPCServer *server,
                                       SHMRingEvent *event) {
    return map_ring_result(shm_ring_send(server->ring, event,
                                        MIDI_IPC_REPLY_TIMEOUT_NS));
}

static MidiIPCResult server_send_status(MidiIPCServer *server,
                                        const SHMRingEvent *request,
                                        MidiIPCStatusCode code,
                                        uint32_t detail) {
    SHMRingEvent reply;

    memset(&reply, 0, sizeof(reply));
    reply.opcode = MIDI_IPC_OPCODE_STATUS;
    reply.flags = SHM_RING_EVENT_REPLY;
    if (code != MIDI_IPC_STATUS_OK)
        reply.flags |= SHM_RING_EVENT_ERROR;
    reply.serial = request->serial;
    reply.objectId = server->session;
    reply.payloadSize = MIDI_IPC_STATUS_SIZE;
    put_u32(reply.payload, code);
    put_u32(reply.payload + 4, detail);
    put_u32(reply.payload + 8, request->opcode);
    put_u32(reply.payload + 12, 0);
    return server_send_event(server, &reply);
}

static MidiIPCResult server_protocol_error(MidiIPCServer *server) {
    shm_ring_close(server->ring, MIDI_IPC_CLOSE_PROTOCOL);
    server->closed = true;
    return MIDI_IPC_PROTOCOL_ERROR;
}

static MidiIPCResult server_handle_hello(MidiIPCServer *server,
                                         const SHMRingEvent *request) {
    SHMRingEvent reply;
    uint32_t offered;
    uint32_t required;

    if (server->helloReceived || request->flags || request->serial != 1 ||
        request->objectId || request->payloadSize != MIDI_IPC_HELLO_SIZE ||
        get_u32(request->payload) != MIDI_IPC_MAGIC)
        return server_protocol_error(server);
    if (get_u16(request->payload + 4) != MIDI_IPC_VERSION_MAJOR ||
        get_u16(request->payload + 6) > MIDI_IPC_VERSION_MINOR)
        return server_protocol_error(server);
    offered = get_u32(request->payload + 8);
    required = get_u32(request->payload + 12);
    if ((required & ~MIDI_IPC_CAPS_V1) ||
        (offered & MIDI_IPC_CAPS_V1) != MIDI_IPC_CAPS_V1)
        return server_protocol_error(server);

    memset(&reply, 0, sizeof(reply));
    reply.opcode = MIDI_IPC_OPCODE_HELLO;
    reply.flags = SHM_RING_EVENT_REPLY;
    reply.serial = request->serial;
    reply.objectId = server->session;
    reply.payloadSize = MIDI_IPC_HELLO_REPLY_SIZE;
    put_u32(reply.payload, MIDI_IPC_MAGIC);
    put_u16(reply.payload + 4, MIDI_IPC_VERSION_MAJOR);
    put_u16(reply.payload + 6, MIDI_IPC_VERSION_MINOR);
    put_u32(reply.payload + 8, MIDI_IPC_CAPS_V1);
    put_u32(reply.payload + 12, MIDI_IPC_MAX_SYSEX_SIZE);
    put_u32(reply.payload + 16, MIDI_IPC_SYSEX_FRAGMENT_SIZE);
    server->helloReceived = true;
    server->expectedSerial = 2;
    return server_send_event(server, &reply);
}

static MidiIPCResult server_validate_request(MidiIPCServer *server,
                                             const SHMRingEvent *request) {
    if (!server->helloReceived)
        return server_protocol_error(server);
    if (request->objectId != server->session ||
        request->serial != server->expectedSerial ||
        request->serial == UINT64_MAX)
        return server_protocol_error(server);
    server->expectedSerial++;
    return MIDI_IPC_OK;
}

static MidiIPCResult server_handle_short(MidiIPCServer *server,
                                         const SHMRingEvent *request) {
    int synth_result;

    if (request->flags)
        return server_send_status(server, request,
                                  MIDI_IPC_STATUS_BAD_FLAGS, request->flags);
    if (request->payloadSize != 4)
        return server_send_status(server, request,
                                  MIDI_IPC_STATUS_BAD_LENGTH,
                                  request->payloadSize);
    if (!short_message_valid(request->payload[0], request->payload[1],
                             request->payload[2], request->payload[3]))
        return server_send_status(server, request,
                                  MIDI_IPC_STATUS_BAD_MIDI, 0);
    synth_result = server->sink.shortMessage(
            server->userData, request->payload[0], request->payload[1],
            request->payload[2], request->payload[3]);
    return server_send_status(server, request,
                              synth_result ? MIDI_IPC_STATUS_SYNTH_FAILED :
                              MIDI_IPC_STATUS_OK,
                              (uint32_t) synth_result);
}

static MidiIPCResult server_sysex_error(MidiIPCServer *server,
                                        const SHMRingEvent *request,
                                        MidiIPCStatusCode code,
                                        uint32_t detail) {
    bool has_reply = !(request->flags & SHM_RING_EVENT_ONE_WAY);

    server_clear_sysex(server);
    if (has_reply)
        return server_send_status(server, request, code, detail);
    return server_protocol_error(server);
}

static MidiIPCResult server_handle_sysex(MidiIPCServer *server,
                                         const SHMRingEvent *request) {
    const uint8_t *payload = request->payload;
    uint64_t transfer;
    uint32_t total;
    uint32_t offset;
    uint16_t fragment;
    uint16_t flags;
    bool last;
    int synth_result;

    if (request->payloadSize < MIDI_IPC_SYSEX_HEADER_SIZE)
        return server_sysex_error(server, request,
                                  MIDI_IPC_STATUS_BAD_LENGTH,
                                  request->payloadSize);
    transfer = get_u64(payload);
    total = get_u32(payload + 8);
    offset = get_u32(payload + 12);
    fragment = get_u16(payload + 16);
    flags = get_u16(payload + 18);
    last = flags & MIDI_IPC_SYSEX_LAST;
    if (!fragment || fragment > MIDI_IPC_SYSEX_FRAGMENT_SIZE ||
        request->payloadSize != MIDI_IPC_SYSEX_HEADER_SIZE + fragment ||
        get_u32(payload + 20) || (flags & ~MIDI_IPC_SYSEX_FLAGS_MASK) ||
        (!!(request->flags & SHM_RING_EVENT_ONE_WAY) == last))
        return server_sysex_error(server, request,
                                  MIDI_IPC_STATUS_BAD_LENGTH, offset);

    if (flags & MIDI_IPC_SYSEX_FIRST) {
        if (server->sysex || offset || transfer != request->serial ||
            total < 2 || total > MIDI_IPC_MAX_SYSEX_SIZE)
            return server_sysex_error(server, request,
                                      total > MIDI_IPC_MAX_SYSEX_SIZE ?
                                      MIDI_IPC_STATUS_SYSEX_TOO_LARGE :
                                      MIDI_IPC_STATUS_SYSEX_SEQUENCE,
                                      total);
        server->sysex = malloc(total);
        if (!server->sysex)
            return server_sysex_error(server, request,
                                      MIDI_IPC_STATUS_INTERNAL, ENOMEM);
        server->sysexSize = total;
        server->sysexTransfer = transfer;
    } else if (!server->sysex) {
        return server_sysex_error(server, request,
                                  MIDI_IPC_STATUS_SYSEX_SEQUENCE, offset);
    }

    if (transfer != server->sysexTransfer || total != server->sysexSize ||
        offset != server->sysexReceived || offset > total ||
        fragment > total - offset ||
        last != (offset + fragment == total))
        return server_sysex_error(server, request,
                                  MIDI_IPC_STATUS_SYSEX_SEQUENCE, offset);
    memcpy(server->sysex + offset,
           payload + MIDI_IPC_SYSEX_HEADER_SIZE, fragment);
    server->sysexReceived += fragment;
    if (!last)
        return MIDI_IPC_OK;
    if (!sysex_message_valid(server->sysex, server->sysexSize))
        return server_sysex_error(server, request,
                                  MIDI_IPC_STATUS_BAD_MIDI, offset);

    synth_result = server->sink.systemExclusive(
            server->userData, server->sysex, server->sysexSize);
    server_clear_sysex(server);
    return server_send_status(server, request,
                              synth_result ? MIDI_IPC_STATUS_SYNTH_FAILED :
                              MIDI_IPC_STATUS_OK,
                              (uint32_t) synth_result);
}

static MidiIPCResult server_handle_request(MidiIPCServer *server,
                                           const SHMRingEvent *request) {
    MidiIPCResult result;
    int synth_result;

    if (request->opcode == MIDI_IPC_OPCODE_HELLO)
        return server_handle_hello(server, request);
    result = server_validate_request(server, request);
    if (result != MIDI_IPC_OK)
        return result;
    if (server->sysex && request->opcode != MIDI_IPC_OPCODE_SYSEX &&
        request->opcode != MIDI_IPC_OPCODE_RESET &&
        request->opcode != MIDI_IPC_OPCODE_CLOSE) {
        server_clear_sysex(server);
        return server_send_status(server, request,
                                  MIDI_IPC_STATUS_BAD_STATE,
                                  request->opcode);
    }

    switch (request->opcode) {
        case MIDI_IPC_OPCODE_SHORT:
            return server_handle_short(server, request);
        case MIDI_IPC_OPCODE_SYSEX:
            return server_handle_sysex(server, request);
        case MIDI_IPC_OPCODE_RESET:
            if (request->flags || request->payloadSize)
                return server_send_status(server, request,
                                          MIDI_IPC_STATUS_BAD_LENGTH,
                                          request->payloadSize);
            server_clear_sysex(server);
            synth_result = server->sink.reset(server->userData);
            return server_send_status(
                    server, request,
                    synth_result ? MIDI_IPC_STATUS_SYNTH_FAILED :
                    MIDI_IPC_STATUS_OK,
                    (uint32_t) synth_result);
        case MIDI_IPC_OPCODE_CLOSE:
            if (request->flags || request->payloadSize)
                return server_send_status(server, request,
                                          MIDI_IPC_STATUS_BAD_LENGTH,
                                          request->payloadSize);
            server_clear_sysex(server);
            server_close_sink(server);
            result = server_send_status(server, request,
                                        MIDI_IPC_STATUS_OK, 0);
            shm_ring_close(server->ring, MIDI_IPC_CLOSE_NORMAL);
            server->closed = true;
            return result;
        default:
            return server_send_status(server, request,
                                      MIDI_IPC_STATUS_BAD_OPCODE,
                                      request->opcode);
    }
}

MidiIPCResult midi_ipc_server_create(MidiIPCServer **server_out,
                                     SHMRingRegion *ring,
                                     const MidiIPCSink *sink,
                                     void *user_data) {
    MidiIPCServer *server;

    if (!server_out || !ring || !sink || !sink->shortMessage ||
        !sink->systemExclusive || !sink->reset)
        return MIDI_IPC_INVALID_ARGUMENT;
    *server_out = NULL;
    server = calloc(1, sizeof(*server));
    if (!server)
        return MIDI_IPC_SYSTEM_ERROR;
    server->ring = ring;
    server->sink = *sink;
    server->userData = user_data;
    server->expectedSerial = 1;
    server->session = shm_ring_generation(ring);
    if (!server->session) {
        free(server);
        return MIDI_IPC_PROTOCOL_ERROR;
    }
    *server_out = server;
    return MIDI_IPC_OK;
}

static MidiIPCResult server_terminal_result(MidiIPCServer *server,
                                            MidiIPCResult result) {
    shm_ring_close(server->ring,
                   result == MIDI_IPC_PROTOCOL_ERROR ?
                   MIDI_IPC_CLOSE_PROTOCOL : MIDI_IPC_CLOSE_INTERNAL);
    server->closed = true;
    server_close_sink(server);
    return result;
}

MidiIPCResult midi_ipc_server_run(MidiIPCServer *server) {
    SHMRingEvent request;
    MidiIPCResult result;

    if (!server)
        return MIDI_IPC_INVALID_ARGUMENT;
    while (!__atomic_load_n(&server->stopping, __ATOMIC_ACQUIRE) &&
           !server->closed) {
        result = map_ring_result(shm_ring_receive(
                server->ring, &request, SHM_RING_TIMEOUT_INFINITE));
        if (result == MIDI_IPC_DISCONNECTED)
            break;
        if (result != MIDI_IPC_OK)
            return server_terminal_result(server, result);
        result = server_handle_request(server, &request);
        if (result != MIDI_IPC_OK)
            return server_terminal_result(server, result);
    }
    server_close_sink(server);
    return MIDI_IPC_OK;
}

void midi_ipc_server_stop(MidiIPCServer *server) {
    if (!server)
        return;
    __atomic_store_n(&server->stopping, 1, __ATOMIC_RELEASE);
    shm_ring_close(server->ring, MIDI_IPC_CLOSE_SHUTDOWN);
}

void midi_ipc_server_destroy(MidiIPCServer *server) {
    if (!server)
        return;
    server_clear_sysex(server);
    server_close_sink(server);
    free(server);
}
