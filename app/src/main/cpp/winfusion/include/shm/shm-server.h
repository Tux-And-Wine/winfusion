#ifndef WINFUSION_SHM_SERVER_H
#define WINFUSION_SHM_SERVER_H

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>
#include <sys/types.h>
#include <sys/un.h>
#include <shm/shm-client.h>

#define MAX_EPOLL_EVENT 16
#define MAX_SHM_CLIENTS 64
#define EPOLL_CTRL_SHUTDOWN 1

typedef enum {
    SHM_EVENT_SERVER,
    SHM_EVENT_CONTROL,
    SHM_EVENT_CLIENT
} SHMEventType;

typedef struct {
    SHMEventType type;
    int fd;
} SHMEventSource;

typedef struct SHMClientData_s {
    SHMEventSource source;
    uint64_t id;
    uint8_t request[CLIENT_REQUEST_BUFFER_SIZE];
    size_t requestUsed;
    bool requestReceived;
    int pendingFd;
    struct SHMClientData_s *next;
} SHMClientData;

typedef struct SHMServerData_s {
    char socketPath[sizeof(((struct sockaddr_un *) 0)->sun_path)];
    dev_t socketDevice;
    ino_t socketInode;
    bool socketBound;
    int socketLockFd;
    int epoll_fd;
    SHMEventSource serverSource;
    SHMEventSource controlSource;
    SHMClientData *clients;
    size_t clientCount;
    uint64_t nextClientId;
} SHMServerData;

#endif //WINFUSION_SHM_SERVER_H
