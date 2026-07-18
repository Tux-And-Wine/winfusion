#define _POSIX_C_SOURCE 200809L

#include <aaudio/AAudio.h>
#include <ashmem.h>
#include <common/log.h>
#include <jni.h>
#include <shm/drivers/alsa_driver.h>

#include <errno.h>
#include <pthread.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
#include <unistd.h>
#include <sys/mman.h>

#define ALSA_DRIVER_TAG "ALSADriver"
#define ALSA_DRIVER_EXCEPTION \
    "com/winfusion/core/shm/exception/SHMDriverException"
#define ALSA_SERVER_EXCEPTION \
    "com/winfusion/core/shm/exception/SHMServerException"
#define ALSA_WAIT_SLICE_NS INT64_C(5000000)
#define ALSA_STATE_SLICE_NS INT64_C(20000000)
#define ALSA_STATE_TIMEOUT_NS INT64_C(5000000000)
#define ALSA_MAX_OPERATION_NS INT64_C(60000000000)

struct alsa_driver_handle {
    int memoryFd;
    void *mapping;
    size_t mappingSize;
    SHMRingRegion *ring;
    AlsaIPCServer *server;
    AAudioStream *stream;
    pthread_mutex_t audioMutex;
    uint8_t *scratch;
    uint8_t *audioBuffer;
    uint32_t format;
    uint32_t channels;
    uint32_t rate;
    uint32_t bufferFrames;
    uint32_t periodFrames;
    uint64_t consumerFrames;
    uint64_t queuedEnd;
    uint64_t callbackFrames;
    uint64_t lastDataFrame;
    int64_t readBase;
    uint32_t underrunCallbacks;
    uint32_t underrunLimit;
    double volumeFactor;
    int32_t streamError;
    uint32_t xrun;
    uint32_t stopping;
    bool running;
    bool paused;
    bool draining;
    bool started;
};

