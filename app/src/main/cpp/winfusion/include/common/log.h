#ifndef WINFUSION_LOG_H
#define WINFUSION_LOG_H

#include <jni.h>
#include <android/log.h>

void throwJavaException(JNIEnv *env, const char *className, const char *msg, ...);
void throwJavaExceptionWithErrno(JNIEnv *env, const char *className, const char *msg, ...);

int LOGW(const char *, const char *, ...);
int LOGE(const char *, const char *, ...);
int LOGD(const char *, const char *, ...);

int LOGW_ERRNO(const char *, const char *, ...);
int LOGE_ERRNO(const char *, const char *, ...);
int LOGD_ERRNO(const char *, const char *, ...);

int LOGW_AP(const char *, const char *, va_list);
int LOGE_AP(const char *, const char *, va_list);
int LOGD_AP(const char *, const char *, va_list);

/*
 * Start a fresh copy of the log in a file, in the directory container logs are
 * exported to, so that one run of the compositor is one file that can be sent
 * as it is. Called when the compositor is created; every line after it is
 * appended to the file as well as written to logcat. Does nothing (and logs
 * nothing) if no path can be opened.
 */
void winfusion_log_file_open(void);

#endif //WINFUSION_LOG_H
