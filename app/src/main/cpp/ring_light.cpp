#include <jni.h>
#include <fcntl.h>
#include <sys/ioctl.h>
#include <unistd.h>
#include <android/log.h>

#define TAG "RingLightJNI"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, TAG, __VA_ARGS__)

/**
 * Requirement 1: Ring Light PWM Controller (JNI/C++)
 * Opens /dev/sunxi_pwm1 and sends the ioctl command 0x5005 with the brightness value.
 */
extern "C"
JNIEXPORT void JNICALL
Java_com_partybox_photobooth_mcu_RingLightManager_nativeSetBrightness(JNIEnv *env, jobject thiz, jint value) {
    // Open the PWM device node
    int fd = open("/dev/sunxi_pwm1", O_RDWR);
    if (fd < 0) {
        LOGE("Failed to open /dev/sunxi_pwm1: %m");
        return;
    }

    // Send the ioctl command 0x5005 as required
    // ioctl(fd, command, parameter)
    if (ioctl(fd, 0x5005, value) < 0) {
        LOGE("Failed to send ioctl 0x5005 with value %d: %m", value);
    } else {
        LOGI("Successfully set Ring Light brightness to %d", value);
    }

    // Always close the file descriptor
    close(fd);
}
