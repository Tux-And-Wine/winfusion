#define _POSIX_C_SOURCE 200809L

#include <ashmem.h>
#include <common/log.h>
#include <jni.h>
#include <shm/drivers/game_controller_driver.h>

#include <pthread.h>
#include <stdint.h>
#include <stdlib.h>
#include <time.h>
#include <unistd.h>
#include <sys/mman.h>

#define GAME_CONTROLLER_DRIVER_EXCEPTION \
    "com/winfusion/core/shm/exception/SHMDriverException"
#define GAME_CONTROLLER_SERVER_EXCEPTION \
    "com/winfusion/core/shm/exception/SHMServerException"
#define GAME_CONTROLLER_CALLBACK_NAME "dispatchRumble"
#define GAME_CONTROLLER_CALLBACK_SIGNATURE "(IIIIII)V"

struct game_controller_driver_handle {
    int memoryFd;
    void *mapping;
    size_t mappingSize;
    SHMRingRegion *ring;
    GameControllerIPCServer *server;
    JavaVM *javaVm;
    jobject callbackTarget;
    jmethodID rumbleMethod;
    pthread_mutex_t callbackMutex;
    bool callbacksAllowed;
};

static uint64_t create_generation(
        const struct game_controller_driver_handle *handle) {
    struct timespec time;
    uint64_t generation;

    if (clock_gettime(CLOCK_MONOTONIC, &time) == -1) {
        time.tv_sec = 0;
        time.tv_nsec = 0;
    }
    generation = (uint64_t) time.tv_sec * UINT64_C(1000000000) +
                 (uint64_t) time.tv_nsec;
    generation ^= (uint64_t) (uintptr_t) handle;
    generation ^= (uint64_t) getpid() << 32;
    return generation ? generation : 1;
}

static void sink_rumble(void *user_data,
                        const GameControllerIPCRumble *rumble) {
    struct game_controller_driver_handle *handle = user_data;
    JNIEnv *env = NULL;
    bool attached = false;
    jint result;

    if (!handle || !rumble)
        return;
    if (pthread_mutex_lock(&handle->callbackMutex))
        return;
    if (!handle->callbacksAllowed || !handle->callbackTarget ||
        !handle->rumbleMethod || !handle->javaVm) {
        pthread_mutex_unlock(&handle->callbackMutex);
        return;
    }

    result = (*handle->javaVm)->GetEnv(handle->javaVm, (void **) &env,
                                       JNI_VERSION_1_6);
    if (result == JNI_EDETACHED) {
        result = (*handle->javaVm)->AttachCurrentThread(
                handle->javaVm, &env, NULL);
        attached = result == JNI_OK;
    }
    if (result == JNI_OK) {
        (*env)->CallVoidMethod(env, handle->callbackTarget,
                               handle->rumbleMethod,
                               (jint) rumble->controllerId,
                               (jint) rumble->low,
                               (jint) rumble->high,
                               (jint) rumble->leftTrigger,
                               (jint) rumble->rightTrigger,
                               (jint) rumble->durationMs);
        if ((*env)->ExceptionCheck(env))
            (*env)->ExceptionClear(env);
    }
    if (attached)
        (*handle->javaVm)->DetachCurrentThread(handle->javaVm);
    pthread_mutex_unlock(&handle->callbackMutex);
}

static void sink_closed(void *user_data) {
    (void) user_data;
}

static void destroy_shared_memory(
        struct game_controller_driver_handle *handle) {
    if (handle->server)
        game_controller_ipc_server_destroy(handle->server);
    handle->server = NULL;
    if (handle->ring) {
        SHMRingResult result = shm_ring_detach(handle->ring);

        if (result != SHM_RING_OK)
            LOGE("GameControllerDriver", "Failed to detach game controller ring: %d",
                 result);
    }
    handle->ring = NULL;
    if (handle->mapping && handle->mappingSize)
        munmap(handle->mapping, handle->mappingSize);
    handle->mapping = NULL;
    handle->mappingSize = 0;
    if (handle->memoryFd >= 0)
        close(handle->memoryFd);
    handle->memoryFd = -1;
}

