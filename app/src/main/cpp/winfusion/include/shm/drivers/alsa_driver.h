#ifndef WINFUSION_ALSA_DRIVER_H
#define WINFUSION_ALSA_DRIVER_H

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>
#include <shm/shm-ring.h>

#ifdef __cplusplus
extern "C" {
#endif

#define ALSA_IPC_MAGIC UINT32_C(0x41534657)
#define ALSA_IPC_VERSION_MAJOR UINT16_C(1)
#define ALSA_IPC_VERSION_MINOR UINT16_C(1)
#define ALSA_IPC_CLIENT_TYPE UINT16_C(2)
#define ALSA_IPC_RING_CAPACITY UINT32_C(64)
#define ALSA_IPC_BULK_SIZE UINT32_C(262144)
#define ALSA_IPC_TIMEOUT_INFINITE UINT64_MAX

#define ALSA_IPC_CAP_PLAYBACK UINT32_C(0x00000001)
#define ALSA_IPC_CAP_INTERLEAVED UINT32_C(0x00000002)
#define ALSA_IPC_CAP_S16_LE UINT32_C(0x00000004)
#define ALSA_IPC_CAP_FLOAT_LE UINT32_C(0x00000008)
#define ALSA_IPC_CAP_PAUSE UINT32_C(0x00000010)
#define ALSA_IPC_CAP_POINTER UINT32_C(0x00000020)
#define ALSA_IPC_CAP_RING_OFFSET UINT32_C(0x00000040)
#define ALSA_IPC_CAPS_V1 (ALSA_IPC_CAP_PLAYBACK | ALSA_IPC_CAP_INTERLEAVED | \
                           ALSA_IPC_CAP_S16_LE | ALSA_IPC_CAP_FLOAT_LE | \
                           ALSA_IPC_CAP_PAUSE | ALSA_IPC_CAP_POINTER | \
                           ALSA_IPC_CAP_RING_OFFSET)

#define ALSA_IPC_OPCODE_HELLO UINT32_C(0x414c0100)
#define ALSA_IPC_OPCODE_PREPARE UINT32_C(0x414c0101)
#define ALSA_IPC_OPCODE_START UINT32_C(0x414c0102)
#define ALSA_IPC_OPCODE_STOP UINT32_C(0x414c0103)
#define ALSA_IPC_OPCODE_PAUSE UINT32_C(0x414c0104)
#define ALSA_IPC_OPCODE_RESUME UINT32_C(0x414c0105)
#define ALSA_IPC_OPCODE_WRITE UINT32_C(0x414c0106)
#define ALSA_IPC_OPCODE_DRAIN UINT32_C(0x414c0107)
#define ALSA_IPC_OPCODE_POINTER UINT32_C(0x414c0108)
#define ALSA_IPC_OPCODE_CLOSE UINT32_C(0x414c0109)
#define ALSA_IPC_OPCODE_STATUS UINT32_C(0x414c0180)

#define ALSA_IPC_CLOSE_NORMAL UINT32_C(0)
#define ALSA_IPC_CLOSE_PROTOCOL UINT32_C(0x414c0001)
#define ALSA_IPC_CLOSE_INTERNAL UINT32_C(0x414c0002)
#define ALSA_IPC_CLOSE_SHUTDOWN UINT32_C(0x414c0003)

#define ALSA_IPC_FORMAT_S16_LE UINT32_C(1)
#define ALSA_IPC_FORMAT_FLOAT_LE UINT32_C(2)

#define ALSA_IPC_RATE_MIN UINT32_C(8000)
#define ALSA_IPC_RATE_MAX UINT32_C(192000)
#define ALSA_IPC_CHANNELS_MIN UINT32_C(1)
#define ALSA_IPC_CHANNELS_MAX UINT32_C(2)

#define ALSA_IPC_DEFAULT_TIMEOUT_NS UINT64_C(5000000000)

typedef enum {
    ALSA_IPC_OK = 0,
    ALSA_IPC_WOULD_BLOCK,
    ALSA_IPC_BUSY,
    ALSA_IPC_TIMED_OUT,
    ALSA_IPC_DISCONNECTED,
    ALSA_IPC_PROTOCOL_ERROR,
    ALSA_IPC_BAD_STATE,
    ALSA_IPC_SINK_ERROR,
    ALSA_IPC_REMOTE_ERROR,
    ALSA_IPC_INVALID_ARGUMENT,
    ALSA_IPC_SYSTEM_ERROR
} AlsaIPCResult;

