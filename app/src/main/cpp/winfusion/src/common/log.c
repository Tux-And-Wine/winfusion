#include <jni.h>
#include <stdio.h>
#include <string.h>
#include <time.h>
#include <errno.h>
#include <pthread.h>
#include <common/log.h>

/* Long enough for the compositor's own diagnostic lines, which are the
 * longest anything here writes: a truncated line is a debug session spent on
 * a message that looks complete and is not. */
#define LOG_BUFFER_SIZE 1024

static void internalFormatMsg(char [LOG_BUFFER_SIZE], const char *, va_list);
static void internalFormatMsgWithErrno(char [LOG_BUFFER_SIZE], const char *, va_list);

static void internalThrowJavaException(JNIEnv *, const char *, const char *);

static int internalLogAp(int, const char *, const char *, va_list);
static int internalLogErrno(int, const char *,const char *, va_list);

static void logFileLine(const char *tag, const char *msg);

/*
 * A copy of every log line, in a file.
 *
 * These lines go to logcat, and logcat is not a record of a run: the tag they
 * are written under is a debug tag, which the default log buffer filters out,
 * and what is collected from a device is a window on a running system rather
 * than the run that is being reported. The compositor's own decisions -- where
 * a window was placed and what the desktop was enlarged by, which focus was
 * given and why -- are only in these lines, so they are written next to the
 * container's log as well, in the directory logs are collected from already.
 *
 * The file is opened when the compositor is created and every line after that
 * is appended to it, so one run of the container is one file. A line is
 * flushed as it is written: the process is killed rather than shut down when
 * the container is stopped, and a buffer that is never flushed is a run whose
 * last lines -- the interesting ones -- are missing.
 *
 * The paths are tried in order, and the last two are the app's own files
 * directory rather than shared storage: whether the process may create a file
 * under /sdcard/Download depends on the platform's storage rules and on the
 * app holding the permission, and neither is a thing this code can find out by
 * opening a file. The files directory always works, and a report that says
 * where the file is (see below) is better than a report that cannot be made.
 */
static const char *log_file_paths[] = {
    "/sdcard/Download/WinFusion/weston_logs.txt",
    "/storage/emulated/0/Download/WinFusion/weston_logs.txt",
    "/data/user/0/com.winfusion/files/weston_logs.txt",
    "/data/data/com.winfusion/files/weston_logs.txt",
};

static pthread_mutex_t log_file_mutex = PTHREAD_MUTEX_INITIALIZER;
static FILE *log_file = NULL;

void winfusion_log_file_open(int enabled) {
    size_t i;
    const char *opened = NULL;

    pthread_mutex_lock(&log_file_mutex);

    if (log_file) {
        fclose(log_file);
        log_file = NULL;
    }

    if (!enabled) {
        pthread_mutex_unlock(&log_file_mutex);
        /* 明说是"被设置关掉"，而不是"打不开"：这两种情况在报告里是完全不同的事，
         * 后者意味着路径或权限有问题，前者是用户的选择。 */
        LOGW("WinfusionLog", "compositor log file disabled in settings; the "
                             "compositor's lines are in logcat only "
                             "(adb logcat -s WinfusionWeston:D "
                             "WinfusionWestonInput:D WinfusionLog:D *:S)");
        return;
    }

    for (i = 0; i < sizeof(log_file_paths) / sizeof(log_file_paths[0]); i++) {
        if ((log_file = fopen(log_file_paths[i], "w")))
            break;
    }

    if (log_file) {
        time_t now = time(NULL);
        struct tm tm;

        opened = log_file_paths[i];
        localtime_r(&now, &tm);
        fprintf(log_file,
                "=== winfusion native log, opened %04d-%02d-%02d %02d:%02d:%02d ===\n",
                tm.tm_year + 1900, tm.tm_mon + 1, tm.tm_mday,
                tm.tm_hour, tm.tm_min, tm.tm_sec);
        fflush(log_file);
    }

    pthread_mutex_unlock(&log_file_mutex);

    /* Where the file ended up, or that there is none -- said at WARN because
     * the compositor's own lines are DEBUG and the default logcat filter
     * drops those, so a run whose log file could not be created would
     * otherwise be reported as a run with no diagnostics at all. Not logged
     * under the lock above: this goes through the same lock. */
    if (opened)
        LOGW("WinfusionLog", "compositor log file: %s", opened);
    else
        LOGW("WinfusionLog", "no compositor log file could be opened; tried "
                             "%zu paths, the compositor's lines are in logcat "
                             "only (adb logcat -s WinfusionWeston:D "
                             "WinfusionWestonInput:D WinfusionLog:D *:S)",
             sizeof(log_file_paths) / sizeof(log_file_paths[0]));
}

static void logFileLine(const char *tag, const char *msg) {
    time_t now;
    struct tm tm;

    pthread_mutex_lock(&log_file_mutex);
    if (log_file) {
        now = time(NULL);
        localtime_r(&now, &tm);
        fprintf(log_file, "[%02d:%02d:%02d] %s: %s\n",
                tm.tm_hour, tm.tm_min, tm.tm_sec, tag, msg);
        fflush(log_file);
    }
    pthread_mutex_unlock(&log_file_mutex);
}

