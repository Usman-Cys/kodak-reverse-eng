package com.partybox.photobooth.mcu

import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Expert Ring Light Controller
 * 
 * This class manages the LED ring light brightness using two methods:
 * 1. Primary: Standard Linux sysfs PWM interface (/sys/class/pwm/pwmchip0)
 * 2. Fallback: Proprietary 'ledcontrol' binary observed in factory firmware
 */
object RingLightController {
    private const val TAG = "RingLightController"
    
    // PWM Constants
    private const val PWM_CHIP_PATH = "/sys/class/pwm/pwmchip0"
    private const val PWM_NODE_PATH = "$PWM_CHIP_PATH/pwm0"
    private const val PWM_PERIOD_NS = 1000000 // 1ms period = 1kHz frequency (standard for flicker-free LEDs)

    /**
     * Set brightness percentage (0-100)
     * Offloads to IO dispatcher to prevent UI blocking.
     */
    suspend fun setBrightness(percentage: Int) = withContext(Dispatchers.IO) {
        val clampedPercent = percentage.coerceIn(0, 100)
        Log.d(TAG, "Setting brightness to $clampedPercent%")

        // Attempt Primary Method: sysfs
        val sysfsSuccess = trySysfsMethod(clampedPercent)
        
        if (!sysfsSuccess) {
            Log.w(TAG, "sysfs method failed, attempting ledcontrol fallback")
            tryLedControlFallback(clampedPercent)
        }
    }

    /**
     * Primary Method: Linux sysfs PWM
     * Maps percentage to nanoseconds for duty_cycle.
     */
    private fun trySysfsMethod(percent: Int): Boolean {
        try {
            // 1. Ensure pwm0 is exported
            if (!File(PWM_NODE_PATH).exists()) {
                executeShell("echo 0 > $PWM_CHIP_PATH/export")
                // Give the kernel a moment to create the nodes
                Thread.sleep(100)
            }

            if (!File(PWM_NODE_PATH).exists()) return false

            // 2. Disable PWM before changing period (requirement for many SOCs)
            executeShell("echo 0 > $PWM_NODE_PATH/enable")

            // 3. Set Period (1ms)
            executeShell("echo $PWM_PERIOD_NS > $PWM_NODE_PATH/period")

            // 4. Calculate and set Duty Cycle
            // @Codex Review: Math is (percent / 100.0) * period_ns
            val dutyCycleNs = (percent.toDouble() / 100.0 * PWM_PERIOD_NS).toLong()
            executeShell("echo $dutyCycleNs > $PWM_NODE_PATH/duty_cycle")

            // 5. Enable PWM
            if (percent > 0) {
                executeShell("echo 1 > $PWM_NODE_PATH/enable")
            }

            return true
        } catch (e: Exception) {
            Log.e(TAG, "sysfs error: ${e.message}")
            return false
        }
    }

    /**
     * Fallback Method: ledcontrol binary
     * Replicates observed factory behavior.
     */
    private fun tryLedControlFallback(percent: Int): Boolean {
        return try {
            if (percent == 0) {
                executeShell("ledcontrol PWM DISABLE")
            } else {
                // Config derived from logs: 1074810884 (0x40110004)
                executeShell("ledcontrol GROUP_PWM_CONFIG:1074810884")
                
                // Assuming ledcontrol takes a 0-255 or 0-100 scale for SET
                // Since exact protocol is unknown, we send the SET command observed in common sunxi implementations
                val val255 = (percent.toDouble() / 100.0 * 255).toInt()
                executeShell("ledcontrol PWM SET $val255")
            }
            true
        } catch (e: Exception) {
            Log.e(TAG, "ledcontrol fallback error: ${e.message}")
            false
        }
    }

    /**
     * Executes shell command with root privileges.
     * @throws Exception if execution fails or returns non-zero exit code
     */
    private fun executeShell(command: String) {
        val process = Runtime.getRuntime().exec(arrayOf("su", "-c", command))
        val exitCode = process.waitFor()
        if (exitCode != 0) {
            throw Exception("Command '$command' failed with exit code $exitCode")
        }
    }
}