typedef enum {
    ALSA_IPC_STATUS_OK = 0,
    ALSA_IPC_STATUS_UNSUPPORTED_VERSION,
    ALSA_IPC_STATUS_REQUIRED_CAPABILITY,
    ALSA_IPC_STATUS_BAD_STATE,
    ALSA_IPC_STATUS_BAD_SERIAL,
    ALSA_IPC_STATUS_BAD_SESSION,
    ALSA_IPC_STATUS_BAD_FLAGS,
    ALSA_IPC_STATUS_BAD_LENGTH,
    ALSA_IPC_STATUS_BAD_FORMAT,
    ALSA_IPC_STATUS_BAD_CHANNELS,
    ALSA_IPC_STATUS_BAD_RATE,
    ALSA_IPC_STATUS_BAD_BUFFER,
    ALSA_IPC_STATUS_BAD_WRITE,
    ALSA_IPC_STATUS_BAD_OPCODE,
    ALSA_IPC_STATUS_SINK_FAILED,
    ALSA_IPC_STATUS_INTERNAL
} AlsaIPCStatusCode;

typedef struct {
    uint32_t code;
    uint32_t detail;
    uint32_t opcode;
} AlsaIPCStatus;

typedef struct AlsaIPCClient AlsaIPCClient;
typedef struct AlsaIPCServer AlsaIPCServer;

typedef struct {
    int (*prepare)(void *userData, uint32_t format, uint32_t channels,
                   uint32_t rate, uint32_t bufferFrames,
                   uint32_t periodFrames);
    int (*start)(void *userData);
    int (*stop)(void *userData);
    int (*pause)(void *userData);
    int (*resume)(void *userData);
    int (*write)(void *userData, const void *data, uint32_t offset,
                 uint32_t bytes, uint32_t frames);
    int (*drain)(void *userData);
    int (*pointer)(void *userData, uint32_t *frameOut);
    void (*closed)(void *userData);
} AlsaIPCSink;

bool alsa_ipc_ring_size(size_t *sizeOut);
bool alsa_ipc_region_size(size_t *sizeOut);
void *alsa_ipc_bulk_from_mapping(void *mapping, size_t mappingSize);
AlsaIPCResult alsa_ipc_client_attach(AlsaIPCClient **clientOut,
                                     SHMRingRegion *ring, void *bulk,
                                     size_t bulkSize, uint64_t timeoutNs);
AlsaIPCResult alsa_ipc_client_connect_from_env(AlsaIPCClient **clientOut,
                                               uint64_t timeoutNs);
AlsaIPCResult alsa_ipc_client_prepare(AlsaIPCClient *client, uint32_t format,
                                      uint32_t channels, uint32_t rate,
                                      uint32_t bufferFrames,
                                      uint32_t periodFrames,
                                      uint64_t timeoutNs);
AlsaIPCResult alsa_ipc_client_start(AlsaIPCClient *client,
                                    uint64_t timeoutNs);
AlsaIPCResult alsa_ipc_client_stop(AlsaIPCClient *client,
                                   uint64_t timeoutNs);
AlsaIPCResult alsa_ipc_client_pause(AlsaIPCClient *client,
                                    uint64_t timeoutNs);
AlsaIPCResult alsa_ipc_client_resume(AlsaIPCClient *client,
                                     uint64_t timeoutNs);
AlsaIPCResult alsa_ipc_client_write(AlsaIPCClient *client, const void *data,
                                    uint32_t offset, uint32_t bytes,
                                    uint32_t frames, uint64_t timeoutNs);
AlsaIPCResult alsa_ipc_client_drain(AlsaIPCClient *client,
                                    uint64_t timeoutNs);
AlsaIPCResult alsa_ipc_client_pointer(AlsaIPCClient *client,
                                      uint32_t *frameOut,
                                      uint64_t timeoutNs);
AlsaIPCResult alsa_ipc_client_close(AlsaIPCClient *client,
                                    uint64_t timeoutNs);
uint32_t alsa_ipc_client_bulk_capacity(const AlsaIPCClient *client);
uint32_t alsa_ipc_client_last_status(const AlsaIPCClient *client);
uint32_t alsa_ipc_client_last_detail(const AlsaIPCClient *client);
int alsa_ipc_result_errno(const AlsaIPCClient *client, AlsaIPCResult result);
void alsa_ipc_client_destroy(AlsaIPCClient *client);

AlsaIPCResult alsa_ipc_server_create(AlsaIPCServer **serverOut,
                                     SHMRingRegion *ring, void *bulk,
                                     size_t bulkSize, const AlsaIPCSink *sink,
                                     void *userData);
AlsaIPCResult alsa_ipc_server_run(AlsaIPCServer *server);
void alsa_ipc_server_stop(AlsaIPCServer *server);
void alsa_ipc_server_destroy(AlsaIPCServer *server);

#ifdef __cplusplus
}
#endif

#endif
