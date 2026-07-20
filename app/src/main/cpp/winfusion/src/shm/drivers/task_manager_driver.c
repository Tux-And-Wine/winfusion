#define _POSIX_C_SOURCE 200809L

#include <ashmem.h>
#include <common/log.h>
#include <jni.h>
#include <shm/drivers/task_manager_driver.h>

#include <pthread.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
#include <unistd.h>
#include <sys/mman.h>

#define TASK_MANAGER_DRIVER_EXCEPTION \
    "com/winfusion/core/shm/exception/SHMDriverException"
#define TASK_MANAGER_SERVER_EXCEPTION \
    "com/winfusion/core/shm/exception/SHMServerException"
#define TASK_MANAGER_PROCESS_CALLBACK "dispatchProcess"
#define TASK_MANAGER_PROCESS_SIGNATURE "(IIJILjava/lang/String;II)V"
#define TASK_MANAGER_LIST_DONE_CALLBACK "dispatchListDone"
#define TASK_MANAGER_LIST_DONE_SIGNATURE "(I)V"

struct task_manager_driver_handle {
    int memoryFd;
    void *mapping;
    size_t mappingSize;
    SHMRingRegion *ring;
    TaskManagerIPCServer *server;
    JavaVM *javaVm;
    jobject callbackTarget;
    jmethodID processMethod;
    jmethodID listDoneMethod;
    pthread_mutex_t callbackMutex;
    bool callbacksAllowed;
};

