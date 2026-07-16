#define _POSIX_C_SOURCE 200809L

#include <ashmem.h>
#include <common/log.h>
#include <fluidsynth.h>
#include <jni.h>
#include <shm/drivers/midi_driver.h>

#include <errno.h>
#include <stdint.h>
#include <stdlib.h>
#include <time.h>
#include <unistd.h>
#include <sys/mman.h>

#define MIDI_DRIVER_TAG "MIDIDriver"
#define MIDI_DRIVER_EXCEPTION \
    "com/winfusion/core/shm/exception/SHMDriverException"
#define MIDI_SERVER_EXCEPTION \
    "com/winfusion/core/shm/exception/SHMServerException"

struct midi_driver_handle {
    fluid_settings_t *settings;
    fluid_synth_t *synth;
    fluid_audio_driver_t *audioDriver;
    int memoryFd;
    void *mapping;
    size_t mappingSize;
    SHMRingRegion *ring;
    MidiIPCServer *server;
};

static void destroy_synth(struct midi_driver_handle *handle) {
    if (handle->audioDriver)
        delete_fluid_audio_driver(handle->audioDriver);
    if (handle->synth)
        delete_fluid_synth(handle->synth);
    if (handle->settings)
        delete_fluid_settings(handle->settings);
    handle->audioDriver = NULL;
    handle->synth = NULL;
    handle->settings = NULL;
}

