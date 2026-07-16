#ifndef WINFUSION_MIDI_DRIVER_H
#define WINFUSION_MIDI_DRIVER_H

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>
#include <shm/shm-ring.h>

#ifdef __cplusplus
extern "C" {
#endif

#define MIDI_IPC_MAGIC UINT32_C(0x4944494d)
#define MIDI_IPC_VERSION_MAJOR UINT16_C(1)
#define MIDI_IPC_VERSION_MINOR UINT16_C(0)
#define MIDI_IPC_RING_CAPACITY UINT32_C(256)
#define MIDI_IPC_MAX_SYSEX_SIZE UINT32_C(1048576)
#define MIDI_IPC_SYSEX_HEADER_SIZE UINT32_C(24)
#define MIDI_IPC_SYSEX_FRAGMENT_SIZE \
    (SHM_RING_EVENT_PAYLOAD_SIZE - MIDI_IPC_SYSEX_HEADER_SIZE)
#define MIDI_IPC_TIMEOUT_INFINITE UINT64_MAX

#define MIDI_IPC_CAP_SHORT UINT32_C(0x00000001)
#define MIDI_IPC_CAP_SYSEX UINT32_C(0x00000002)
#define MIDI_IPC_CAP_RESET UINT32_C(0x00000004)
#define MIDI_IPC_CAPS_V1 \
    (MIDI_IPC_CAP_SHORT | MIDI_IPC_CAP_SYSEX | MIDI_IPC_CAP_RESET)

#define MIDI_IPC_OPCODE_HELLO UINT32_C(0x4d490100)
#define MIDI_IPC_OPCODE_SHORT UINT32_C(0x4d490101)
#define MIDI_IPC_OPCODE_SYSEX UINT32_C(0x4d490102)
#define MIDI_IPC_OPCODE_RESET UINT32_C(0x4d490110)
#define MIDI_IPC_OPCODE_CLOSE UINT32_C(0x4d490111)
#define MIDI_IPC_OPCODE_STATUS UINT32_C(0x4d490180)

#define MIDI_IPC_SYSEX_FIRST UINT16_C(0x0001)
#define MIDI_IPC_SYSEX_LAST UINT16_C(0x0002)
#define MIDI_IPC_SYSEX_FLAGS_MASK \
    (MIDI_IPC_SYSEX_FIRST | MIDI_IPC_SYSEX_LAST)

#define MIDI_IPC_CLOSE_NORMAL UINT32_C(0)
#define MIDI_IPC_CLOSE_PROTOCOL UINT32_C(0x4d490001)
#define MIDI_IPC_CLOSE_INTERNAL UINT32_C(0x4d490002)
#define MIDI_IPC_CLOSE_SHUTDOWN UINT32_C(0x4d490003)

typedef enum {
    MIDI_IPC_OK = 0,
    MIDI_IPC_WOULD_BLOCK,
    MIDI_IPC_BUSY,
    MIDI_IPC_TIMED_OUT,
    MIDI_IPC_DISCONNECTED,
    MIDI_IPC_PROTOCOL_ERROR,
    MIDI_IPC_SYNTH_ERROR,
    MIDI_IPC_INVALID_ARGUMENT,
    MIDI_IPC_SYSTEM_ERROR
} MidiIPCResult;

typedef enum {
    MIDI_IPC_STATUS_OK = 0,
    MIDI_IPC_STATUS_UNSUPPORTED_VERSION,
    MIDI_IPC_STATUS_REQUIRED_CAPABILITY,
    MIDI_IPC_STATUS_BAD_STATE,
    MIDI_IPC_STATUS_BAD_OBJECT,
    MIDI_IPC_STATUS_BAD_SERIAL,
    MIDI_IPC_STATUS_BAD_FLAGS,
    MIDI_IPC_STATUS_BAD_LENGTH,
    MIDI_IPC_STATUS_BAD_MIDI,
    MIDI_IPC_STATUS_BAD_OPCODE,
    MIDI_IPC_STATUS_SYSEX_SEQUENCE,
    MIDI_IPC_STATUS_SYSEX_TOO_LARGE,
    MIDI_IPC_STATUS_SYNTH_FAILED,
    MIDI_IPC_STATUS_INTERNAL
} MidiIPCStatusCode;

typedef struct {
    uint32_t code;
    uint32_t detail;
    uint32_t opcode;
} MidiIPCStatus;

typedef struct MidiIPCClient MidiIPCClient;
typedef struct MidiIPCServer MidiIPCServer;

typedef struct {
    int (*shortMessage)(void *userData, uint8_t status,
                        uint8_t data1, uint8_t data2, uint8_t length);
    int (*systemExclusive)(void *userData, const uint8_t *message,
                           size_t size);
    int (*reset)(void *userData);
    void (*closed)(void *userData);
} MidiIPCSink;

bool midi_ipc_region_size(size_t *sizeOut);
MidiIPCResult midi_ipc_client_attach(MidiIPCClient **clientOut,
                                     SHMRingRegion *ring,
                                     uint64_t timeoutNs);
MidiIPCResult midi_ipc_client_connect_from_env(MidiIPCClient **clientOut,
                                               uint64_t timeoutNs);
MidiIPCResult midi_ipc_client_send_short(MidiIPCClient *client,
                                         uint8_t status, uint8_t data1,
                                         uint8_t data2, uint8_t length,
                                         uint64_t timeoutNs);
MidiIPCResult midi_ipc_client_send_sysex(MidiIPCClient *client,
                                         const uint8_t *message, size_t size,
                                         uint64_t timeoutNs);
MidiIPCResult midi_ipc_client_reset(MidiIPCClient *client,
                                    uint64_t timeoutNs);
MidiIPCResult midi_ipc_client_close(MidiIPCClient *client,
                                    uint64_t timeoutNs);
void midi_ipc_client_destroy(MidiIPCClient *client);

MidiIPCResult midi_ipc_server_create(MidiIPCServer **serverOut,
                                     SHMRingRegion *ring,
                                     const MidiIPCSink *sink,
                                     void *userData);
MidiIPCResult midi_ipc_server_run(MidiIPCServer *server);
void midi_ipc_server_stop(MidiIPCServer *server);
void midi_ipc_server_destroy(MidiIPCServer *server);

#ifdef __cplusplus
}
#endif

#endif
