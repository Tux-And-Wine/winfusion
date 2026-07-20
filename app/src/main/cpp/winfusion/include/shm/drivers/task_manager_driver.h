#ifndef WINFUSION_TASK_MANAGER_DRIVER_H
#define WINFUSION_TASK_MANAGER_DRIVER_H

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>
#include <shm/shm-ring.h>

#ifdef __cplusplus
extern "C" {
#endif

#define TASK_MANAGER_IPC_MAGIC UINT32_C(0x544d4657)
#define TASK_MANAGER_IPC_VERSION_MAJOR UINT16_C(1)
#define TASK_MANAGER_IPC_VERSION_MINOR UINT16_C(0)
#define TASK_MANAGER_IPC_CLIENT_TYPE UINT16_C(4)
#define TASK_MANAGER_IPC_RING_CAPACITY UINT32_C(128)
#define TASK_MANAGER_IPC_MAX_PROCESSES UINT32_C(64)
#define TASK_MANAGER_IPC_NAME_SIZE UINT32_C(64)
#define TASK_MANAGER_IPC_TIMEOUT_INFINITE UINT64_MAX

#define TASK_MANAGER_IPC_CAP_LIST UINT32_C(0x00000001)
#define TASK_MANAGER_IPC_CAP_KILL UINT32_C(0x00000002)
#define TASK_MANAGER_IPC_CAP_EXEC UINT32_C(0x00000004)
#define TASK_MANAGER_IPC_CAP_AFFINITY UINT32_C(0x00000008)
#define TASK_MANAGER_IPC_CAP_BRING_FRONT UINT32_C(0x00000010)
#define TASK_MANAGER_IPC_CAPS_V1 (TASK_MANAGER_IPC_CAP_LIST | \
                                   TASK_MANAGER_IPC_CAP_KILL | \
                                   TASK_MANAGER_IPC_CAP_EXEC | \
                                   TASK_MANAGER_IPC_CAP_AFFINITY | \
                                   TASK_MANAGER_IPC_CAP_BRING_FRONT)

#define TASK_MANAGER_IPC_OPCODE_HELLO UINT32_C(0x544d0100)
#define TASK_MANAGER_IPC_OPCODE_PROCESS UINT32_C(0x544d0101)
#define TASK_MANAGER_IPC_OPCODE_LIST_DONE UINT32_C(0x544d0102)
#define TASK_MANAGER_IPC_OPCODE_KILL UINT32_C(0x544d0103)
#define TASK_MANAGER_IPC_OPCODE_EXEC UINT32_C(0x544d0104)
#define TASK_MANAGER_IPC_OPCODE_AFFINITY UINT32_C(0x544d0105)
#define TASK_MANAGER_IPC_OPCODE_BRING_FRONT UINT32_C(0x544d0106)
#define TASK_MANAGER_IPC_OPCODE_CLOSE UINT32_C(0x544d0107)
#define TASK_MANAGER_IPC_OPCODE_STATUS UINT32_C(0x544d0180)

#define TASK_MANAGER_IPC_CLOSE_NORMAL UINT32_C(0)
#define TASK_MANAGER_IPC_CLOSE_PROTOCOL UINT32_C(0x544d0001)
#define TASK_MANAGER_IPC_CLOSE_INTERNAL UINT32_C(0x544d0002)
#define TASK_MANAGER_IPC_CLOSE_SHUTDOWN UINT32_C(0x544d0003)

#define TASK_MANAGER_IPC_KILL_BY_PID UINT32_C(1)
#define TASK_MANAGER_IPC_KILL_BY_NAME UINT32_C(2)

typedef enum {
    TASK_MANAGER_IPC_OK = 0,
    TASK_MANAGER_IPC_WOULD_BLOCK,
    TASK_MANAGER_IPC_BUSY,
    TASK_MANAGER_IPC_TIMED_OUT,
    TASK_MANAGER_IPC_DISCONNECTED,
    TASK_MANAGER_IPC_PROTOCOL_ERROR,
    TASK_MANAGER_IPC_INVALID_ARGUMENT,
    TASK_MANAGER_IPC_SYSTEM_ERROR
} TaskManagerIPCResult;

