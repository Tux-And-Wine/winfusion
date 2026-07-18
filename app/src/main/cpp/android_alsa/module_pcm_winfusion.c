#include <alsa/asoundlib.h>
#include <alsa/pcm_external.h>
#include <shm/drivers/alsa_driver.h>

#include <errno.h>
#include <poll.h>
#include <stdbool.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include <sys/timerfd.h>
#include <time.h>
#include <unistd.h>

#define WINFUSION_COMMAND_TIMEOUT_NS UINT64_C(10000000000)
#define WINFUSION_START_TIMEOUT_NS UINT64_C(60000000000)
#define WINFUSION_DRAIN_TIMEOUT_NS UINT64_C(120000000000)
#define WINFUSION_TRANSFER_BYTES UINT32_C(65536)
#define WINFUSION_POLL_MAX_NS UINT64_C(20000000)

typedef struct {
    snd_pcm_ioplug_t io;
    AlsaIPCClient *client;
    uint8_t *transferBuffer;
    uint32_t frameBytes;
    int timerFd;
    bool prepared;
} WinfusionPCM;

static WinfusionPCM *winfusion_pcm(snd_pcm_ioplug_t *io) {
    return io->private_data;
}

static int ipc_error(WinfusionPCM *pcm, const char *operation,
                     AlsaIPCResult result) {
    int error = alsa_ipc_result_errno(pcm->client, result);

    SNDERR("%s failed: result=%d status=%u detail=%u errno=%d", operation,
           result, alsa_ipc_client_last_status(pcm->client),
           alsa_ipc_client_last_detail(pcm->client), error);
    return -error;
}

static int set_poll_timer(WinfusionPCM *pcm, bool enabled) {
    struct itimerspec timer = {0};

    if (enabled) {
        uint64_t interval_ns;

        if (!pcm->io.rate || !pcm->io.period_size)
            return -EINVAL;
        interval_ns = ((uint64_t) pcm->io.period_size * UINT64_C(1000000000) +
                       pcm->io.rate - 1) / pcm->io.rate;
        if (interval_ns > WINFUSION_POLL_MAX_NS)
            interval_ns = WINFUSION_POLL_MAX_NS;
        timer.it_value.tv_sec = (time_t) (interval_ns / UINT64_C(1000000000));
        timer.it_value.tv_nsec = (long) (interval_ns % UINT64_C(1000000000));
        timer.it_interval = timer.it_value;
    }
    if (timerfd_settime(pcm->timerFd, 0, &timer, NULL) < 0)
        return -errno;
    return 0;
}

static uint32_t ipc_format(snd_pcm_format_t format) {
    if (format == SND_PCM_FORMAT_S16_LE)
        return ALSA_IPC_FORMAT_S16_LE;
    if (format == SND_PCM_FORMAT_FLOAT_LE)
        return ALSA_IPC_FORMAT_FLOAT_LE;
    return 0;
}

static int winfusion_close(snd_pcm_ioplug_t *io) {
    WinfusionPCM *pcm = winfusion_pcm(io);

    if (pcm->client) {
        alsa_ipc_client_close(pcm->client, WINFUSION_COMMAND_TIMEOUT_NS);
        alsa_ipc_client_destroy(pcm->client);
    }
    if (pcm->timerFd >= 0)
        close(pcm->timerFd);
    free(pcm->transferBuffer);
    free(pcm);
    return 0;
}

static int winfusion_prepare(snd_pcm_ioplug_t *io) {
    WinfusionPCM *pcm = winfusion_pcm(io);
    uint32_t format = ipc_format(io->format);
    uint32_t sample_bytes;
    AlsaIPCResult result;
    int timer_result;

    if (!format || io->channels < ALSA_IPC_CHANNELS_MIN ||
        io->channels > ALSA_IPC_CHANNELS_MAX ||
        io->rate < ALSA_IPC_RATE_MIN || io->rate > ALSA_IPC_RATE_MAX ||
        !io->buffer_size || io->buffer_size > UINT32_MAX)
        return -EINVAL;
    timer_result = set_poll_timer(pcm, false);
    if (timer_result < 0)
        return timer_result;
    sample_bytes = format == ALSA_IPC_FORMAT_S16_LE ? 2 : 4;
    pcm->frameBytes = sample_bytes * io->channels;
    result = alsa_ipc_client_prepare(pcm->client, format, io->channels,
                                     io->rate, (uint32_t) io->buffer_size,
                                     (uint32_t) io->period_size,
                                     WINFUSION_COMMAND_TIMEOUT_NS);
    pcm->prepared = result == ALSA_IPC_OK;
    if (result != ALSA_IPC_OK)
        return ipc_error(pcm, "PREPARE", result);
    timer_result = set_poll_timer(pcm, true);
    if (timer_result < 0) {
        pcm->prepared = false;
        alsa_ipc_client_stop(pcm->client, WINFUSION_COMMAND_TIMEOUT_NS);
        return timer_result;
    }
    return 0;
}

