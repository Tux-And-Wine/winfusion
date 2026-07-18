#ifndef WINFUSION_GAME_CONTROLLER_DRIVER_H
#define WINFUSION_GAME_CONTROLLER_DRIVER_H

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>
#include <shm/shm-ring.h>

#ifdef __cplusplus
extern "C" {
#endif

#define GAME_CONTROLLER_IPC_MAGIC UINT32_C(0x43474657)
#define GAME_CONTROLLER_IPC_VERSION_MAJOR UINT16_C(1)
#define GAME_CONTROLLER_IPC_VERSION_MINOR UINT16_C(0)
#define GAME_CONTROLLER_IPC_CLIENT_TYPE UINT16_C(3)
#define GAME_CONTROLLER_IPC_RING_CAPACITY UINT32_C(128)
#define GAME_CONTROLLER_IPC_MAX_CONTROLLERS UINT32_C(4)
#define GAME_CONTROLLER_IPC_TIMEOUT_INFINITE UINT64_MAX

#define GAME_CONTROLLER_IPC_CAP_STATE UINT32_C(0x00000001)
#define GAME_CONTROLLER_IPC_CAP_MULTIPLE_CONTROLLERS UINT32_C(0x00000002)
#define GAME_CONTROLLER_IPC_CAP_RUMBLE UINT32_C(0x00000004)
#define GAME_CONTROLLER_IPC_CAPS_V1 UINT32_C(0x00000007)

#define GAME_CONTROLLER_IPC_OPCODE_HELLO UINT32_C(0x43470100)
#define GAME_CONTROLLER_IPC_OPCODE_STATE UINT32_C(0x43470101)
#define GAME_CONTROLLER_IPC_OPCODE_RUMBLE UINT32_C(0x43470102)
#define GAME_CONTROLLER_IPC_OPCODE_CLOSE UINT32_C(0x43470103)

#define GAME_CONTROLLER_IPC_CLOSE_NORMAL UINT32_C(0)
#define GAME_CONTROLLER_IPC_CLOSE_PROTOCOL UINT32_C(0x43470001)
#define GAME_CONTROLLER_IPC_CLOSE_INTERNAL UINT32_C(0x43470002)
#define GAME_CONTROLLER_IPC_CLOSE_SHUTDOWN UINT32_C(0x43470003)

typedef enum {
    GAME_CONTROLLER_IPC_OK = 0,
    GAME_CONTROLLER_IPC_WOULD_BLOCK,
    GAME_CONTROLLER_IPC_BUSY,
    GAME_CONTROLLER_IPC_TIMED_OUT,
    GAME_CONTROLLER_IPC_DISCONNECTED,
    GAME_CONTROLLER_IPC_PROTOCOL_ERROR,
    GAME_CONTROLLER_IPC_INVALID_ARGUMENT,
    GAME_CONTROLLER_IPC_SYSTEM_ERROR
} GameControllerIPCResult;

typedef struct {
    uint32_t controllerId;
    uint32_t connected;
    uint64_t sequence;
    uint32_t buttons;
    uint32_t hat;
    int16_t leftX;
    int16_t leftY;
    int16_t rightX;
    int16_t rightY;
    uint16_t leftTrigger;
    uint16_t rightTrigger;
} GameControllerIPCState;

typedef struct {
    uint32_t controllerId;
    uint16_t low;
    uint16_t high;
    uint16_t leftTrigger;
    uint16_t rightTrigger;
    uint32_t durationMs;
} GameControllerIPCRumble;

typedef struct GameControllerIPCClient GameControllerIPCClient;
typedef struct GameControllerIPCServer GameControllerIPCServer;

typedef struct {
    void (*rumble)(void *userData, const GameControllerIPCRumble *rumble);
    void (*closed)(void *userData);
} GameControllerIPCSink;

bool game_controller_ipc_region_size(size_t *sizeOut);
GameControllerIPCResult game_controller_ipc_client_attach(
        GameControllerIPCClient **clientOut, SHMRingRegion *ring,
        uint64_t timeoutNs);
GameControllerIPCResult game_controller_ipc_client_connect_from_env(
        GameControllerIPCClient **clientOut, uint64_t timeoutNs);
GameControllerIPCResult game_controller_ipc_client_connect(
        GameControllerIPCClient **clientOut, uint64_t timeoutNs);
GameControllerIPCResult game_controller_ipc_client_receive_state(
        GameControllerIPCClient *client, GameControllerIPCState *stateOut,
        uint64_t timeoutNs);
GameControllerIPCResult game_controller_ipc_client_send_rumble(
        GameControllerIPCClient *client,
        const GameControllerIPCRumble *rumble, uint64_t timeoutNs);
GameControllerIPCResult game_controller_ipc_client_close(
        GameControllerIPCClient *client, uint64_t timeoutNs);
void game_controller_ipc_client_destroy(GameControllerIPCClient *client);

GameControllerIPCResult game_controller_ipc_server_create(
        GameControllerIPCServer **serverOut, SHMRingRegion *ring,
        const GameControllerIPCSink *sink, void *userData);
GameControllerIPCResult game_controller_ipc_server_run(
        GameControllerIPCServer *server);
GameControllerIPCResult game_controller_ipc_server_publish_state(
        GameControllerIPCServer *server,
        const GameControllerIPCState *state);
void game_controller_ipc_server_stop(GameControllerIPCServer *server);
void game_controller_ipc_server_destroy(GameControllerIPCServer *server);

#ifdef __cplusplus
}
#endif

#endif
