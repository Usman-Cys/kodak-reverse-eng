package android.serialport

import android.util.Log
import java.io.File
import java.io.FileDescriptor
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

class SerialPort(device: File, baudrate: Int) {

    private var mFd: FileDescriptor? = null
    private var mFileInputStream: FileInputStream? = null
    private var mFileOutputStream: FileOutputStream? = null

    companion object {
        private const val TAG = "SerialPort"
        var isNativeLibraryLoaded = false
            private set

        init {
            try {
                System.loadLibrary("serial_port")
                isNativeLibraryLoaded = true
            } catch (e: UnsatisfiedLinkError) {
                Log.e(TAG, "Failed to load native library 'serial_port': ${e.message}. " +
                        "Serial port hardware will be unavailable.")
            }
        }

        fun newBuilder(devicePath: String, baudrate: Int): Builder {
            return Builder(devicePath, baudrate)
        }
    }

    external fun close()
    private external fun open(
        path: String, baudrate: Int,
        dataBits: Int, parity: Int,
        stopBits: Int, flags: Int
    ): FileDescriptor?

    init {
        if (!isNativeLibraryLoaded) {
            Log.e(TAG, "Native library not loaded — serial port hardware unavailable.")
            throw IOException("Native serial port library 'serial_port' is not available on this device.")
        }

        // Open the serial port directly via the JNI call.
        // The previous code ran '/system/bin/su' here to chmod the device file when
        // permissions were missing. That crashes on every unrooted device with:
        //   IOException: Cannot run program "/system/bin/su": error=2
        // Root is not needed — on this tablet /dev/ttyS3 is accessible to the app
        // user directly. If it is not accessible, the native open() call below will
        // throw IOException, which the calling layers already handle.
        try {
            mFd = open(device.absolutePath, baudrate, 8, 0, 1, 0)
        } catch (e: UnsatisfiedLinkError) {
            Log.e(TAG, "Native open() not found — possible ABI mismatch: ${e.message}")
            throw IOException("Serial port native open() unavailable: ${e.message}")
        }

        if (mFd != null) {
            mFileInputStream = FileInputStream(mFd)
            mFileOutputStream = FileOutputStream(mFd)
        } else {
            Log.e(TAG, "Serial port open() returned null for ${device.absolutePath}")
            throw IOException("Failed to open serial port: ${device.absolutePath}")
        }
    }

    val inputStream: InputStream? get() = mFileInputStream
    val outputStream: OutputStream? get() = mFileOutputStream

    fun tryClose() {
        try { mFileInputStream?.close() } catch (e: IOException) {}
        try { mFileOutputStream?.close() } catch (e: IOException) {}
        try { close() } catch (e: Exception) {}
    }

    class Builder(private val devicePath: String, private val baudrate: Int) {
        fun build(): SerialPort {
            return SerialPort(File(devicePath), baudrate)
        }
    }
}