static int winfusion_start(snd_pcm_ioplug_t *io) {
    WinfusionPCM *pcm = winfusion_pcm(io);
    AlsaIPCResult result;
    int timer_result;

    if (!pcm->prepared)
        return -EBADFD;
    result = alsa_ipc_client_start(pcm->client,
                                   WINFUSION_START_TIMEOUT_NS);
    if (result != ALSA_IPC_OK)
        return ipc_error(pcm, "START", result);
    timer_result = set_poll_timer(pcm, true);
    if (timer_result < 0) {
        alsa_ipc_client_stop(pcm->client, WINFUSION_COMMAND_TIMEOUT_NS);
        return timer_result;
    }
    return 0;
}

static int winfusion_stop(snd_pcm_ioplug_t *io) {
    WinfusionPCM *pcm = winfusion_pcm(io);
    AlsaIPCResult result;
    int timer_result = set_poll_timer(pcm, false);

    if (!pcm->prepared)
        return timer_result;
    result = alsa_ipc_client_stop(pcm->client,
                                  WINFUSION_COMMAND_TIMEOUT_NS);
    if (result != ALSA_IPC_OK)
        return ipc_error(pcm, "STOP", result);
    return timer_result;
}

static int winfusion_pause(snd_pcm_ioplug_t *io, int enable) {
    WinfusionPCM *pcm = winfusion_pcm(io);
    AlsaIPCResult result = enable ?
            alsa_ipc_client_pause(pcm->client,
                                  WINFUSION_COMMAND_TIMEOUT_NS) :
            alsa_ipc_client_resume(pcm->client,
                                   WINFUSION_COMMAND_TIMEOUT_NS);

    if (result != ALSA_IPC_OK)
        return ipc_error(pcm, enable ? "PAUSE" : "RESUME", result);
    return set_poll_timer(pcm, !enable);
}

static int winfusion_resume(snd_pcm_ioplug_t *io) {
    WinfusionPCM *pcm = winfusion_pcm(io);
    AlsaIPCResult result = alsa_ipc_client_resume(
            pcm->client, WINFUSION_COMMAND_TIMEOUT_NS);

    if (result != ALSA_IPC_OK)
        return ipc_error(pcm, "RESUME", result);
    return set_poll_timer(pcm, true);
}

static int winfusion_drain(snd_pcm_ioplug_t *io) {
    WinfusionPCM *pcm = winfusion_pcm(io);
    AlsaIPCResult result;
    int timer_result;

    timer_result = set_poll_timer(pcm, false);
    if (timer_result < 0)
        return timer_result;
    result = alsa_ipc_client_drain(pcm->client, WINFUSION_DRAIN_TIMEOUT_NS);

    return result == ALSA_IPC_OK ? 0 : ipc_error(pcm, "DRAIN", result);
}

static snd_pcm_sframes_t winfusion_pointer(snd_pcm_ioplug_t *io) {
    WinfusionPCM *pcm = winfusion_pcm(io);
    uint32_t frame;
    AlsaIPCResult result = alsa_ipc_client_pointer(
            pcm->client, &frame, WINFUSION_COMMAND_TIMEOUT_NS);

    return result == ALSA_IPC_OK ? (snd_pcm_sframes_t) frame :
           (snd_pcm_sframes_t) ipc_error(pcm, "POINTER", result);
}