JNIEXPORT jlong JNICALL
Java_com_winfusion_core_shm_driver_GameControllerDriver_setupGameControllerDriver(
        JNIEnv *env, jobject thiz) {
    struct game_controller_driver_handle *handle;
    jclass clazz;

    handle = calloc(1, sizeof(*handle));
    if (!handle) {
        throwJavaExceptionWithErrno(env, GAME_CONTROLLER_DRIVER_EXCEPTION,
                                    "Failed to allocate game controller driver.");
        return 0;
    }
    handle->memoryFd = -1;
    if ((*env)->GetJavaVM(env, &handle->javaVm) != JNI_OK) {
        throwJavaException(env, GAME_CONTROLLER_DRIVER_EXCEPTION,
                           "Failed to get Java VM.");
        free(handle);
        return 0;
    }
    clazz = (*env)->GetObjectClass(env, thiz);
    if (!clazz) {
        throwJavaException(env, GAME_CONTROLLER_DRIVER_EXCEPTION,
                           "Failed to inspect game controller driver.");
        free(handle);
        return 0;
    }
    handle->rumbleMethod = (*env)->GetMethodID(
            env, clazz, GAME_CONTROLLER_CALLBACK_NAME,
            GAME_CONTROLLER_CALLBACK_SIGNATURE);
    (*env)->DeleteLocalRef(env, clazz);
    if (!handle->rumbleMethod) {
        if ((*env)->ExceptionCheck(env))
            (*env)->ExceptionClear(env);
        throwJavaException(env, GAME_CONTROLLER_DRIVER_EXCEPTION,
                           "Failed to resolve game controller rumble callback.");
        free(handle);
        return 0;
    }
    handle->callbackTarget = (*env)->NewGlobalRef(env, thiz);
    if (!handle->callbackTarget) {
        if ((*env)->ExceptionCheck(env))
            (*env)->ExceptionClear(env);
        throwJavaException(env, GAME_CONTROLLER_DRIVER_EXCEPTION,
                           "Failed to retain game controller driver.");
        free(handle);
        return 0;
    }
    if (pthread_mutex_init(&handle->callbackMutex, NULL)) {
        throwJavaException(env, GAME_CONTROLLER_DRIVER_EXCEPTION,
                           "Failed to initialize game controller callback lock.");
        (*env)->DeleteGlobalRef(env, handle->callbackTarget);
        free(handle);
        return 0;
    }
    handle->callbacksAllowed = true;
    return (jlong) (uintptr_t) handle;
}

JNIEXPORT jint JNICALL
Java_com_winfusion_core_shm_driver_GameControllerDriver_setupSharedMemory(
        JNIEnv *env, jobject thiz, jlong native_handle) {
    struct game_controller_driver_handle *handle =
            (struct game_controller_driver_handle *) (uintptr_t) native_handle;
    GameControllerIPCSink sink;
    GameControllerIPCResult ipc_result;
    SHMRingResult ring_result;
    SHMRingRegion *ring = NULL;
    GameControllerIPCServer *server = NULL;
    void *mapping = MAP_FAILED;
    size_t mapping_size;
    int memory_fd = -1;

    (void) thiz;
    if (!handle || handle->memoryFd >= 0) {
        throwJavaException(env, GAME_CONTROLLER_DRIVER_EXCEPTION,
                           "Invalid game controller driver state.");
        return -1;
    }
    if (!game_controller_ipc_region_size(&mapping_size)) {
        throwJavaException(env, GAME_CONTROLLER_DRIVER_EXCEPTION,
                           "Failed to calculate game controller shared memory size.");
        return -1;
    }
    memory_fd = ashmem_create_region("WinfusionGameController", mapping_size);
    if (memory_fd < 0) {
        throwJavaExceptionWithErrno(
                env, GAME_CONTROLLER_DRIVER_EXCEPTION,
                "Failed to create game controller shared memory.");
        return -1;
    }
    mapping = mmap(NULL, mapping_size, PROT_READ | PROT_WRITE,
                   MAP_SHARED, memory_fd, 0);
    if (mapping == MAP_FAILED) {
        throwJavaExceptionWithErrno(
                env, GAME_CONTROLLER_DRIVER_EXCEPTION,
                "Failed to map game controller shared memory.");
        goto error;
    }
    ring_result = shm_ring_server_initialize(
            &ring, mapping, mapping_size, GAME_CONTROLLER_IPC_RING_CAPACITY,
            create_generation(handle));
    if (ring_result != SHM_RING_OK) {
        throwJavaException(env, GAME_CONTROLLER_DRIVER_EXCEPTION,
                           "Failed to initialize game controller ring: %d",
                           ring_result);
        goto error;
    }
    sink.rumble = sink_rumble;
    sink.closed = sink_closed;
    ipc_result = game_controller_ipc_server_create(&server, ring, &sink, handle);
    if (ipc_result != GAME_CONTROLLER_IPC_OK) {
        throwJavaException(env, GAME_CONTROLLER_DRIVER_EXCEPTION,
                           "Failed to initialize game controller IPC server: %d",
                           ipc_result);
        goto error;
    }

    handle->memoryFd = memory_fd;
    handle->mapping = mapping;
    handle->mappingSize = mapping_size;
    handle->ring = ring;
    handle->server = server;
    return memory_fd;

error:
    if (server)
        game_controller_ipc_server_destroy(server);
    if (ring)
        shm_ring_detach(ring);
    if (mapping != MAP_FAILED)
        munmap(mapping, mapping_size);
    if (memory_fd >= 0)
        close(memory_fd);
    return -1;
}

