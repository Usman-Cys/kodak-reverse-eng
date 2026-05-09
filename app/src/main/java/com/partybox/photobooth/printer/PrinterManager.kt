package com.partybox.photobooth.printer

import android.util.Log
import android.serialport.SerialPort
import java.io.IOException
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

class PrinterManager private constructor(
    private val devicePath: String,
    private val baudRate: Int
) {

    @Volatile private var serialPort: SerialPort? = null
    private val lock = ReentrantLock()

    fun isOpen(): Boolean = serialPort != null

    fun open(): Boolean = lock.withLock {
        if (serialPort != null) return@withLock true
        if (!SerialPort.isNativeLibraryLoaded) {
            Log.e(TAG, "native serial_port library not loaded")
            return@withLock false
        }
        return@withLock try {
            serialPort = SerialPort.newBuilder(devicePath, baudRate).build()
            Log.i(TAG, "printer open: $devicePath @ $baudRate")
            true
        } catch (e: IOException) {
            Log.e(TAG, "open failed [$devicePath]: ${e.message}")
            false
        }
    }

    fun write(data: ByteArray): Boolean = lock.withLock {
        if (data.isEmpty()) return@withLock true
        if (!ensureOpen()) return@withLock false
        return@withLock try {
            val out = serialPort?.outputStream ?: throw IOException("outputStream null")
            out.write(data)
            out.flush()
            true
        } catch (e: IOException) {
            Log.e(TAG, "write failed: ${e.message}")
            closeInternal()
            false
        }
    }

    fun close(): Unit = lock.withLock { closeInternal() }

    private fun ensureOpen(): Boolean = serialPort != null || open()

    private fun closeInternal() {
        try { serialPort?.tryClose() } catch (_: Exception) {}
        serialPort = null
    }

    companion object {
        private const val TAG          = "PrinterManager"
        const val DEFAULT_PATH: String = "/dev/ttyS3"
        const val DEFAULT_BAUD: Int    = 115200

        @Volatile private var instance: PrinterManager? = null

        fun init(devicePath: String = DEFAULT_PATH, baudRate: Int = DEFAULT_BAUD) {
            if (instance == null) {
                synchronized(this) {
                    if (instance == null) {
                        instance = PrinterManager(devicePath, baudRate)
                    }
                }
            }
        }

        fun getInstance(): PrinterManager = instance
            ?: throw IllegalStateException("PrinterManager.init() must be called first")
    }
}