static int winfusion_poll_revents(snd_pcm_ioplug_t *io, struct pollfd *pfd,
                                  unsigned int count,
                                  unsigned short *revents) {
    WinfusionPCM *pcm = winfusion_pcm(io);
    uint64_t expirations;
    ssize_t read_result;

    if (!pfd || count != 1 || !revents || pfd->fd != pcm->timerFd)
        return -EINVAL;
    *revents = pfd->revents & (POLLERR | POLLHUP | POLLNVAL);
    if (!(pfd->revents & POLLIN))
        return 0;
    do {
        read_result = read(pcm->timerFd, &expirations, sizeof(expirations));
    } while (read_result < 0 && errno == EINTR);
    if (read_result < 0) {
        if (errno == EAGAIN)
            return 0;
        return -errno;
    }
    if (read_result != sizeof(expirations))
        return -EIO;
    *revents |= POLLOUT;
    return 0;
}

static int copy_frames(WinfusionPCM *pcm,
                       const snd_pcm_channel_area_t *areas,
                       snd_pcm_uframes_t offset, uint32_t frames) {
    uint32_t sample_bytes = pcm->frameBytes / pcm->io.channels;

    for (uint32_t channel = 0; channel < pcm->io.channels; channel++) {
        const snd_pcm_channel_area_t *area = &areas[channel];

        if ((area->first & 7) || (area->step & 7) || !area->addr)
            return -EINVAL;
        for (uint32_t frame = 0; frame < frames; frame++) {
            const uint8_t *source = (const uint8_t *) area->addr +
                    area->first / 8 +
                    (offset + frame) * (area->step / 8);
            uint8_t *target = pcm->transferBuffer +
                    ((size_t) frame * pcm->io.channels + channel) *
                    sample_bytes;

            memcpy(target, source, sample_bytes);
        }
    }
    return 0;
}

static snd_pcm_sframes_t winfusion_transfer(
        snd_pcm_ioplug_t *io, const snd_pcm_channel_area_t *areas,
        snd_pcm_uframes_t offset, snd_pcm_uframes_t size) {
    WinfusionPCM *pcm = winfusion_pcm(io);
    snd_pcm_uframes_t completed = 0;
    uint32_t max_frames;

    if (!pcm->prepared || !pcm->frameBytes || !areas)
        return -EBADFD;
    max_frames = WINFUSION_TRANSFER_BYTES / pcm->frameBytes;
    if (!max_frames)
        return -EINVAL;
    while (completed < size) {
        snd_pcm_uframes_t remaining = size - completed;
        uint32_t frames = remaining > max_frames ? max_frames :
                          (uint32_t) remaining;
        uint32_t bytes = frames * pcm->frameBytes;
        AlsaIPCResult result;
        int copy_result;

        copy_result = copy_frames(pcm, areas, offset + completed, frames);
        if (copy_result)
            return completed ? (snd_pcm_sframes_t) completed : copy_result;
        result = alsa_ipc_client_write(pcm->client, pcm->transferBuffer,
                                        (uint32_t) ((io->appl_ptr + completed) %
                                                    io->buffer_size),
                                        bytes, frames,
                                        WINFUSION_COMMAND_TIMEOUT_NS);
        if (result != ALSA_IPC_OK)
            return completed ? (snd_pcm_sframes_t) completed :
                   (snd_pcm_sframes_t) ipc_error(pcm, "WRITE", result);
        completed += frames;
    }
    return (snd_pcm_sframes_t) completed;
}

static const snd_pcm_ioplug_callback_t winfusion_callbacks = {
    .start = winfusion_start,
    .stop = winfusion_stop,
    .pointer = winfusion_pointer,
    .transfer = winfusion_transfer,
    .close = winfusion_close,
    .prepare = winfusion_prepare,
    .drain = winfusion_drain,
    .pause = winfusion_pause,
    .resume = winfusion_resume,
    .poll_revents = winfusion_poll_revents
};