static uint64_t create_generation(const struct alsa_driver_handle *handle) {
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

static int64_t monotonic_ns(void) {
    struct timespec time;

    if (clock_gettime(CLOCK_MONOTONIC, &time) == -1)
        return 0;
    return (int64_t) time.tv_sec * INT64_C(1000000000) + time.tv_nsec;
}

static int aaudio_errno(aaudio_result_t result) {
    switch (result) {
        case AAUDIO_ERROR_DISCONNECTED:
            return EPIPE;
        case AAUDIO_ERROR_ILLEGAL_ARGUMENT:
        case AAUDIO_ERROR_INVALID_FORMAT:
        case AAUDIO_ERROR_INVALID_RATE:
            return EINVAL;
        case AAUDIO_ERROR_INVALID_STATE:
            return EBADFD;
        case AAUDIO_ERROR_NO_MEMORY:
            return ENOMEM;
        case AAUDIO_ERROR_TIMEOUT:
            return ETIMEDOUT;
        case AAUDIO_ERROR_WOULD_BLOCK:
            return EAGAIN;
        case AAUDIO_ERROR_UNAVAILABLE:
            return EBUSY;
        default:
            return EIO;
    }
}

static int state_error(aaudio_stream_state_t state) {
    if (state == AAUDIO_STREAM_STATE_DISCONNECTED)
        return EPIPE;
    if (state == AAUDIO_STREAM_STATE_CLOSING ||
        state == AAUDIO_STREAM_STATE_CLOSED)
        return EBADFD;
    return EIO;
}

static aaudio_data_callback_result_t stream_data_callback(
        AAudioStream *stream, void *user_data, void *audio_data,
        int32_t num_frames) {
    struct alsa_driver_handle *handle = user_data;
    uint64_t consumer;
    uint64_t queued_end;
    uint64_t callback_frames;
    uint64_t available;
    uint32_t sample_bytes;
    uint32_t frame_bytes;
    uint32_t offset;
    uint32_t frames;
    uint32_t first_frames;
    uint32_t expected;

    (void) stream;
    if (!handle || !audio_data || num_frames <= 0)
        return AAUDIO_CALLBACK_RESULT_STOP;
    sample_bytes = handle->format == ALSA_IPC_FORMAT_S16_LE ? 2 : 4;
    frame_bytes = handle->channels * sample_bytes;
    if (!frame_bytes)
        return AAUDIO_CALLBACK_RESULT_STOP;
    memset(audio_data, 0, (size_t) num_frames * frame_bytes);
    if (!__atomic_load_n(&handle->running, __ATOMIC_ACQUIRE) ||
        __atomic_load_n(&handle->paused, __ATOMIC_ACQUIRE) ||
        !handle->audioBuffer || !handle->bufferFrames)
        return AAUDIO_CALLBACK_RESULT_CONTINUE;
    consumer = __atomic_load_n(&handle->consumerFrames, __ATOMIC_RELAXED);
    queued_end = __atomic_load_n(&handle->queuedEnd, __ATOMIC_ACQUIRE);
    available = queued_end > consumer ? queued_end - consumer : 0;
    frames = available < (uint64_t) num_frames ?
             (uint32_t) available : (uint32_t) num_frames;
    offset = (uint32_t) (consumer % handle->bufferFrames);
    first_frames = frames;
    if (first_frames > handle->bufferFrames - offset)
        first_frames = handle->bufferFrames - offset;
    memcpy(audio_data,
           handle->audioBuffer + (size_t) offset * frame_bytes,
           (size_t) first_frames * frame_bytes);
    if (frames > first_frames)
        memcpy((uint8_t *) audio_data + (size_t) first_frames * frame_bytes,
               handle->audioBuffer,
               (size_t) (frames - first_frames) * frame_bytes);
    callback_frames = __atomic_fetch_add(&handle->callbackFrames,
                                         (uint32_t) num_frames,
                                         __ATOMIC_ACQ_REL);
    if (frames)
        __atomic_store_n(&handle->lastDataFrame, callback_frames + frames,
                         __ATOMIC_RELEASE);
    __atomic_store_n(&handle->consumerFrames, consumer + frames,
                     __ATOMIC_RELEASE);
    if (frames < (uint32_t) num_frames &&
        !__atomic_load_n(&handle->draining, __ATOMIC_ACQUIRE)) {
        uint32_t underruns = __atomic_add_fetch(&handle->underrunCallbacks, 1,
                                                __ATOMIC_ACQ_REL);

        if (underruns >= handle->underrunLimit) {
            expected = 0;
            __atomic_compare_exchange_n(&handle->xrun, &expected, 1, false,
                                        __ATOMIC_RELEASE, __ATOMIC_RELAXED);
        }
    } else {
        __atomic_store_n(&handle->underrunCallbacks, 0, __ATOMIC_RELEASE);
    }
    return AAUDIO_CALLBACK_RESULT_CONTINUE;
}

static void stream_error_callback(AAudioStream *stream, void *user_data,
                                  aaudio_result_t error) {
    struct alsa_driver_handle *handle = user_data;

    if (handle)
        __atomic_store_n(&handle->streamError, aaudio_errno(error),
                         __ATOMIC_RELEASE);
    LOGE(ALSA_DRIVER_TAG,
         "AAudio error=%d state=%d written=%lld read=%lld xruns=%d",
         error, AAudioStream_getState(stream),
         (long long) AAudioStream_getFramesWritten(stream),
         (long long) AAudioStream_getFramesRead(stream),
         AAudioStream_getXRunCount(stream));
}

static int wait_for_state_change(struct alsa_driver_handle *handle,
                                 AAudioStream *stream,
                                 aaudio_stream_state_t state,
                                 int64_t deadline) {
    while (true) {
        aaudio_stream_state_t next_state = state;
        aaudio_result_t result;
        int64_t now;
        int64_t timeout;

        if (__atomic_load_n(&handle->stopping, __ATOMIC_ACQUIRE))
            return ESHUTDOWN;
        now = monotonic_ns();
        if (now >= deadline)
            return ETIMEDOUT;
        timeout = deadline - now;
        if (timeout > ALSA_STATE_SLICE_NS)
            timeout = ALSA_STATE_SLICE_NS;
        result = AAudioStream_waitForStateChange(stream, state, &next_state,
                                                 timeout);
        if (result == AAUDIO_OK)
            return 0;
        if (result != AAUDIO_ERROR_TIMEOUT)
            return aaudio_errno(result);
    }
}

static int start_stream(struct alsa_driver_handle *handle,
                        AAudioStream *stream) {
    int64_t deadline = monotonic_ns() + ALSA_STATE_TIMEOUT_NS;

    while (true) {
        aaudio_stream_state_t state;
        aaudio_result_t result;
        int wait_result;

        if (__atomic_load_n(&handle->stopping, __ATOMIC_ACQUIRE))
            return ESHUTDOWN;
        state = AAudioStream_getState(stream);
        if (state == AAUDIO_STREAM_STATE_STARTED)
            return 0;
        if (state == AAUDIO_STREAM_STATE_DISCONNECTED ||
            state == AAUDIO_STREAM_STATE_CLOSING ||
            state == AAUDIO_STREAM_STATE_CLOSED)
            return state_error(state);
        if (state == AAUDIO_STREAM_STATE_OPEN ||
            state == AAUDIO_STREAM_STATE_PAUSED ||
            state == AAUDIO_STREAM_STATE_STOPPED ||
            state == AAUDIO_STREAM_STATE_FLUSHED) {
            result = AAudioStream_requestStart(stream);
            if (result != AAUDIO_OK)
                return aaudio_errno(result);
            wait_result = wait_for_state_change(handle, stream, state, deadline);
            if (wait_result)
                return wait_result;
            continue;
        }
        if (state != AAUDIO_STREAM_STATE_STARTING &&
            state != AAUDIO_STREAM_STATE_PAUSING &&
            state != AAUDIO_STREAM_STATE_STOPPING &&
            state != AAUDIO_STREAM_STATE_FLUSHING)
            return state_error(state);
        wait_result = wait_for_state_change(handle, stream, state, deadline);
        if (wait_result)
            return wait_result;
    }
}

static int pause_stream(struct alsa_driver_handle *handle,
                        AAudioStream *stream) {
    int64_t deadline = monotonic_ns() + ALSA_STATE_TIMEOUT_NS;

    while (true) {
        aaudio_stream_state_t state;
        aaudio_result_t result;
        int wait_result;

        if (__atomic_load_n(&handle->stopping, __ATOMIC_ACQUIRE))
            return ESHUTDOWN;
        state = AAudioStream_getState(stream);
        if (state == AAUDIO_STREAM_STATE_PAUSED)
            return 0;
        if (state == AAUDIO_STREAM_STATE_DISCONNECTED ||
            state == AAUDIO_STREAM_STATE_CLOSING ||
            state == AAUDIO_STREAM_STATE_CLOSED)
            return state_error(state);
        if (state == AAUDIO_STREAM_STATE_STARTED) {
            result = AAudioStream_requestPause(stream);
            if (result != AAUDIO_OK)
                return aaudio_errno(result);
            wait_result = wait_for_state_change(handle, stream, state, deadline);
            if (wait_result)
                return wait_result;
            continue;
        }
        if (state != AAUDIO_STREAM_STATE_STARTING &&
            state != AAUDIO_STREAM_STATE_PAUSING)
            return EBADFD;
        wait_result = wait_for_state_change(handle, stream, state, deadline);
        if (wait_result)
            return wait_result;
    }
}

static int stop_stream(struct alsa_driver_handle *handle,
                       AAudioStream *stream) {
    int64_t deadline = monotonic_ns() + ALSA_STATE_TIMEOUT_NS;

    while (true) {
        aaudio_stream_state_t state;
        aaudio_result_t result;
        int wait_result;

        if (__atomic_load_n(&handle->stopping, __ATOMIC_ACQUIRE))
            return ESHUTDOWN;
        state = AAudioStream_getState(stream);
        if (state == AAUDIO_STREAM_STATE_OPEN ||
            state == AAUDIO_STREAM_STATE_STOPPED ||
            state == AAUDIO_STREAM_STATE_FLUSHED)
            return 0;
        if (state == AAUDIO_STREAM_STATE_DISCONNECTED ||
            state == AAUDIO_STREAM_STATE_CLOSING ||
            state == AAUDIO_STREAM_STATE_CLOSED)
            return state_error(state);
        if (state == AAUDIO_STREAM_STATE_STARTED ||
            state == AAUDIO_STREAM_STATE_PAUSED) {
            result = AAudioStream_requestStop(stream);
            if (result != AAUDIO_OK)
                return aaudio_errno(result);
            wait_result = wait_for_state_change(handle, stream, state, deadline);
            if (wait_result)
                return wait_result;
            continue;
        }
        if (state != AAUDIO_STREAM_STATE_STARTING &&
            state != AAUDIO_STREAM_STATE_PAUSING &&
            state != AAUDIO_STREAM_STATE_STOPPING &&
            state != AAUDIO_STREAM_STATE_FLUSHING)
            return state_error(state);
        wait_result = wait_for_state_change(handle, stream, state, deadline);
        if (wait_result)
            return wait_result;
    }
}

static void close_audio_stream(struct alsa_driver_handle *handle,
                               AAudioStream *stream) {
    if (!stream)
        return;
    stop_stream(handle, stream);
    AAudioStream_close(stream);
}

static void reset_audio_buffer_locked(struct alsa_driver_handle *handle) {
    __atomic_store_n(&handle->consumerFrames, 0, __ATOMIC_RELEASE);
    __atomic_store_n(&handle->queuedEnd, 0, __ATOMIC_RELEASE);
    __atomic_store_n(&handle->callbackFrames, 0, __ATOMIC_RELEASE);
    __atomic_store_n(&handle->lastDataFrame, 0, __ATOMIC_RELEASE);
    __atomic_store_n(&handle->underrunCallbacks, 0, __ATOMIC_RELEASE);
    handle->readBase = 0;
    __atomic_store_n(&handle->streamError, 0, __ATOMIC_RELEASE);
    __atomic_store_n(&handle->xrun, 0, __ATOMIC_RELEASE);
    __atomic_store_n(&handle->draining, false, __ATOMIC_RELEASE);
    handle->started = false;
}

static void close_stream(struct alsa_driver_handle *handle) {
    AAudioStream *stream;

    pthread_mutex_lock(&handle->audioMutex);
    stream = handle->stream;
    handle->stream = NULL;
    __atomic_store_n(&handle->running, false, __ATOMIC_RELEASE);
    __atomic_store_n(&handle->paused, false, __ATOMIC_RELEASE);
    pthread_mutex_unlock(&handle->audioMutex);
    close_audio_stream(handle, stream);
    pthread_mutex_lock(&handle->audioMutex);
    handle->format = 0;
    handle->channels = 0;
    handle->rate = 0;
    handle->bufferFrames = 0;
    handle->periodFrames = 0;
    reset_audio_buffer_locked(handle);
    pthread_mutex_unlock(&handle->audioMutex);
}

static int sink_prepare(void *user_data, uint32_t format, uint32_t channels,
                        uint32_t rate, uint32_t buffer_frames,
                        uint32_t period_frames) {
    struct alsa_driver_handle *handle = user_data;
    AAudioStreamBuilder *builder = NULL;
    AAudioStream *stream = NULL;
    AAudioStream *old_stream;
    aaudio_format_t aaudio_format;
    aaudio_stream_state_t stream_state;
    aaudio_result_t result;
    uint64_t underrun_limit;
    int32_t buffer_result;
    int32_t callback_frames;

    if (__atomic_load_n(&handle->stopping, __ATOMIC_ACQUIRE))
        return ESHUTDOWN;
    if (buffer_frames > INT32_MAX || !period_frames ||
        period_frames > buffer_frames || period_frames > INT32_MAX)
        return EINVAL;
    aaudio_format = format == ALSA_IPC_FORMAT_S16_LE ?
                    AAUDIO_FORMAT_PCM_I16 : AAUDIO_FORMAT_PCM_FLOAT;
    result = AAudio_createStreamBuilder(&builder);
    if (result != AAUDIO_OK) {
        if (builder)
            AAudioStreamBuilder_delete(builder);
        return aaudio_errno(result);
    }
    AAudioStreamBuilder_setDirection(builder, AAUDIO_DIRECTION_OUTPUT);
    AAudioStreamBuilder_setSharingMode(builder, AAUDIO_SHARING_MODE_SHARED);
    AAudioStreamBuilder_setPerformanceMode(builder,
                                           AAUDIO_PERFORMANCE_MODE_LOW_LATENCY);
    AAudioStreamBuilder_setUsage(builder, AAUDIO_USAGE_GAME);
    AAudioStreamBuilder_setContentType(builder, AAUDIO_CONTENT_TYPE_MUSIC);
    AAudioStreamBuilder_setFormat(builder, aaudio_format);
    AAudioStreamBuilder_setChannelCount(builder, (int32_t) channels);
    AAudioStreamBuilder_setSampleRate(builder, (int32_t) rate);
    callback_frames = (int32_t) period_frames;
    AAudioStreamBuilder_setFramesPerDataCallback(builder, callback_frames);
    AAudioStreamBuilder_setDataCallback(builder, stream_data_callback, handle);
    AAudioStreamBuilder_setErrorCallback(builder, stream_error_callback, handle);
    result = AAudioStreamBuilder_openStream(builder, &stream);
    AAudioStreamBuilder_delete(builder);
    if (result != AAUDIO_OK) {
        if (stream)
            AAudioStream_close(stream);
        return aaudio_errno(result);
    }
    callback_frames = AAudioStream_getFramesPerDataCallback(stream);
    if (AAudioStream_getFormat(stream) != aaudio_format ||
        AAudioStream_getChannelCount(stream) != (int32_t) channels ||
        AAudioStream_getSampleRate(stream) != (int32_t) rate ||
        callback_frames != (int32_t) period_frames) {
        AAudioStream_close(stream);
        return ENOTSUP;
    }
    buffer_result = AAudioStream_setBufferSizeInFrames(
            stream, (int32_t) period_frames);
    if (buffer_result <= 0) {
        AAudioStream_close(stream);
        return buffer_result < 0 ?
               aaudio_errno((aaudio_result_t) buffer_result) : EIO;
    }
    stream_state = AAudioStream_getState(stream);
    if (stream_state != AAUDIO_STREAM_STATE_OPEN) {
        AAudioStream_close(stream);
        return state_error(stream_state);
    }
    if (__atomic_load_n(&handle->stopping, __ATOMIC_ACQUIRE)) {
        AAudioStream_close(stream);
        return ESHUTDOWN;
    }
    pthread_mutex_lock(&handle->audioMutex);
    old_stream = handle->stream;
    handle->stream = NULL;
    __atomic_store_n(&handle->running, false, __ATOMIC_RELEASE);
    __atomic_store_n(&handle->paused, false, __ATOMIC_RELEASE);
    pthread_mutex_unlock(&handle->audioMutex);
    close_audio_stream(handle, old_stream);
    underrun_limit = ((uint64_t) rate + (uint64_t) period_frames * 4 - 1) /
                     ((uint64_t) period_frames * 4);
    if (underrun_limit < 3)
        underrun_limit = 3;
    pthread_mutex_lock(&handle->audioMutex);
    handle->stream = stream;
    handle->format = format;
    handle->channels = channels;
    handle->rate = rate;
    handle->bufferFrames = buffer_frames;
    handle->periodFrames = period_frames;
    handle->underrunLimit = (uint32_t) underrun_limit;
    __atomic_store_n(&handle->running, false, __ATOMIC_RELEASE);
    __atomic_store_n(&handle->paused, false, __ATOMIC_RELEASE);
    reset_audio_buffer_locked(handle);
    memset(handle->audioBuffer, 0,
           (size_t) buffer_frames * channels *
           (format == ALSA_IPC_FORMAT_S16_LE ? 2 : 4));
    pthread_mutex_unlock(&handle->audioMutex);
    return 0;
}

static int sink_start(void *user_data) {
    struct alsa_driver_handle *handle = user_data;
    AAudioStream *stream;
    bool first_start;
    int result;

    pthread_mutex_lock(&handle->audioMutex);
    stream = handle->stream;
    if (!stream) {
        pthread_mutex_unlock(&handle->audioMutex);
        return EBADFD;
    }
    if (__atomic_load_n(&handle->running, __ATOMIC_ACQUIRE) &&
        !__atomic_load_n(&handle->paused, __ATOMIC_ACQUIRE)) {
        pthread_mutex_unlock(&handle->audioMutex);
        return 0;
    }
    first_start = !handle->started;
    if (first_start) {
        handle->readBase = AAudioStream_getFramesRead(stream);
        handle->started = true;
    }
    __atomic_store_n(&handle->running, true, __ATOMIC_RELEASE);
    __atomic_store_n(&handle->paused, false, __ATOMIC_RELEASE);
    pthread_mutex_unlock(&handle->audioMutex);
    result = start_stream(handle, stream);
    if (result) {
        pthread_mutex_lock(&handle->audioMutex);
        __atomic_store_n(&handle->running, false, __ATOMIC_RELEASE);
        if (first_start)
            handle->started = false;
        pthread_mutex_unlock(&handle->audioMutex);
    }
    return result;
}

static int sink_stop(void *user_data) {
    struct alsa_driver_handle *handle = user_data;
    AAudioStream *stream;
    bool active;
    int result = 0;

    pthread_mutex_lock(&handle->audioMutex);
    stream = handle->stream;
    active = __atomic_load_n(&handle->running, __ATOMIC_ACQUIRE) ||
             __atomic_load_n(&handle->paused, __ATOMIC_ACQUIRE);
    __atomic_store_n(&handle->running, false, __ATOMIC_RELEASE);
    __atomic_store_n(&handle->paused, false, __ATOMIC_RELEASE);
    pthread_mutex_unlock(&handle->audioMutex);
    if (!stream)
        return EBADFD;
    if (active)
        result = stop_stream(handle, stream);
    if (result) {
        aaudio_stream_state_t state = AAudioStream_getState(stream);

        pthread_mutex_lock(&handle->audioMutex);
        if (state == AAUDIO_STREAM_STATE_STARTED)
            __atomic_store_n(&handle->running, true, __ATOMIC_RELEASE);
        else if (state == AAUDIO_STREAM_STATE_PAUSED)
            __atomic_store_n(&handle->paused, true, __ATOMIC_RELEASE);
        pthread_mutex_unlock(&handle->audioMutex);
        return result;
    }
    pthread_mutex_lock(&handle->audioMutex);
    reset_audio_buffer_locked(handle);
    pthread_mutex_unlock(&handle->audioMutex);
    return 0;
}

static int sink_pause(void *user_data) {
    struct alsa_driver_handle *handle = user_data;
    AAudioStream *stream;
    int result;

    pthread_mutex_lock(&handle->audioMutex);
    stream = handle->stream;
    if (!stream || !__atomic_load_n(&handle->running, __ATOMIC_ACQUIRE) ||
        __atomic_load_n(&handle->paused, __ATOMIC_ACQUIRE)) {
        pthread_mutex_unlock(&handle->audioMutex);
        return EBADFD;
    }
    pthread_mutex_unlock(&handle->audioMutex);
    result = pause_stream(handle, stream);
    if (result)
        return result;
    pthread_mutex_lock(&handle->audioMutex);
    __atomic_store_n(&handle->running, false, __ATOMIC_RELEASE);
    __atomic_store_n(&handle->paused, true, __ATOMIC_RELEASE);
    pthread_mutex_unlock(&handle->audioMutex);
    return 0;
}

static int sink_resume(void *user_data) {
    struct alsa_driver_handle *handle = user_data;
    AAudioStream *stream;
    int result;

    pthread_mutex_lock(&handle->audioMutex);
    stream = handle->stream;
    if (!stream || !__atomic_load_n(&handle->paused, __ATOMIC_ACQUIRE)) {
        pthread_mutex_unlock(&handle->audioMutex);
        return EBADFD;
    }
    __atomic_store_n(&handle->running, true, __ATOMIC_RELEASE);
    __atomic_store_n(&handle->paused, false, __ATOMIC_RELEASE);
    pthread_mutex_unlock(&handle->audioMutex);
    result = start_stream(handle, stream);
    if (result) {
        pthread_mutex_lock(&handle->audioMutex);
        __atomic_store_n(&handle->running, false, __ATOMIC_RELEASE);
        __atomic_store_n(&handle->paused, true, __ATOMIC_RELEASE);
        pthread_mutex_unlock(&handle->audioMutex);
    }
    return result;
}

static void apply_s16_gain(struct alsa_driver_handle *handle,
                           const int16_t *source, int16_t *target,
                           uint32_t samples) {
    double factor = handle->volumeFactor;

    for (uint32_t i = 0; i < samples; i++) {
        double value = source[i] * factor;

        if (value > 32767.0)
            value = 32767.0;
        else if (value < -32768.0)
            value = -32768.0;
        target[i] = (int16_t) value;
    }
}

static void apply_float_gain(struct alsa_driver_handle *handle,
                             const float *source, float *target,
                             uint32_t samples) {
    float factor = (float) handle->volumeFactor;

    for (uint32_t i = 0; i < samples; i++) {
        float value = source[i] * factor;

        if (value != value)
            value = 0.0f;
        else if (value > 1.0f)
            value = 1.0f;
        else if (value < -1.0f)
            value = -1.0f;
        target[i] = value;
    }
}

static int sink_write(void *user_data, const void *data, uint32_t offset,
                      uint32_t bytes, uint32_t frames) {
    struct alsa_driver_handle *handle = user_data;
    uint64_t consumer;
    uint64_t queued_end;
    uint64_t available;
    uint32_t sample_bytes;
    uint32_t frame_bytes;
    uint32_t samples;
    uint32_t consumer_offset;
    uint32_t distance;
    uint32_t first_frames;

    if (!data || bytes > ALSA_IPC_BULK_SIZE || !frames)
        return EINVAL;
    sample_bytes = handle->format == ALSA_IPC_FORMAT_S16_LE ? 2 : 4;
    frame_bytes = handle->channels * sample_bytes;
    if (!handle->channels || !handle->rate || !handle->bufferFrames ||
        offset >= handle->bufferFrames || frames > handle->bufferFrames ||
        frames > UINT32_MAX / handle->channels ||
        frames * handle->channels > UINT32_MAX / sample_bytes ||
        bytes != frames * frame_bytes)
        return EINVAL;
    samples = frames * handle->channels;
    if (handle->format == ALSA_IPC_FORMAT_S16_LE)
        apply_s16_gain(handle, data, (int16_t *) handle->scratch, samples);
    else
        apply_float_gain(handle, data, (float *) handle->scratch, samples);
    pthread_mutex_lock(&handle->audioMutex);
    if (!handle->stream ||
        __atomic_load_n(&handle->paused, __ATOMIC_ACQUIRE)) {
        pthread_mutex_unlock(&handle->audioMutex);
        return EBADFD;
    }
    if (__atomic_load_n(&handle->xrun, __ATOMIC_ACQUIRE)) {
        pthread_mutex_unlock(&handle->audioMutex);
        return EPIPE;
    }
    consumer = __atomic_load_n(&handle->consumerFrames, __ATOMIC_ACQUIRE);
    queued_end = __atomic_load_n(&handle->queuedEnd, __ATOMIC_RELAXED);
    available = queued_end > consumer ? queued_end - consumer : 0;
    consumer_offset = (uint32_t) (consumer % handle->bufferFrames);
    distance = offset >= consumer_offset ?
               offset - consumer_offset :
               handle->bufferFrames - consumer_offset + offset;
    if (distance != available || frames > handle->bufferFrames - distance) {
        pthread_mutex_unlock(&handle->audioMutex);
        return distance < available ? EPIPE : EINVAL;
    }
    first_frames = frames;
    if (first_frames > handle->bufferFrames - offset)
        first_frames = handle->bufferFrames - offset;
    memcpy(handle->audioBuffer + (size_t) offset * frame_bytes,
           handle->scratch, (size_t) first_frames * frame_bytes);
    if (frames > first_frames)
        memcpy(handle->audioBuffer,
               handle->scratch + (size_t) first_frames * frame_bytes,
               (size_t) (frames - first_frames) * frame_bytes);
    __atomic_store_n(&handle->queuedEnd, consumer + distance + frames,
                     __ATOMIC_RELEASE);
    pthread_mutex_unlock(&handle->audioMutex);
    return 0;
}

static int sink_drain(void *user_data) {
    struct alsa_driver_handle *handle = user_data;
    AAudioStream *stream;
    uint64_t consumer;
    uint64_t queued_end;
    uint64_t pending;
    uint32_t rate;
    int64_t read_base;
    int64_t target = -1;
    int64_t wait_ns;
    int64_t deadline;
    bool running;
    int result;
    int stop_result;
    struct timespec sleep_time;

    pthread_mutex_lock(&handle->audioMutex);
    stream = handle->stream;
    running = __atomic_load_n(&handle->running, __ATOMIC_ACQUIRE);
    if (!stream || __atomic_load_n(&handle->paused, __ATOMIC_ACQUIRE)) {
        pthread_mutex_unlock(&handle->audioMutex);
        return EBADFD;
    }
    __atomic_store_n(&handle->draining, true, __ATOMIC_RELEASE);
    consumer = __atomic_load_n(&handle->consumerFrames, __ATOMIC_ACQUIRE);
    queued_end = __atomic_load_n(&handle->queuedEnd, __ATOMIC_ACQUIRE);
    pending = queued_end > consumer ? queued_end - consumer : 0;
    rate = handle->rate;
    read_base = handle->readBase;
    pthread_mutex_unlock(&handle->audioMutex);
    if (!running) {
        result = sink_start(handle);
        if (result)
            goto finish;
    }
    wait_ns = (int64_t) pending * INT64_C(1000000000) / rate +
              INT64_C(2000000000);
    if (wait_ns > ALSA_MAX_OPERATION_NS)
        wait_ns = ALSA_MAX_OPERATION_NS;
    deadline = monotonic_ns() + wait_ns;
    sleep_time.tv_sec = 0;
    sleep_time.tv_nsec = ALSA_WAIT_SLICE_NS;
    while (true) {
        int error;

        if (__atomic_load_n(&handle->stopping, __ATOMIC_ACQUIRE)) {
            result = ESHUTDOWN;
            break;
        }
        consumer = __atomic_load_n(&handle->consumerFrames, __ATOMIC_ACQUIRE);
        queued_end = __atomic_load_n(&handle->queuedEnd, __ATOMIC_ACQUIRE);
        pending = queued_end > consumer ? queued_end - consumer : 0;
        error = __atomic_load_n(&handle->streamError, __ATOMIC_ACQUIRE);
        if (error) {
            result = error;
            break;
        }
        if (!pending && target < 0) {
            int64_t read = AAudioStream_getFramesRead(stream) - read_base;
            int64_t remaining;
            int64_t target_deadline;

            target = (int64_t) __atomic_load_n(&handle->lastDataFrame,
                                                __ATOMIC_ACQUIRE);
            if (read < 0)
                read = 0;
            remaining = target > read ? target - read : 0;
            target_deadline = monotonic_ns() +
                              remaining * INT64_C(1000000000) / rate +
                              INT64_C(1000000000);
            if (target_deadline > deadline)
                deadline = target_deadline;
        }
        if (target >= 0 &&
            AAudioStream_getFramesRead(stream) - read_base >= target) {
            result = 0;
            break;
        }
        if (AAudioStream_getState(stream) != AAUDIO_STREAM_STATE_STARTED) {
            result = EPIPE;
            break;
        }
        if (monotonic_ns() >= deadline) {
            result = ETIMEDOUT;
            break;
        }
        nanosleep(&sleep_time, NULL);
    }
finish:
    stop_result = stop_stream(handle, stream);
    pthread_mutex_lock(&handle->audioMutex);
    if (!stop_result)
        reset_audio_buffer_locked(handle);
    else {
        __atomic_store_n(&handle->running, false, __ATOMIC_RELEASE);
        __atomic_store_n(&handle->draining, false, __ATOMIC_RELEASE);
    }
    pthread_mutex_unlock(&handle->audioMutex);
    if (!result)
        result = stop_result;
    return result;
}

static int sink_pointer(void *user_data, uint32_t *frame_out) {
    struct alsa_driver_handle *handle = user_data;
    AAudioStream *stream;
    aaudio_stream_state_t state;
    uint64_t consumer;
    uint64_t queued_end;
    uint64_t queued_frames;
    uint32_t buffer_frames;
    uint32_t xrun;
    bool report_xrun = false;
    int error;

    if (!frame_out)
        return EBADFD;
    pthread_mutex_lock(&handle->audioMutex);
    stream = handle->stream;
    if (!stream || !handle->bufferFrames) {
        pthread_mutex_unlock(&handle->audioMutex);
        return EBADFD;
    }
    error = __atomic_load_n(&handle->streamError, __ATOMIC_ACQUIRE);
    xrun = __atomic_load_n(&handle->xrun, __ATOMIC_ACQUIRE);
    if (!error && xrun) {
        uint32_t expected = xrun;

        error = EPIPE;
        if (!(xrun & UINT32_C(0x80000000)) &&
            __atomic_compare_exchange_n(&handle->xrun, &expected,
                                        xrun | UINT32_C(0x80000000), false,
                                        __ATOMIC_ACQ_REL, __ATOMIC_ACQUIRE))
            report_xrun = true;
    }
    consumer = __atomic_load_n(&handle->consumerFrames, __ATOMIC_ACQUIRE);
    queued_end = __atomic_load_n(&handle->queuedEnd, __ATOMIC_ACQUIRE);
    queued_frames = queued_end > consumer ? queued_end - consumer : 0;
    buffer_frames = handle->bufferFrames;
    pthread_mutex_unlock(&handle->audioMutex);
    if (report_xrun)
        LOGE(ALSA_DRIVER_TAG,
             "AAudio ring xrun: reason=%u queued=%llu written=%lld read=%lld",
             xrun, (unsigned long long) queued_frames,
             (long long) AAudioStream_getFramesWritten(stream),
             (long long) AAudioStream_getFramesRead(stream));
    if (error)
        return error;
    state = AAudioStream_getState(stream);
    if (state == AAUDIO_STREAM_STATE_DISCONNECTED)
        return EPIPE;
    if (state == AAUDIO_STREAM_STATE_CLOSING ||
        state == AAUDIO_STREAM_STATE_CLOSED)
        return EBADFD;
    *frame_out = (uint32_t) (consumer % buffer_frames);
    return 0;
}

static void sink_closed(void *user_data) {
    close_stream(user_data);
}

static void destroy_shared_memory(struct alsa_driver_handle *handle) {
    if (handle->server)
        alsa_ipc_server_destroy(handle->server);
    handle->server = NULL;
    if (handle->ring) {
        SHMRingResult result = shm_ring_detach(handle->ring);

        if (result != SHM_RING_OK)
            LOGE(ALSA_DRIVER_TAG, "Failed to detach ALSA ring: %d", result);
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
Java_com_winfusion_core_shm_driver_ALSADriver_setupALSADriver(
        JNIEnv *env, jobject thiz, jint volume_gain) {
    struct alsa_driver_handle *handle;

    (void) thiz;
    if (volume_gain < -50 || volume_gain > 50) {
        throwJavaException(env, ALSA_DRIVER_EXCEPTION,
                           "Invalid ALSA volume gain.");
        return 0;
    }
    handle = calloc(1, sizeof(*handle));
    if (!handle) {
        throwJavaExceptionWithErrno(env, ALSA_DRIVER_EXCEPTION,
                                    "Failed to allocate ALSA driver.");
        return 0;
    }
    handle->memoryFd = -1;
    handle->volumeFactor = 1.0 + (double) volume_gain / 100.0;
    if (pthread_mutex_init(&handle->audioMutex, NULL)) {
        throwJavaException(env, ALSA_DRIVER_EXCEPTION,
                           "Failed to initialize ALSA audio lock.");
        free(handle);
        return 0;
    }
    handle->scratch = malloc(ALSA_IPC_BULK_SIZE);
    handle->audioBuffer = malloc(ALSA_IPC_BULK_SIZE);
    if (!handle->scratch || !handle->audioBuffer) {
        throwJavaExceptionWithErrno(env, ALSA_DRIVER_EXCEPTION,
                                    "Failed to allocate ALSA audio buffers.");
        free(handle->audioBuffer);
        free(handle->scratch);
        pthread_mutex_destroy(&handle->audioMutex);
        free(handle);
        return 0;
    }
    return (jlong) (uintptr_t) handle;
}

JNIEXPORT jint JNICALL
Java_com_winfusion_core_shm_driver_ALSADriver_setupSharedMemory(
        JNIEnv *env, jobject thiz, jlong native_handle) {
    struct alsa_driver_handle *handle =
            (struct alsa_driver_handle *) (uintptr_t) native_handle;
    AlsaIPCSink sink;
    AlsaIPCResult ipc_result;
    SHMRingResult ring_result;
    SHMRingRegion *ring = NULL;
    AlsaIPCServer *server = NULL;
    void *mapping = MAP_FAILED;
    void *bulk;
    size_t mapping_size;
    int memory_fd = -1;

    (void) thiz;
    if (!handle || handle->memoryFd >= 0) {
        throwJavaException(env, ALSA_DRIVER_EXCEPTION,
                           "Invalid ALSA driver state.");
        return -1;
    }
    if (!alsa_ipc_region_size(&mapping_size)) {
        throwJavaException(env, ALSA_DRIVER_EXCEPTION,
                           "Failed to calculate ALSA shared memory size.");
        return -1;
    }
    memory_fd = ashmem_create_region("WinfusionALSA", mapping_size);
    if (memory_fd < 0) {
        throwJavaExceptionWithErrno(env, ALSA_DRIVER_EXCEPTION,
                                    "Failed to create ALSA shared memory.");
        return -1;
    }
    mapping = mmap(NULL, mapping_size, PROT_READ | PROT_WRITE,
                   MAP_SHARED, memory_fd, 0);
    if (mapping == MAP_FAILED) {
        throwJavaExceptionWithErrno(env, ALSA_DRIVER_EXCEPTION,
                                    "Failed to map ALSA shared memory.");
        goto error;
    }
    ring_result = shm_ring_server_initialize(
            &ring, mapping, mapping_size, ALSA_IPC_RING_CAPACITY,
            create_generation(handle));
    if (ring_result != SHM_RING_OK) {
        throwJavaException(env, ALSA_DRIVER_EXCEPTION,
                           "Failed to initialize ALSA ring: %d", ring_result);
        goto error;
    }
    bulk = alsa_ipc_bulk_from_mapping(mapping, mapping_size);
    if (!bulk) {
        throwJavaException(env, ALSA_DRIVER_EXCEPTION,
                           "Failed to locate ALSA bulk buffer.");
        goto error;
    }
    memset(&sink, 0, sizeof(sink));
    sink.prepare = sink_prepare;
    sink.start = sink_start;
    sink.stop = sink_stop;
    sink.pause = sink_pause;
    sink.resume = sink_resume;
    sink.write = sink_write;
    sink.drain = sink_drain;
    sink.pointer = sink_pointer;
    sink.closed = sink_closed;
    ipc_result = alsa_ipc_server_create(&server, ring, bulk,
                                        ALSA_IPC_BULK_SIZE, &sink, handle);
    if (ipc_result != ALSA_IPC_OK) {
        throwJavaException(env, ALSA_DRIVER_EXCEPTION,
                           "Failed to initialize ALSA IPC server: %d",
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
        alsa_ipc_server_destroy(server);
    if (ring)
        shm_ring_detach(ring);
    if (mapping != MAP_FAILED)
        munmap(mapping, mapping_size);
    close(memory_fd);
    return -1;
}

JNIEXPORT void JNICALL
Java_com_winfusion_core_shm_driver_ALSADriver_startDriverLoop(
        JNIEnv *env, jobject thiz, jlong native_handle) {
    struct alsa_driver_handle *handle =
            (struct alsa_driver_handle *) (uintptr_t) native_handle;
    AlsaIPCResult result;

    (void) thiz;
    if (!handle || !handle->server) {
        throwJavaException(env, ALSA_SERVER_EXCEPTION,
                           "Invalid ALSA driver state.");
        return;
    }
    result = alsa_ipc_server_run(handle->server);
    if (result != ALSA_IPC_OK && result != ALSA_IPC_DISCONNECTED)
        throwJavaException(env, ALSA_SERVER_EXCEPTION,
                           "ALSA driver loop failed: %d", result);
}

JNIEXPORT void JNICALL
Java_com_winfusion_core_shm_driver_ALSADriver_stopDriverLoop(
        JNIEnv *env, jobject thiz, jlong native_handle) {
    struct alsa_driver_handle *handle =
            (struct alsa_driver_handle *) (uintptr_t) native_handle;

    (void) env;
    (void) thiz;
    if (!handle)
        return;
    __atomic_store_n(&handle->stopping, 1, __ATOMIC_RELEASE);
    if (handle->server)
        alsa_ipc_server_stop(handle->server);
}

JNIEXPORT void JNICALL
Java_com_winfusion_core_shm_driver_ALSADriver_doClean(
        JNIEnv *env, jobject thiz, jlong native_handle) {
    struct alsa_driver_handle *handle =
            (struct alsa_driver_handle *) (uintptr_t) native_handle;

    (void) env;
    (void) thiz;
    if (!handle)
        return;
    __atomic_store_n(&handle->stopping, 1, __ATOMIC_RELEASE);
    if (handle->server)
        alsa_ipc_server_stop(handle->server);
    destroy_shared_memory(handle);
    close_stream(handle);
    free(handle->audioBuffer);
    free(handle->scratch);
    pthread_mutex_destroy(&handle->audioMutex);
    free(handle);
}
