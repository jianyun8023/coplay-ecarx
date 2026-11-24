// SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-CoPlay-Commercial

#include <errno.h>
#include <jni.h>
#include <linux/wireless.h>
#include <string.h>
#include <sys/ioctl.h>
#include <sys/socket.h>
#include <unistd.h>

JNIEXPORT jintArray JNICALL
Java_run_jianyun_coplay_network_LegacyHotspotNative_query(
        JNIEnv *env, jobject self, jstring interface_name) {
    (void)self;
    struct iwreq request = {0};
    const char *name = (*env)->GetStringUTFChars(env, interface_name, NULL);
    if (name == NULL) return NULL;

    size_t length = strlen(name);
    jint reading[3] = {0};
    if (length >= sizeof(request.ifr_name)) {
        reading[0] = ENAMETOOLONG;
    } else {
        memcpy(request.ifr_name, name, length + 1);
    }
    (*env)->ReleaseStringUTFChars(env, interface_name, name);

    if (reading[0] == 0) {
        int fd = socket(AF_INET, SOCK_DGRAM | SOCK_CLOEXEC, 0);
        if (fd < 0) {
            reading[0] = errno;
        } else {
            if (ioctl(fd, SIOCGIWFREQ, &request) < 0) {
                reading[0] = errno;
            } else {
                reading[1] = request.u.freq.m;
                reading[2] = request.u.freq.e;
            }
            close(fd);
        }
    }

    jintArray result = (*env)->NewIntArray(env, 3);
    if (result != NULL) (*env)->SetIntArrayRegion(env, result, 0, 3, reading);
    return result;
}