static int set_hardware_constraints(WinfusionPCM *pcm) {
    static const unsigned int accesses[] = {
        SND_PCM_ACCESS_RW_INTERLEAVED
    };
    static const unsigned int formats[] = {
        SND_PCM_FORMAT_S16_LE,
        SND_PCM_FORMAT_FLOAT_LE
    };
    int result;

    result = snd_pcm_ioplug_set_param_list(
            &pcm->io, SND_PCM_IOPLUG_HW_ACCESS,
            sizeof(accesses) / sizeof(accesses[0]), accesses);
    if (result < 0)
        return result;
    result = snd_pcm_ioplug_set_param_list(
            &pcm->io, SND_PCM_IOPLUG_HW_FORMAT,
            sizeof(formats) / sizeof(formats[0]), formats);
    if (result < 0)
        return result;
    result = snd_pcm_ioplug_set_param_minmax(
            &pcm->io, SND_PCM_IOPLUG_HW_CHANNELS,
            ALSA_IPC_CHANNELS_MIN, ALSA_IPC_CHANNELS_MAX);
    if (result < 0)
        return result;
    result = snd_pcm_ioplug_set_param_minmax(
            &pcm->io, SND_PCM_IOPLUG_HW_RATE,
            ALSA_IPC_RATE_MIN, ALSA_IPC_RATE_MAX);
    if (result < 0)
        return result;
    result = snd_pcm_ioplug_set_param_minmax(
            &pcm->io, SND_PCM_IOPLUG_HW_PERIOD_BYTES, 256, 65536);
    if (result < 0)
        return result;
    result = snd_pcm_ioplug_set_param_minmax(
            &pcm->io, SND_PCM_IOPLUG_HW_PERIODS, 2, 8);
    if (result < 0)
        return result;
    return snd_pcm_ioplug_set_param_minmax(
            &pcm->io, SND_PCM_IOPLUG_HW_BUFFER_BYTES, 512,
            ALSA_IPC_BULK_SIZE);
}

SND_PCM_PLUGIN_DEFINE_FUNC(winfusion) {
    snd_config_iterator_t iterator;
    snd_config_iterator_t next;
    WinfusionPCM *pcm;
    AlsaIPCResult ipc_result;
    int result;

    (void) root;
    snd_config_for_each(iterator, next, conf) {
        snd_config_t *entry = snd_config_iterator_entry(iterator);
        const char *id;

        if (snd_config_get_id(entry, &id) < 0)
            continue;
        if (!strcmp(id, "comment") || !strcmp(id, "type") ||
            !strcmp(id, "hint"))
            continue;
        SNDERR("Unknown field %s", id);
        return -EINVAL;
    }
    if (stream != SND_PCM_STREAM_PLAYBACK)
        return -EINVAL;
    pcm = calloc(1, sizeof(*pcm));
    if (!pcm)
        return -ENOMEM;
    pcm->timerFd = -1;
    pcm->transferBuffer = malloc(WINFUSION_TRANSFER_BYTES);
    if (!pcm->transferBuffer) {
        free(pcm);
        return -ENOMEM;
    }
    pcm->timerFd = timerfd_create(CLOCK_MONOTONIC,
                                  TFD_CLOEXEC | TFD_NONBLOCK);
    if (pcm->timerFd < 0) {
        result = -errno;
        free(pcm->transferBuffer);
        free(pcm);
        return result;
    }
    ipc_result = alsa_ipc_client_connect_from_env(
            &pcm->client, WINFUSION_COMMAND_TIMEOUT_NS);
    if (ipc_result != ALSA_IPC_OK) {
        result = -alsa_ipc_result_errno(NULL, ipc_result);
        close(pcm->timerFd);
        free(pcm->transferBuffer);
        free(pcm);
        return result;
    }
    pcm->io.version = SND_PCM_IOPLUG_VERSION;
    pcm->io.name = "WinFusion PCM";
    pcm->io.callback = &winfusion_callbacks;
    pcm->io.private_data = pcm;
    pcm->io.poll_fd = pcm->timerFd;
    pcm->io.poll_events = POLLIN;
    result = snd_pcm_ioplug_create(&pcm->io, name, stream, mode);
    if (result < 0) {
        alsa_ipc_client_close(pcm->client, WINFUSION_COMMAND_TIMEOUT_NS);
        alsa_ipc_client_destroy(pcm->client);
        close(pcm->timerFd);
        free(pcm->transferBuffer);
        free(pcm);
        return result;
    }
    result = set_hardware_constraints(pcm);
    if (result < 0) {
        snd_pcm_close(pcm->io.pcm);
        return result;
    }
    *pcmp = pcm->io.pcm;
    return 0;
}

SND_PCM_PLUGIN_SYMBOL(winfusion);