static uint64_t create_generation(
        const struct task_manager_driver_handle *handle) {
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

static bool attach_env(struct task_manager_driver_handle *handle, JNIEnv **env_out,
                       bool *attached_out) {
    jint result;

    *attached_out = false;
    *env_out = NULL;
    if (!handle->javaVm)
        return false;
    result = (*handle->javaVm)->GetEnv(handle->javaVm, (void **) env_out,
                                       JNI_VERSION_1_6);
    if (result == JNI_EDETACHED) {
        result = (*handle->javaVm)->AttachCurrentThread(
                handle->javaVm, env_out, NULL);
        *attached_out = result == JNI_OK;
    }
    return result == JNI_OK;
}

static void sink_process(void *user_data, const TaskManagerIPCProcess *process,
                         uint32_t index, uint32_t count) {
    struct task_manager_driver_handle *handle = user_data;
    JNIEnv *env = NULL;
    bool attached = false;
    jstring name;

    if (!handle || !process)
        return;
    if (pthread_mutex_lock(&handle->callbackMutex))
        return;
    if (!handle->callbacksAllowed || !handle->callbackTarget ||
        !handle->processMethod) {
        pthread_mutex_unlock(&handle->callbackMutex);
        return;
    }
    if (!attach_env(handle, &env, &attached)) {
        pthread_mutex_unlock(&handle->callbackMutex);
        return;
    }
    name = (*env)->NewStringUTF(env, process->name);
    if (name) {
        (*env)->CallVoidMethod(env, handle->callbackTarget, handle->processMethod,
                               (jint) process->pid,
                               (jint) process->affinityMask,
                               (jlong) process->memoryUsage,
                               (jint) process->wow64Process,
                               name,
                               (jint) index,
                               (jint) count);
        (*env)->DeleteLocalRef(env, name);
    }
    if ((*env)->ExceptionCheck(env))
        (*env)->ExceptionClear(env);
    if (attached)
        (*handle->javaVm)->DetachCurrentThread(handle->javaVm);
    pthread_mutex_unlock(&handle->callbackMutex);
}

static void sink_list_done(void *user_data, uint32_t count) {
    struct task_manager_driver_handle *handle = user_data;
    JNIEnv *env = NULL;
    bool attached = false;

    if (!handle)
        return;
    if (pthread_mutex_lock(&handle->callbackMutex))
        return;
    if (!handle->callbacksAllowed || !handle->callbackTarget ||
        !handle->listDoneMethod) {
        pthread_mutex_unlock(&handle->callbackMutex);
        return;
    }
    if (!attach_env(handle, &env, &attached)) {
        pthread_mutex_unlock(&handle->callbackMutex);
        return;
    }
    (*env)->CallVoidMethod(env, handle->callbackTarget, handle->listDoneMethod,
                           (jint) count);
    if ((*env)->ExceptionCheck(env))
        (*env)->ExceptionClear(env);
    if (attached)
        (*handle->javaVm)->DetachCurrentThread(handle->javaVm);
    pthread_mutex_unlock(&handle->callbackMutex);
}

static void sink_closed(void *user_data) {
    (void) user_data;
}

static void destroy_shared_memory(struct task_manager_driver_handle *handle) {
    if (handle->server)
        task_manager_ipc_server_destroy(handle->server);
    handle->server = NULL;
    if (handle->ring) {
        SHMRingResult result = shm_ring_detach(handle->ring);

        if (result != SHM_RING_OK)
            LOGE("TaskManagerDriver", "Failed to detach task manager ring: %d",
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
Java_com_winfusion_core_shm_driver_TaskManagerDriver_setupTaskManagerDriver(
        JNIEnv *env, jobject thiz) {
    struct task_manager_driver_handle *handle;
    jclass clazz;

    handle = calloc(1, sizeof(*handle));
    if (!handle) {
        throwJavaExceptionWithErrno(env, TASK_MANAGER_DRIVER_EXCEPTION,
                                    "Failed to allocate task manager driver.");
        return 0;
    }
    handle->memoryFd = -1;
    if ((*env)->GetJavaVM(env, &handle->javaVm) != JNI_OK) {
        throwJavaException(env, TASK_MANAGER_DRIVER_EXCEPTION,
                           "Failed to get Java VM.");
        free(handle);
        return 0;
    }
    clazz = (*env)->GetObjectClass(env, thiz);
    if (!clazz) {
        throwJavaException(env, TASK_MANAGER_DRIVER_EXCEPTION,
                           "Failed to inspect task manager driver.");
        free(handle);
        return 0;
    }
    handle->processMethod = (*env)->GetMethodID(
            env, clazz, TASK_MANAGER_PROCESS_CALLBACK,
            TASK_MANAGER_PROCESS_SIGNATURE);
    handle->listDoneMethod = (*env)->GetMethodID(
            env, clazz, TASK_MANAGER_LIST_DONE_CALLBACK,
            TASK_MANAGER_LIST_DONE_SIGNATURE);
    (*env)->DeleteLocalRef(env, clazz);
    if (!handle->processMethod || !handle->listDoneMethod) {
        if ((*env)->ExceptionCheck(env))
            (*env)->ExceptionClear(env);
        throwJavaException(env, TASK_MANAGER_DRIVER_EXCEPTION,
                           "Failed to resolve task manager callbacks.");
        free(handle);
        return 0;
    }
    handle->callbackTarget = (*env)->NewGlobalRef(env, thiz);
    if (!handle->callbackTarget) {
        if ((*env)->ExceptionCheck(env))
            (*env)->ExceptionClear(env);
        throwJavaException(env, TASK_MANAGER_DRIVER_EXCEPTION,
                           "Failed to retain task manager driver.");
        free(handle);
        return 0;
    }
    if (pthread_mutex_init(&handle->callbackMutex, NULL)) {
        throwJavaException(env, TASK_MANAGER_DRIVER_EXCEPTION,
                           "Failed to initialize task manager callback lock.");
        (*env)->DeleteGlobalRef(env, handle->callbackTarget);
        free(handle);
        return 0;
    }
    handle->callbacksAllowed = true;
    return (jlong) (uintptr_t) handle;
}

JNIEXPORT jint JNICALL
Java_com_winfusion_core_shm_driver_TaskManagerDriver_setupSharedMemory(
        JNIEnv *env, jobject thiz, jlong native_handle) {
    struct task_manager_driver_handle *handle =
            (struct task_manager_driver_handle *) (uintptr_t) native_handle;
    TaskManagerIPCSink sink;
    TaskManagerIPCResult ipc_result;
    SHMRingResult ring_result;
    SHMRingRegion *ring = NULL;
    TaskManagerIPCServer *server = NULL;
    void *mapping = MAP_FAILED;
    size_t mapping_size;
    int memory_fd = -1;

    (void) thiz;
    if (!handle || handle->memoryFd >= 0) {
        throwJavaException(env, TASK_MANAGER_DRIVER_EXCEPTION,
                           "Invalid task manager driver state.");
        return -1;
    }
    if (!task_manager_ipc_region_size(&mapping_size)) {
        throwJavaException(env, TASK_MANAGER_DRIVER_EXCEPTION,
                           "Failed to calculate task manager shared memory size.");
        return -1;
    }
    memory_fd = ashmem_create_region("WinfusionTaskManager", mapping_size);
    if (memory_fd < 0) {
        throwJavaExceptionWithErrno(
                env, TASK_MANAGER_DRIVER_EXCEPTION,
                "Failed to create task manager shared memory.");
        return -1;
    }
    mapping = mmap(NULL, mapping_size, PROT_READ | PROT_WRITE,
                   MAP_SHARED, memory_fd, 0);
    if (mapping == MAP_FAILED) {
        throwJavaExceptionWithErrno(
                env, TASK_MANAGER_DRIVER_EXCEPTION,
                "Failed to map task manager shared memory.");
        goto error;
    }
    ring_result = shm_ring_server_initialize(
            &ring, mapping, mapping_size, TASK_MANAGER_IPC_RING_CAPACITY,
            create_generation(handle));
    if (ring_result != SHM_RING_OK) {
        throwJavaException(env, TASK_MANAGER_DRIVER_EXCEPTION,
                           "Failed to initialize task manager ring: %d",
                           ring_result);
        goto error;
    }
    sink.process = sink_process;
    sink.list_done = sink_list_done;
    sink.closed = sink_closed;
    ipc_result = task_manager_ipc_server_create(&server, ring, &sink, handle);
    if (ipc_result != TASK_MANAGER_IPC_OK) {
        throwJavaException(env, TASK_MANAGER_DRIVER_EXCEPTION,
                           "Failed to initialize task manager IPC server: %d",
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
        task_manager_ipc_server_destroy(server);
    if (ring)
        shm_ring_detach(ring);
    if (mapping != MAP_FAILED)
        munmap(mapping, mapping_size);
    if (memory_fd >= 0)
        close(memory_fd);
    return -1;
}

JNIEXPORT void JNICALL
Java_com_winfusion_core_shm_driver_TaskManagerDriver_startDriverLoop(
        JNIEnv *env, jobject thiz, jlong native_handle) {
    struct task_manager_driver_handle *handle =
            (struct task_manager_driver_handle *) (uintptr_t) native_handle;
    TaskManagerIPCResult result;

    (void) thiz;
    if (!handle || !handle->server) {
        throwJavaException(env, TASK_MANAGER_SERVER_EXCEPTION,
                           "Invalid task manager driver state.");
        return;
    }
    result = task_manager_ipc_server_run(handle->server);
    if (result != TASK_MANAGER_IPC_OK &&
        result != TASK_MANAGER_IPC_DISCONNECTED)
        throwJavaException(env, TASK_MANAGER_SERVER_EXCEPTION,
                           "Task manager driver loop failed: %d", result);
}

JNIEXPORT void JNICALL
Java_com_winfusion_core_shm_driver_TaskManagerDriver_stopDriverLoop(
        JNIEnv *env, jobject thiz, jlong native_handle) {
    struct task_manager_driver_handle *handle =
            (struct task_manager_driver_handle *) (uintptr_t) native_handle;

    (void) env;
    (void) thiz;
    if (handle && handle->server)
        task_manager_ipc_server_stop(handle->server);
}

static void copy_jstring(JNIEnv *env, jstring value, char *target, size_t size) {
    const char *chars;

    memset(target, 0, size);
    if (!value || size == 0)
        return;
    chars = (*env)->GetStringUTFChars(env, value, NULL);
    if (!chars)
        return;
    strncpy(target, chars, size - 1);
    (*env)->ReleaseStringUTFChars(env, value, chars);
}

JNIEXPORT void JNICALL
Java_com_winfusion_core_shm_driver_TaskManagerDriver_killProcessNative(
        JNIEnv *env, jobject thiz, jlong native_handle, jint mode, jint pid,
        jstring name) {
    struct task_manager_driver_handle *handle =
            (struct task_manager_driver_handle *) (uintptr_t) native_handle;
    TaskManagerIPCKill kill;
    TaskManagerIPCResult result;

    (void) thiz;
    if (!handle || !handle->server) {
        throwJavaException(env, TASK_MANAGER_DRIVER_EXCEPTION,
                           "Invalid task manager driver state.");
        return;
    }
    memset(&kill, 0, sizeof(kill));
    kill.mode = (uint32_t) mode;
    kill.pid = (uint32_t) pid;
    copy_jstring(env, name, kill.name, sizeof(kill.name));
    result = task_manager_ipc_server_kill(handle->server, &kill);
    if (result != TASK_MANAGER_IPC_OK &&
        result != TASK_MANAGER_IPC_DISCONNECTED)
        throwJavaException(env, TASK_MANAGER_DRIVER_EXCEPTION,
                           "Failed to kill process: %d", result);
}

JNIEXPORT void JNICALL
Java_com_winfusion_core_shm_driver_TaskManagerDriver_execNative(
        JNIEnv *env, jobject thiz, jlong native_handle, jstring command,
        jstring parameters) {
    struct task_manager_driver_handle *handle =
            (struct task_manager_driver_handle *) (uintptr_t) native_handle;
    TaskManagerIPCExec exec;
    TaskManagerIPCResult result;

    (void) thiz;
    if (!handle || !handle->server) {
        throwJavaException(env, TASK_MANAGER_DRIVER_EXCEPTION,
                           "Invalid task manager driver state.");
        return;
    }
    memset(&exec, 0, sizeof(exec));
    copy_jstring(env, command, exec.command, sizeof(exec.command));
    copy_jstring(env, parameters, exec.parameters, sizeof(exec.parameters));
    if (!exec.command[0]) {
        throwJavaException(env, TASK_MANAGER_DRIVER_EXCEPTION,
                           "Command is empty.");
        return;
    }
    result = task_manager_ipc_server_exec(handle->server, &exec);
    if (result != TASK_MANAGER_IPC_OK &&
        result != TASK_MANAGER_IPC_DISCONNECTED)
        throwJavaException(env, TASK_MANAGER_DRIVER_EXCEPTION,
                           "Failed to exec process: %d", result);
}

JNIEXPORT void JNICALL
Java_com_winfusion_core_shm_driver_TaskManagerDriver_setAffinityNative(
        JNIEnv *env, jobject thiz, jlong native_handle, jint pid,
        jint affinity_mask, jstring name) {
    struct task_manager_driver_handle *handle =
            (struct task_manager_driver_handle *) (uintptr_t) native_handle;
    TaskManagerIPCAffinity affinity;
    TaskManagerIPCResult result;

    (void) thiz;
    if (!handle || !handle->server) {
        throwJavaException(env, TASK_MANAGER_DRIVER_EXCEPTION,
                           "Invalid task manager driver state.");
        return;
    }
    memset(&affinity, 0, sizeof(affinity));
    affinity.pid = (uint32_t) pid;
    affinity.affinityMask = (uint32_t) affinity_mask;
    copy_jstring(env, name, affinity.name, sizeof(affinity.name));
    result = task_manager_ipc_server_affinity(handle->server, &affinity);
    if (result != TASK_MANAGER_IPC_OK &&
        result != TASK_MANAGER_IPC_DISCONNECTED)
        throwJavaException(env, TASK_MANAGER_DRIVER_EXCEPTION,
                           "Failed to set process affinity: %d", result);
}

JNIEXPORT void JNICALL
Java_com_winfusion_core_shm_driver_TaskManagerDriver_bringToFrontNative(
        JNIEnv *env, jobject thiz, jlong native_handle, jstring name,
        jlong window_handle) {
    struct task_manager_driver_handle *handle =
            (struct task_manager_driver_handle *) (uintptr_t) native_handle;
    TaskManagerIPCBringFront bring;
    TaskManagerIPCResult result;

    (void) thiz;
    if (!handle || !handle->server) {
        throwJavaException(env, TASK_MANAGER_DRIVER_EXCEPTION,
                           "Invalid task manager driver state.");
        return;
    }
    memset(&bring, 0, sizeof(bring));
    copy_jstring(env, name, bring.name, sizeof(bring.name));
    bring.windowHandle = (uint64_t) window_handle;
    if (!bring.name[0]) {
        throwJavaException(env, TASK_MANAGER_DRIVER_EXCEPTION,
                           "Process name is empty.");
        return;
    }
    result = task_manager_ipc_server_bring_front(handle->server, &bring);
    if (result != TASK_MANAGER_IPC_OK &&
        result != TASK_MANAGER_IPC_DISCONNECTED)
        throwJavaException(env, TASK_MANAGER_DRIVER_EXCEPTION,
                           "Failed to bring process to front: %d", result);
}

JNIEXPORT void JNICALL
Java_com_winfusion_core_shm_driver_TaskManagerDriver_doClean(
        JNIEnv *env, jobject thiz, jlong native_handle) {
    struct task_manager_driver_handle *handle =
            (struct task_manager_driver_handle *) (uintptr_t) native_handle;
    jobject callback_target;

    (void) thiz;
    if (!handle)
        return;
    pthread_mutex_lock(&handle->callbackMutex);
    handle->callbacksAllowed = false;
    callback_target = handle->callbackTarget;
    handle->callbackTarget = NULL;
    handle->processMethod = NULL;
    handle->listDoneMethod = NULL;
    if (callback_target)
        (*env)->DeleteGlobalRef(env, callback_target);
    pthread_mutex_unlock(&handle->callbackMutex);
    if (handle->server)
        task_manager_ipc_server_stop(handle->server);
    destroy_shared_memory(handle);
    pthread_mutex_destroy(&handle->callbackMutex);
    free(handle);
}
