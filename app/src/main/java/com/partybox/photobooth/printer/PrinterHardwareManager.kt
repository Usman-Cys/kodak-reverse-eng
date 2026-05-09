package com.partybox.photobooth.printer

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import android.serialport.SerialPort
import java.io.IOException

/**
 * Requirement 3: UART Print Spoofer
 * Controls the printer via serial port at /dev/ttyS3 (115200 baud).
 * Every command is exactly 64 bytes with a specific header and padding.
 */
object PrinterHardwareManager {
    private const val DEVICE_PATH = "/dev/ttyS3"
    private const val BAUD_RATE = 115200
    private const val COMMAND_SIZE = 64

    private var serialPort: SerialPort? = null

    /**
     * Opens the serial port if not already open.
     */
    private fun ensurePortOpen(): Boolean {
        if (serialPort != null) return true
        
        // Fix 3: Fix Printer Linux Permissions (Root)
        try {
            Runtime.getRuntime().exec(arrayOf("su", "-c", "chmod 666 $DEVICE_PATH")).waitFor()
        } catch (e: Exception) {
            e.printStackTrace()
        }

        return try {
            serialPort = SerialPort.newBuilder(DEVICE_PATH, BAUD_RATE).build()
            true
        } catch (e: IOException) {
            e.printStackTrace()
            false
        }
    }

    /**
     * Sends the required sequence for printing an image.
     * 1. Print Request Command
     * 2. Image Info Command (with filename)
     * 3. Go Print Command
     * Uses Coroutines to avoid blocking the main thread.
     */
    suspend fun triggerPrint(filename: String, copies: Int = 1) = withContext(Dispatchers.IO) {
        if (!ensurePortOpen()) return@withContext

        try {
            val outputStream = serialPort?.outputStream ?: return@withContext

            // 1. Print Request Command: [0, 1, 2, 0]. Byte 8 = copies.
            val requestCmd = createCommand(byteArrayOf(0, 1, 2, 0))
            requestCmd[8] = copies.toByte()
            outputStream.write(requestCmd)
            outputStream.flush()

            // 2. Image Info Command: [0, 1, 2, 1]. Bytes 8-15 = first 8 ASCII bytes of filename.
            val infoCmd = createCommand(byteArrayOf(0, 1, 2, 1))
            val filenameBytes = filename.toByteArray(Charsets.US_ASCII)
            for (i in 0 until minOf(8, filenameBytes.size)) {
                infoCmd[8 + i] = filenameBytes[i]
            }
            outputStream.write(infoCmd)
            outputStream.flush()

            // 3. Go Print Command: [0, 1, 2, 2].
            val goCmd = createCommand(byteArrayOf(0, 1, 2, 2))
            outputStream.write(goCmd)
            outputStream.flush()

        } catch (e: IOException) {
            e.printStackTrace()
            // Close port on error so it can be re-opened fresh next time
            closePort()
        }
    }

    /**
     * Helper to create a 64-byte command frame.
     * Bytes 0-3: Header [27, 42, 67, 65]
     * Bytes 4-7: Command bytes
     * Bytes 16-63: Padding 0x00
     */
    private fun createCommand(cmdBytes: ByteArray): ByteArray {
        val packet = ByteArray(COMMAND_SIZE)
        
        // Header magic: [27, 42, 67, 65]
        packet[0] = 27
        packet[1] = 42
        packet[2] = 67
        packet[3] = 65
        
        // Specific command bytes (at index 4)
        for (i in 0 until minOf(4, cmdBytes.size)) {
            packet[4 + i] = cmdBytes[i]
        }
        
        // Bytes 16-63 are 0x00 by default in Kotlin
        
        return packet
    }

    /**
     * Closes the serial port.
     */
    fun closePort() {
        serialPort?.tryClose()
        serialPort = null
    }
}