void throwJavaException(JNIEnv *env, const char *className, const char *msg, ...) {
    char buf[LOG_BUFFER_SIZE];
    va_list args, args_cy;

    va_start(args, msg);
    va_copy(args_cy, args);

    internalFormatMsg(buf, msg, args_cy);
    internalThrowJavaException(env, className, buf);

    va_end(args_cy);
    va_end(args);
}

void throwJavaExceptionWithErrno(JNIEnv *env, const char *className, const char *msg, ...) {
    char buf[LOG_BUFFER_SIZE];
    va_list args, args_cy;

    va_start(args, msg);
    va_copy(args_cy, args);

    internalFormatMsgWithErrno(buf, msg, args);
    internalThrowJavaException(env, className, buf);

    va_end(args_cy);
    va_end(args);
}

int LOGW_AP(const char *tag, const char *msg, va_list args) {
    return internalLogAp(ANDROID_LOG_WARN, tag, msg, args);
}

int LOGE_AP(const char *tag, const char *msg, va_list args) {
    return internalLogAp(ANDROID_LOG_ERROR, tag, msg, args);
}

int LOGD_AP(const char *tag, const char *msg, va_list args) {
    return internalLogAp(ANDROID_LOG_DEBUG, tag, msg, args);
}

int LOGW(const char *tag, const char * msg, ...) {
    va_list args, args_cy;

    va_start(args, msg);
    va_copy(args_cy, args);

    int ret = LOGW_AP(tag, msg, args);

    va_end(args_cy);
    va_end(args);
    return ret;
}

int LOGE(const char *tag, const char * msg, ...) {
    va_list args, args_cy;

    va_start(args, msg);
    va_copy(args_cy, args);

    int ret = LOGE_AP(tag, msg, args);

    va_end(args_cy);
    va_end(args);
    return ret;
}

int LOGD(const char *tag, const char * msg, ...) {
    va_list args, args_cy;

    va_start(args, msg);
    va_copy(args_cy, args);

    int ret = LOGD_AP(tag, msg, args);

    va_end(args_cy);
    va_end(args);
    return ret;
}

int LOGW_ERRNO(const char *tag, const char * msg, ...) {
    va_list args, args_cy;

    va_start(args, msg);
    va_copy(args_cy, args);

    int ret = internalLogErrno(ANDROID_LOG_WARN, tag, msg, args);

    va_end(args_cy);
    va_end(args);
    return ret;
}

int LOGE_ERRNO(const char *tag, const char * msg, ...) {
    va_list args, args_cy;

    va_start(args, msg);
    va_copy(args_cy, args);

    int ret = internalLogErrno(ANDROID_LOG_ERROR, tag, msg, args);

    va_end(args_cy);
    va_end(args);
    return ret;
}

int LOGD_ERRNO(const char *tag, const char * msg, ...) {
    va_list args, args_cy;

    va_start(args, msg);
    va_copy(args_cy, args);

    int ret = internalLogErrno(ANDROID_LOG_DEBUG, tag, msg, args);

    va_end(args_cy);
    va_end(args);
    return ret;
}

static void internalFormatMsg(char dest[LOG_BUFFER_SIZE], const char *msg, va_list args) {
    vsnprintf(dest, LOG_BUFFER_SIZE, msg, args);
}

static void internalFormatMsgWithErrno(char dest[LOG_BUFFER_SIZE], const char * msg, va_list args) {
    int err = errno;
    char buf[2][LOG_BUFFER_SIZE];

    internalFormatMsg(buf[0], msg, args);
    strerror_r(err, buf[1], LOG_BUFFER_SIZE);
    snprintf(dest, LOG_BUFFER_SIZE, "%s (errno:%d %s)", buf[0], err, buf[1]);
}

static void internalThrowJavaException(JNIEnv *env, const char *className, const char *realMsg) {
    jclass exceptionClass = (*env)->FindClass(env, className);

    if (!exceptionClass)
        return;

    (*env)->ThrowNew(env, exceptionClass, realMsg);
    (*env)->DeleteLocalRef(env, exceptionClass);
}

static int internalLogAp(int logLevel, const char *tag, const char *msg, va_list args) {
    char buf[LOG_BUFFER_SIZE];
    internalFormatMsg(buf, msg, args);
    logFileLine(tag, buf);
    /* The message is passed as an argument rather than as the format: it has
     * already been formatted, and a window title or any other text with a '%'
     * in it would otherwise be read as a conversion with no argument behind it. */
    return __android_log_print(logLevel, tag, "%s", buf);
}

static int internalLogErrno(int logLevel, const char *tag, const char *msg, va_list args) {
    char buf[LOG_BUFFER_SIZE];
    internalFormatMsgWithErrno(buf, msg, args);
    logFileLine(tag, buf);
    return __android_log_print(logLevel, tag, "%s", buf);
}
