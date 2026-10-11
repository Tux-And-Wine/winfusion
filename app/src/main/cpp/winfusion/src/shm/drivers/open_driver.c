#define _POSIX_C_SOURCE 200809L

#include <ashmem.h>
#include <common/log.h>
#include <jni.h>
#include <shm/drivers/open_driver.h>

#include <limits.h>
#include <pthread.h>
#include <stdint.h>
#include <stdlib.h>
#include <time.h>
#include <unistd.h>
#include <sys/mman.h>

#define OPEN_DRIVER_EXCEPTION "com/winfusion/core/shm/exception/SHMDriverException"
#define OPEN_DRIVER_SERVER_EXCEPTION \
    "com/winfusion/core/shm/exception/SHMServerException"
#define OPEN_DRIVER_CALLBACK_NAME "dispatchOpen"
#define OPEN_DRIVER_CALLBACK_SIGNATURE "([B)I"

struct open_driver_handle {
    int memoryFd;
    void *mapping;
    size_t mappingSize;
    SHMRingRegion *ring;
    OpenIPCServer *server;
    JavaVM *javaVm;
    jobject callbackTarget;
    jmethodID openMethod;
    pthread_mutex_t callbackMutex;
    bool callbacksAllowed;
};

static uint64_t create_generation(const struct open_driver_handle *handle) {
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

/**
 * 整串目标已收齐，交给 Java 侧决定怎么处理（默认走安卓浏览器）。
 * <p>
 * 这个方法在驱动自己的循环线程上被调用（就是调用 {@code startDriverLoop} 的那个
 * Java 线程），所以是同步拿返回值的：宿主返回的状态会被原样回给 rootfs 里的
 * {@code open} 程序当退出码依据——异步派发就拿不到这个状态了。
 * 宿主那边只做一次 {@code startActivity}，不会阻塞这条循环。
 * </p>
 */
static uint32_t sink_target(void *user_data, const char *target,
                            uint32_t length) {
    struct open_driver_handle *handle = user_data;
    JNIEnv *env = NULL;
    jbyteArray array;
    jint status = OPEN_IPC_STATUS_FAILED;
    jint result;
    bool attached = false;

    if (!handle || !target || length > (uint32_t) INT32_MAX)
        return OPEN_IPC_STATUS_INVALID;
    if (pthread_mutex_lock(&handle->callbackMutex))
        return OPEN_IPC_STATUS_FAILED;
    if (!handle->callbacksAllowed || !handle->callbackTarget ||
        !handle->openMethod || !handle->javaVm) {
        pthread_mutex_unlock(&handle->callbackMutex);
        return OPEN_IPC_STATUS_DISABLED;
    }

    result = (*handle->javaVm)->GetEnv(handle->javaVm, (void **) &env,
                                       JNI_VERSION_1_6);
    if (result == JNI_EDETACHED) {
        result = (*handle->javaVm)->AttachCurrentThread(handle->javaVm, &env,
                                                        NULL);
        attached = result == JNI_OK;
    }
    if (result == JNI_OK) {
        array = (*env)->NewByteArray(env, (jsize) length);
        if (array) {
            (*env)->SetByteArrayRegion(env, array, 0, (jsize) length,
                                       (const jbyte *) target);
            if ((*env)->ExceptionCheck(env)) {
                (*env)->ExceptionClear(env);
            } else {
                status = (*env)->CallIntMethod(env, handle->callbackTarget,
                                               handle->openMethod, array);
                if ((*env)->ExceptionCheck(env)) {
                    (*env)->ExceptionDescribe(env);
                    (*env)->ExceptionClear(env);
                    status = OPEN_IPC_STATUS_FAILED;
                }
            }
            (*env)->DeleteLocalRef(env, array);
        }
    }
    if (attached)
        (*handle->javaVm)->DetachCurrentThread(handle->javaVm);
    pthread_mutex_unlock(&handle->callbackMutex);

    if (status < OPEN_IPC_STATUS_OK || status > OPEN_IPC_STATUS_FAILED)
        return OPEN_IPC_STATUS_FAILED;
    return (uint32_t) status;
}

static void sink_closed(void *user_data) {
    (void) user_data;
}

static void destroy_shared_memory(struct open_driver_handle *handle) {
    if (handle->server)
        open_ipc_server_destroy(handle->server);
    handle->server = NULL;
    if (handle->ring) {
        SHMRingResult result = shm_ring_detach(handle->ring);

        if (result != SHM_RING_OK)
            LOGE("OpenDriver", "Failed to detach open ring: %d", result);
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
Java_com_winfusion_core_shm_driver_OpenDriver_setupOpenDriver(
        JNIEnv *env, jobject thiz) {
    struct open_driver_handle *handle;
    jclass clazz;

    handle = calloc(1, sizeof(*handle));
    if (!handle) {
        throwJavaExceptionWithErrno(env, OPEN_DRIVER_EXCEPTION,
                                    "Failed to allocate open driver.");
        return 0;
    }
    handle->memoryFd = -1;
    if ((*env)->GetJavaVM(env, &handle->javaVm) != JNI_OK) {
        throwJavaException(env, OPEN_DRIVER_EXCEPTION, "Failed to get Java VM.");
        free(handle);
        return 0;
    }
    clazz = (*env)->GetObjectClass(env, thiz);
    if (!clazz) {
        throwJavaException(env, OPEN_DRIVER_EXCEPTION,
                           "Failed to inspect open driver.");
        free(handle);
        return 0;
    }
    handle->openMethod = (*env)->GetMethodID(
            env, clazz, OPEN_DRIVER_CALLBACK_NAME,
            OPEN_DRIVER_CALLBACK_SIGNATURE);
    (*env)->DeleteLocalRef(env, clazz);
    if (!handle->openMethod) {
        if ((*env)->ExceptionCheck(env))
            (*env)->ExceptionClear(env);
        throwJavaException(env, OPEN_DRIVER_EXCEPTION,
                           "Failed to resolve open driver callback.");
        free(handle);
        return 0;
    }
    handle->callbackTarget = (*env)->NewGlobalRef(env, thiz);
    if (!handle->callbackTarget) {
        if ((*env)->ExceptionCheck(env))
            (*env)->ExceptionClear(env);
        throwJavaException(env, OPEN_DRIVER_EXCEPTION,
                           "Failed to retain open driver.");
        free(handle);
        return 0;
    }
    if (pthread_mutex_init(&handle->callbackMutex, NULL)) {
        throwJavaException(env, OPEN_DRIVER_EXCEPTION,
                           "Failed to initialize open callback lock.");
        (*env)->DeleteGlobalRef(env, handle->callbackTarget);
        free(handle);
        return 0;
    }
    handle->callbacksAllowed = true;
    return (jlong) (uintptr_t) handle;
}

JNIEXPORT jint JNICALL
Java_com_winfusion_core_shm_driver_OpenDriver_setupSharedMemory(
        JNIEnv *env, jobject thiz, jlong native_handle) {
    struct open_driver_handle *handle =
            (struct open_driver_handle *) (uintptr_t) native_handle;
    OpenIPCSink sink;
    OpenIPCResult ipc_result;
    SHMRingResult ring_result;
    SHMRingRegion *ring = NULL;
    OpenIPCServer *server = NULL;
    void *mapping = MAP_FAILED;
    size_t mapping_size;
    int memory_fd = -1;

    (void) thiz;
    if (!handle || handle->memoryFd >= 0) {
        throwJavaException(env, OPEN_DRIVER_EXCEPTION,
                           "Invalid open driver state.");
        return -1;
    }
    if (!open_ipc_region_size(&mapping_size)) {
        throwJavaException(env, OPEN_DRIVER_EXCEPTION,
                           "Failed to calculate open shared memory size.");
        return -1;
    }
    memory_fd = ashmem_create_region("WinfusionOpen", mapping_size);
    if (memory_fd < 0) {
        throwJavaExceptionWithErrno(env, OPEN_DRIVER_EXCEPTION,
                                    "Failed to create open shared memory.");
        return -1;
    }
    mapping = mmap(NULL, mapping_size, PROT_READ | PROT_WRITE,
                   MAP_SHARED, memory_fd, 0);
    if (mapping == MAP_FAILED) {
        throwJavaExceptionWithErrno(env, OPEN_DRIVER_EXCEPTION,
                                    "Failed to map open shared memory.");
        goto error;
    }
    ring_result = shm_ring_server_initialize(
            &ring, mapping, mapping_size, OPEN_IPC_RING_CAPACITY,
            create_generation(handle));
    if (ring_result != SHM_RING_OK) {
        throwJavaException(env, OPEN_DRIVER_EXCEPTION,
                           "Failed to initialize open ring: %d", ring_result);
        goto error;
    }
    sink.target = sink_target;
    sink.closed = sink_closed;
    ipc_result = open_ipc_server_create(&server, ring, &sink, handle);
    if (ipc_result != OPEN_IPC_OK) {
        throwJavaException(env, OPEN_DRIVER_EXCEPTION,
                           "Failed to initialize open IPC server: %d",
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
        open_ipc_server_destroy(server);
    if (ring)
        shm_ring_detach(ring);
    if (mapping != MAP_FAILED)
        munmap(mapping, mapping_size);
    if (memory_fd >= 0)
        close(memory_fd);
    return -1;
}

JNIEXPORT void JNICALL
Java_com_winfusion_core_shm_driver_OpenDriver_startDriverLoop(
        JNIEnv *env, jobject thiz, jlong native_handle) {
    struct open_driver_handle *handle =
            (struct open_driver_handle *) (uintptr_t) native_handle;
    OpenIPCResult result;

    (void) thiz;
    if (!handle || !handle->server) {
        throwJavaException(env, OPEN_DRIVER_SERVER_EXCEPTION,
                           "Invalid open driver state.");
        return;
    }
    result = open_ipc_server_run(handle->server);
    if (result != OPEN_IPC_OK && result != OPEN_IPC_DISCONNECTED)
        throwJavaException(env, OPEN_DRIVER_SERVER_EXCEPTION,
                           "Open driver loop failed: %d", result);
}

JNIEXPORT void JNICALL
Java_com_winfusion_core_shm_driver_OpenDriver_stopDriverLoop(
        JNIEnv *env, jobject thiz, jlong native_handle) {
    struct open_driver_handle *handle =
            (struct open_driver_handle *) (uintptr_t) native_handle;

    (void) env;
    (void) thiz;
    if (handle && handle->server)
        open_ipc_server_stop(handle->server);
}

JNIEXPORT void JNICALL
Java_com_winfusion_core_shm_driver_OpenDriver_doClean(
        JNIEnv *env, jobject thiz, jlong native_handle) {
    struct open_driver_handle *handle =
            (struct open_driver_handle *) (uintptr_t) native_handle;
    jobject callback_target;

    (void) thiz;
    if (!handle)
        return;
    pthread_mutex_lock(&handle->callbackMutex);
    handle->callbacksAllowed = false;
    callback_target = handle->callbackTarget;
    handle->callbackTarget = NULL;
    handle->openMethod = NULL;
    if (callback_target)
        (*env)->DeleteGlobalRef(env, callback_target);
    pthread_mutex_unlock(&handle->callbackMutex);
    if (handle->server)
        open_ipc_server_stop(handle->server);
    destroy_shared_memory(handle);
    pthread_mutex_destroy(&handle->callbackMutex);
    free(handle);
}