typedef enum {
    TASK_MANAGER_IPC_STATUS_OK = 0,
    TASK_MANAGER_IPC_STATUS_UNSUPPORTED_VERSION,
    TASK_MANAGER_IPC_STATUS_REQUIRED_CAPABILITY,
    TASK_MANAGER_IPC_STATUS_BAD_STATE,
    TASK_MANAGER_IPC_STATUS_BAD_SERIAL,
    TASK_MANAGER_IPC_STATUS_BAD_SESSION,
    TASK_MANAGER_IPC_STATUS_BAD_FLAGS,
    TASK_MANAGER_IPC_STATUS_BAD_LENGTH,
    TASK_MANAGER_IPC_STATUS_BAD_OPCODE,
    TASK_MANAGER_IPC_STATUS_FAILED,
    TASK_MANAGER_IPC_STATUS_INTERNAL
} TaskManagerIPCStatusCode;

typedef struct {
    uint32_t code;
    uint32_t detail;
    uint32_t opcode;
} TaskManagerIPCStatus;

typedef struct {
    uint32_t pid;
    uint32_t affinityMask;
    uint64_t memoryUsage;
    uint32_t wow64Process;
    uint32_t reserved;
    char name[TASK_MANAGER_IPC_NAME_SIZE];
} TaskManagerIPCProcess;

typedef struct {
    uint32_t mode;
    uint32_t pid;
    char name[TASK_MANAGER_IPC_NAME_SIZE];
} TaskManagerIPCKill;

typedef struct {
    uint32_t pid;
    uint32_t affinityMask;
    char name[TASK_MANAGER_IPC_NAME_SIZE];
} TaskManagerIPCAffinity;

typedef struct {
    char command[TASK_MANAGER_IPC_NAME_SIZE];
    char parameters[TASK_MANAGER_IPC_NAME_SIZE];
} TaskManagerIPCExec;

typedef struct {
    char name[TASK_MANAGER_IPC_NAME_SIZE];
    uint64_t windowHandle;
} TaskManagerIPCBringFront;

typedef struct TaskManagerIPCClient TaskManagerIPCClient;
typedef struct TaskManagerIPCServer TaskManagerIPCServer;

typedef struct {
    void (*process)(void *userData, const TaskManagerIPCProcess *process,
                    uint32_t index, uint32_t count);
    void (*list_done)(void *userData, uint32_t count);
    void (*closed)(void *userData);
} TaskManagerIPCSink;

bool task_manager_ipc_region_size(size_t *sizeOut);

TaskManagerIPCResult task_manager_ipc_client_attach(
        TaskManagerIPCClient **clientOut, SHMRingRegion *ring,
        uint64_t timeoutNs);
TaskManagerIPCResult task_manager_ipc_client_connect_from_env(
        TaskManagerIPCClient **clientOut, uint64_t timeoutNs);
TaskManagerIPCResult task_manager_ipc_client_publish_process(
        TaskManagerIPCClient *client, const TaskManagerIPCProcess *process,
        uint32_t index, uint32_t count, uint64_t timeoutNs);
TaskManagerIPCResult task_manager_ipc_client_list_done(
        TaskManagerIPCClient *client, uint32_t count, uint64_t timeoutNs);
TaskManagerIPCResult task_manager_ipc_client_receive_command(
        TaskManagerIPCClient *client, SHMRingEvent *eventOut,
        uint64_t timeoutNs);
TaskManagerIPCResult task_manager_ipc_client_close(
        TaskManagerIPCClient *client, uint64_t timeoutNs);
void task_manager_ipc_client_destroy(TaskManagerIPCClient *client);

TaskManagerIPCResult task_manager_ipc_server_create(
        TaskManagerIPCServer **serverOut, SHMRingRegion *ring,
        const TaskManagerIPCSink *sink, void *userData);
TaskManagerIPCResult task_manager_ipc_server_run(TaskManagerIPCServer *server);
TaskManagerIPCResult task_manager_ipc_server_kill(
        TaskManagerIPCServer *server, const TaskManagerIPCKill *kill);
TaskManagerIPCResult task_manager_ipc_server_exec(
        TaskManagerIPCServer *server, const TaskManagerIPCExec *exec);
TaskManagerIPCResult task_manager_ipc_server_affinity(
        TaskManagerIPCServer *server, const TaskManagerIPCAffinity *affinity);
TaskManagerIPCResult task_manager_ipc_server_bring_front(
        TaskManagerIPCServer *server, const TaskManagerIPCBringFront *bring);
void task_manager_ipc_server_stop(TaskManagerIPCServer *server);
void task_manager_ipc_server_destroy(TaskManagerIPCServer *server);

#ifdef __cplusplus
}
#endif

#endif
