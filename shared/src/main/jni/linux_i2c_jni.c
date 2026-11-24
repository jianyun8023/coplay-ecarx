// SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-CoPlay-Commercial

#include <errno.h>
#include <fcntl.h>
#include <jni.h>
#include <linux/i2c-dev.h>
#include <linux/i2c.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/ioctl.h>
#include <unistd.h>

static void throw_i2c_error(JNIEnv *env, const char *operation, int code) {
    jclass type = (*env)->FindClass(env, "run/jianyun/coplay/transport/LinuxI2cNativeException");
    if (type == NULL) return;
    jmethodID constructor = (*env)->GetMethodID(env, type, "<init>", "(ILjava/lang/String;)V");
    if (constructor == NULL) return;

    char description[192];
    snprintf(description, sizeof(description), "I2C %s: %s (errno %d)",
             operation, strerror(code), code);
    jstring message = (*env)->NewStringUTF(env, description);
    if (message == NULL) return;
    jthrowable exception = (*env)->NewObject(env, type, constructor, (jint)code, message);
    if (exception != NULL) (*env)->Throw(env, exception);
}

JNIEXPORT jint JNICALL
Java_run_jianyun_coplay_transport_LinuxI2cNative_open(JNIEnv *env, jobject self, jstring path) {
    (void)self;
    const char *name = (*env)->GetStringUTFChars(env, path, NULL);
    if (name == NULL) return -1;

    int fd;
    do {
        fd = open(name, O_RDWR | O_CLOEXEC);
    } while (fd < 0 && errno == EINTR);
    int code = errno;
    (*env)->ReleaseStringUTFChars(env, path, name);
    if (fd < 0) throw_i2c_error(env, "open", code);
    return fd;
}

JNIEXPORT jbyteArray JNICALL
Java_run_jianyun_coplay_transport_LinuxI2cNative_transaction(
        JNIEnv *env, jobject self, jint fd, jint address, jbyteArray write_data, jint read_length) {
    (void)self;
    jsize write_length = (*env)->GetArrayLength(env, write_data);
    jbyteArray result = (*env)->NewByteArray(env, read_length);
    if (result == NULL) return NULL;

    // The Kotlin transport checks both 16-bit lengths and requires at least one message.
    // Copy into native storage so the blocking transfer does not pin managed memory.
    uint8_t *storage = malloc((size_t)write_length + (size_t)read_length);
    if (storage == NULL) {
        throw_i2c_error(env, "allocate transfer buffer", ENOMEM);
        return NULL;
    }

    struct i2c_msg messages[2];
    struct i2c_rdwr_ioctl_data transfer = { .msgs = messages };
    if (write_length > 0) {
        (*env)->GetByteArrayRegion(env, write_data, 0, write_length, (jbyte *)storage);
        if ((*env)->ExceptionCheck(env)) {
            free(storage);
            return NULL;
        }
        messages[transfer.nmsgs++] = (struct i2c_msg){
            .addr = (uint16_t)address, .len = (uint16_t)write_length, .buf = storage
        };
    }
    uint8_t *reply = storage + write_length;
    if (read_length > 0) {
        messages[transfer.nmsgs++] = (struct i2c_msg){
            .addr = (uint16_t)address, .len = (uint16_t)read_length, .buf = reply, .flags = I2C_M_RD
        };
    }

    int completed;
    do {
        completed = ioctl(fd, I2C_RDWR, &transfer);
    } while (completed < 0 && errno == EINTR);
    if (completed != (int)transfer.nmsgs) {
        int code = completed < 0 ? errno : EIO;
        free(storage);
        throw_i2c_error(env, "transfer", code);
        return NULL;
    }

    if (read_length > 0) {
        (*env)->SetByteArrayRegion(env, result, 0, read_length, (const jbyte *)reply);
    }
    free(storage);
    return result;
}

JNIEXPORT void JNICALL
Java_run_jianyun_coplay_transport_LinuxI2cNative_close(JNIEnv *env, jobject self, jint fd) {
    (void)self;
    if (close(fd) < 0) throw_i2c_error(env, "close", errno);
}