JNIEXPORT void JNICALL
Java_com_winfusion_core_shm_driver_GameControllerDriver_publishStateNative(
        JNIEnv *env, jobject thiz, jlong native_handle, jint controller_id,
        jint connected, jlong sequence, jint buttons, jint hat,
        jshort left_x, jshort left_y, jshort right_x, jshort right_y,
        jint left_trigger, jint right_trigger) {
    struct game_controller_driver_handle *handle =
            (struct game_controller_driver_handle *) (uintptr_t) native_handle;
    GameControllerIPCState state;
    GameControllerIPCResult result;

    (void) thiz;
    if (!handle || !handle->server || controller_id < 0 ||
        (uint32_t) controller_id >= GAME_CONTROLLER_IPC_MAX_CONTROLLERS ||
        connected < 0 || connected > 1 || sequence < 0 || hat < 0 || hat > 8 ||
        left_trigger < 0 || left_trigger > UINT16_MAX ||
        right_trigger < 0 || right_trigger > UINT16_MAX) {
        throwJavaException(env, GAME_CONTROLLER_DRIVER_EXCEPTION,
                           "Invalid game controller state.");
        return;
    }
    state.controllerId = (uint32_t) controller_id;
    state.connected = (uint32_t) connected;
    state.sequence = (uint64_t) sequence;
    state.buttons = (uint32_t) buttons;
    state.hat = (uint32_t) hat;
    state.leftX = (int16_t) left_x;
    state.leftY = (int16_t) left_y;
    state.rightX = (int16_t) right_x;
    state.rightY = (int16_t) right_y;
    state.leftTrigger = (uint16_t) left_trigger;
    state.rightTrigger = (uint16_t) right_trigger;
    result = game_controller_ipc_server_publish_state(handle->server, &state);
    if (result != GAME_CONTROLLER_IPC_OK &&
        result != GAME_CONTROLLER_IPC_DISCONNECTED)
        throwJavaException(env, GAME_CONTROLLER_DRIVER_EXCEPTION,
                           "Failed to publish game controller state: %d",
                           result);
}

JNIEXPORT void JNICALL
Java_com_winfusion_core_shm_driver_GameControllerDriver_startDriverLoop(
        JNIEnv *env, jobject thiz, jlong native_handle) {
    struct game_controller_driver_handle *handle =
            (struct game_controller_driver_handle *) (uintptr_t) native_handle;
    GameControllerIPCResult result;

    (void) thiz;
    if (!handle || !handle->server) {
        throwJavaException(env, GAME_CONTROLLER_SERVER_EXCEPTION,
                           "Invalid game controller driver state.");
        return;
    }
    result = game_controller_ipc_server_run(handle->server);
    if (result != GAME_CONTROLLER_IPC_OK &&
        result != GAME_CONTROLLER_IPC_DISCONNECTED)
        throwJavaException(env, GAME_CONTROLLER_SERVER_EXCEPTION,
                           "Game controller driver loop failed: %d", result);
}

JNIEXPORT void JNICALL
Java_com_winfusion_core_shm_driver_GameControllerDriver_stopDriverLoop(
        JNIEnv *env, jobject thiz, jlong native_handle) {
    struct game_controller_driver_handle *handle =
            (struct game_controller_driver_handle *) (uintptr_t) native_handle;

    (void) env;
    (void) thiz;
    if (handle && handle->server)
        game_controller_ipc_server_stop(handle->server);
}

JNIEXPORT void JNICALL
Java_com_winfusion_core_shm_driver_GameControllerDriver_doClean(
        JNIEnv *env, jobject thiz, jlong native_handle) {
    struct game_controller_driver_handle *handle =
            (struct game_controller_driver_handle *) (uintptr_t) native_handle;
    jobject callback_target;

    (void) thiz;
    if (!handle)
        return;
    pthread_mutex_lock(&handle->callbackMutex);
    handle->callbacksAllowed = false;
    callback_target = handle->callbackTarget;
    handle->callbackTarget = NULL;
    handle->rumbleMethod = NULL;
    if (callback_target)
        (*env)->DeleteGlobalRef(env, callback_target);
    pthread_mutex_unlock(&handle->callbackMutex);
    if (handle->server)
        game_controller_ipc_server_stop(handle->server);
    destroy_shared_memory(handle);
    pthread_mutex_destroy(&handle->callbackMutex);
    free(handle);
}
