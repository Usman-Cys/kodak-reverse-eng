package com.partybox.photobooth.mcu

import android.util.Log

/**
 * Requirement 1: Ring Light PWM Controller
 * Controls the Ring LED via a hardware PWM node at /dev/sunxi_pwm1.
 */
object RingLightManager {
    private const val TAG = "RingLightManager"
    private const val PWM_NODE = "/dev/sunxi_pwm1"

    init {
        // Fix 4: Fix Ring Light JNI Loading
        try {
            System.loadLibrary("ring_light")
        } catch (e: UnsatisfiedLinkError) {
            Log.e(TAG, "Failed to load native library 'ring_light': ${e.message}")
        }
    }

    /**
     * Native function to set the brightness of the Ring Light.
     * @param value The brightness value to send via ioctl 0x5005.
     */
    external fun nativeSetBrightness(value: Int)

    fun setBrightness(value: Int) {
        // Fix 4: Fix Ring Light Linux Permissions (Root)
        try {
            Runtime.getRuntime().exec(arrayOf("su", "-c", "chmod 666 $PWM_NODE")).waitFor()
        } catch (e: Exception) {
            Log.e(TAG, "Failed to chmod $PWM_NODE: ${e.message}")
        }

        try {
            nativeSetBrightness(value)
        } catch (e: UnsatisfiedLinkError) {
            Log.e(TAG, "nativeSetBrightness not found: ${e.message}")
        }
    }
}