static uint64_t create_generation(const struct midi_driver_handle *handle) {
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

static int synth_short_message(void *user_data, uint8_t status,
                               uint8_t data1, uint8_t data2,
                               uint8_t length) {
    struct midi_driver_handle *handle = user_data;
    int channel = status & 0x0f;

    (void) length;
    switch (status & 0xf0) {
        case 0x80:
            return fluid_synth_noteoff(handle->synth, channel, data1);
        case 0x90:
            return fluid_synth_noteon(handle->synth, channel, data1, data2);
        case 0xa0:
            return fluid_synth_key_pressure(handle->synth, channel,
                                            data1, data2);
        case 0xb0:
            return fluid_synth_cc(handle->synth, channel, data1, data2);
        case 0xc0:
            return fluid_synth_program_change(handle->synth, channel, data1);
        case 0xd0:
            return fluid_synth_channel_pressure(handle->synth, channel,
                                                data1);
        case 0xe0:
            return fluid_synth_pitch_bend(handle->synth, channel,
                                          data1 | (data2 << 7));
        default:
            return FLUID_FAILED;
    }
}

static int synth_system_exclusive(void *user_data, const uint8_t *message,
                                  size_t size) {
    struct midi_driver_handle *handle = user_data;
    int handled = 0;

    if (size == 2)
        return FLUID_OK;
    return fluid_synth_sysex(handle->synth,
                             (const char *) message + 1,
                             (int) size - 2, NULL, NULL,
                             &handled, 0);
}

static int synth_reset(void *user_data) {
    struct midi_driver_handle *handle = user_data;
    return fluid_synth_system_reset(handle->synth);
}

static void synth_closed(void *user_data) {
    struct midi_driver_handle *handle = user_data;
    fluid_synth_system_reset(handle->synth);
}

static bool destroy_shared_memory(struct midi_driver_handle *handle) {
    if (handle->server)
        midi_ipc_server_destroy(handle->server);
    handle->server = NULL;
    if (handle->ring) {
        SHMRingResult result = shm_ring_detach(handle->ring);
        if (result != SHM_RING_OK) {
            LOGE(MIDI_DRIVER_TAG, "Failed to detach MIDI ring: %d", result);
            return false;
        }
    }
    handle->ring = NULL;
    if (handle->mapping && handle->mappingSize)
        munmap(handle->mapping, handle->mappingSize);
    handle->mapping = NULL;
    handle->mappingSize = 0;
    if (handle->memoryFd >= 0)
        close(handle->memoryFd);
    handle->memoryFd = -1;
    return true;
}

JNIEXPORT jlong JNICALL
Java_com_winfusion_core_shm_driver_MIDIDriver_setupMIDISynth(
        JNIEnv *env, jobject thiz, jstring sf_path, jint volume_gain) {
    struct midi_driver_handle *handle;
    const char *path;
    double gain;

    (void) thiz;
    if (!sf_path || volume_gain < -50 || volume_gain > 50) {
        throwJavaException(env, MIDI_DRIVER_EXCEPTION,
                           "Invalid MIDI synthesizer configuration.");
        return 0;
    }
    handle = calloc(1, sizeof(*handle));
    if (!handle) {
        throwJavaExceptionWithErrno(env, MIDI_DRIVER_EXCEPTION,
                                    "Failed to allocate MIDI driver.");
        return 0;
    }
    handle->memoryFd = -1;
    path = (*env)->GetStringUTFChars(env, sf_path, NULL);
    if (!path) {
        free(handle);
        return 0;
    }

    handle->settings = new_fluid_settings();
    gain = 0.2 * (1.0 + (double) volume_gain / 100.0);
    if (!handle->settings ||
        fluid_settings_setstr(handle->settings, "audio.driver",
                              "opensles") != FLUID_OK ||
        fluid_settings_setnum(handle->settings, "synth.gain", gain) !=
                FLUID_OK) {
        throwJavaException(env, MIDI_DRIVER_EXCEPTION,
                           "Failed to configure FluidSynth.");
        goto error;
    }
    handle->synth = new_fluid_synth(handle->settings);
    if (!handle->synth) {
        throwJavaException(env, MIDI_DRIVER_EXCEPTION,
                           "Failed to create FluidSynth.");
        goto error;
    }
    if (fluid_synth_sfload(handle->synth, path, 1) == FLUID_FAILED) {
        throwJavaException(env, MIDI_DRIVER_EXCEPTION,
                           "Failed to load MIDI SoundFont: %s", path);
        goto error;
    }
    handle->audioDriver = new_fluid_audio_driver(handle->settings,
                                                  handle->synth);
    if (!handle->audioDriver) {
        throwJavaException(env, MIDI_DRIVER_EXCEPTION,
                           "Failed to create FluidSynth audio driver.");
        goto error;
    }

    (*env)->ReleaseStringUTFChars(env, sf_path, path);
    return (jlong) (uintptr_t) handle;

error:
    (*env)->ReleaseStringUTFChars(env, sf_path, path);
    destroy_synth(handle);
    free(handle);
    return 0;
}

JNIEXPORT jint JNICALL
Java_com_winfusion_core_shm_driver_MIDIDriver_setupSharedMemory(
        JNIEnv *env, jobject thiz, jlong native_handle) {
    struct midi_driver_handle *handle =
            (struct midi_driver_handle *) (uintptr_t) native_handle;
    MidiIPCSink sink;
    MidiIPCResult midi_result;
    SHMRingResult ring_result;
    SHMRingRegion *ring = NULL;
    MidiIPCServer *server = NULL;
    void *mapping = MAP_FAILED;
    size_t mapping_size;
    int memory_fd = -1;

    (void) thiz;
    if (!handle || handle->memoryFd >= 0) {
        throwJavaException(env, MIDI_DRIVER_EXCEPTION,
                           "Invalid MIDI driver state.");
        return -1;
    }
    if (!midi_ipc_region_size(&mapping_size)) {
        throwJavaException(env, MIDI_DRIVER_EXCEPTION,
                           "Failed to calculate MIDI shared memory size.");
        return -1;
    }
    memory_fd = ashmem_create_region("WinfusionMIDI", mapping_size);
    if (memory_fd < 0) {
        throwJavaExceptionWithErrno(env, MIDI_DRIVER_EXCEPTION,
                                    "Failed to create MIDI shared memory.");
        return -1;
    }
    mapping = mmap(NULL, mapping_size, PROT_READ | PROT_WRITE,
                   MAP_SHARED, memory_fd, 0);
    if (mapping == MAP_FAILED) {
        throwJavaExceptionWithErrno(env, MIDI_DRIVER_EXCEPTION,
                                    "Failed to map MIDI shared memory.");
        goto error;
    }
    ring_result = shm_ring_server_initialize(
            &ring, mapping, mapping_size, MIDI_IPC_RING_CAPACITY,
            create_generation(handle));
    if (ring_result != SHM_RING_OK) {
        throwJavaException(env, MIDI_DRIVER_EXCEPTION,
                           "Failed to initialize MIDI ring: %d",
                           ring_result);
        goto error;
    }

    sink.shortMessage = synth_short_message;
    sink.systemExclusive = synth_system_exclusive;
    sink.reset = synth_reset;
    sink.closed = synth_closed;
    midi_result = midi_ipc_server_create(&server, ring, &sink, handle);
    if (midi_result != MIDI_IPC_OK) {
        throwJavaException(env, MIDI_DRIVER_EXCEPTION,
                           "Failed to initialize MIDI IPC server: %d",
                           midi_result);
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
        midi_ipc_server_destroy(server);
    if (ring)
        shm_ring_detach(ring);
    if (mapping != MAP_FAILED)
        munmap(mapping, mapping_size);
    close(memory_fd);
    return -1;
}

JNIEXPORT void JNICALL
Java_com_winfusion_core_shm_driver_MIDIDriver_startDriverLoop(
        JNIEnv *env, jobject thiz, jlong native_handle) {
    struct midi_driver_handle *handle =
            (struct midi_driver_handle *) (uintptr_t) native_handle;
    MidiIPCResult result;

    (void) thiz;
    if (!handle || !handle->server) {
        throwJavaException(env, MIDI_SERVER_EXCEPTION,
                           "Invalid MIDI driver state.");
        return;
    }
    result = midi_ipc_server_run(handle->server);
    if (result != MIDI_IPC_OK && result != MIDI_IPC_DISCONNECTED)
        throwJavaException(env, MIDI_SERVER_EXCEPTION,
                           "MIDI driver loop failed: %d", result);
}

JNIEXPORT void JNICALL
Java_com_winfusion_core_shm_driver_MIDIDriver_stopDriverLoop(
        JNIEnv *env, jobject thiz, jlong native_handle) {
    struct midi_driver_handle *handle =
            (struct midi_driver_handle *) (uintptr_t) native_handle;

    (void) env;
    (void) thiz;
    if (handle && handle->server)
        midi_ipc_server_stop(handle->server);
}

JNIEXPORT void JNICALL
Java_com_winfusion_core_shm_driver_MIDIDriver_doClean(
        JNIEnv *env, jobject thiz, jlong native_handle) {
    struct midi_driver_handle *handle =
            (struct midi_driver_handle *) (uintptr_t) native_handle;

    (void) env;
    (void) thiz;
    if (!handle)
        return;
    if (handle->server)
        midi_ipc_server_stop(handle->server);
    if (!destroy_shared_memory(handle))
        return;
    destroy_synth(handle);
    free(handle);
}
