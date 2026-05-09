package com.partybox.photobooth.mcu

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import android.serialport.SerialPort
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.ThreadLocalRandom
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Transport layer for the MCU serial link.
 *
 * Responsibilities:
 *  - Resolve a working device path from the priority list (with cache).
 *  - Hold a single persistent [SerialPort] across the session.
 *  - Provide one `transact()` entry point that: writes a 64-byte request,
 *    reads a 64-byte response under a deadline, retries on transient
 *    failure, and re-opens the fd on fatal failure.
 *
 * Thread safety:
 *  This class is NOT a thread pool. It holds a lock so that `transact()`
 *  is strictly serialised even if called from multiple threads, but the
 *  higher layer ([McuController]) funnels everything through a single
 *  executor anyway — the lock is belt-and-braces.
 */
internal class McuConnection(
    private val context: Context,
    private val baudRate: Int = DEFAULT_BAUD,
    private val candidatePaths: List<String> = DEFAULT_PATHS,
    private val defaultTimeoutMs: Long = DEFAULT_TIMEOUT_MS
) {

    @Volatile private var serialPort: SerialPort? = null
    @Volatile private var openPath: String? = null

    private val ioLock    = ReentrantLock()
    private val txCounter = AtomicLong(0)
    private val prefs: SharedPreferences by lazy {
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    /** Currently-open device path, or null if not connected. */
    val currentPath: String? get() = openPath

    fun isOpen(): Boolean = serialPort != null

    /**
     * Executes one request → response round-trip with pluggable ACK validation.
     *
     * Flow per attempt: drain rx → write → verify fd → read → extract frame → validate.
     * The port fd is re-opened only on hard I/O errors; a bad response retries
     * without cycling the fd.
     *
     * @param requestPacket          64-byte request (caller builds via [McuProtocol])
     * @param timeoutMs              max ms to wait for the response
     * @param maxAttempts            total tries including the first (default 3)
     * @param allowNoResponseSuccess when true, silence after [MIN_RESPONSE_WINDOW_MS] is
     *                               treated as success (returns [ByteArray(0)]). The window
     *                               floors the effective timeout so we never accept silence
     *                               before the MCU has had a fair chance to reply.
     * @param validator              called only when bytes arrive; return true to accept.
     *                               Not called when [allowNoResponseSuccess] triggers.
     * @return validated response bytes, [ByteArray(0)] on silent-success, or null on failure
     */
    fun transact(
        requestPacket: ByteArray,
        timeoutMs: Long = defaultTimeoutMs,
        maxAttempts: Int = DEFAULT_RETRIES,
        allowNoResponseSuccess: Boolean = false,
        validator: (ByteArray) -> Boolean = { it.isNotEmpty() }
    ): ByteArray? {
        require(requestPacket.size == McuProtocol.PACKET_SIZE) {
            "requestPacket must be ${McuProtocol.PACKET_SIZE} bytes"
        }
        require(maxAttempts in 1..10) { "maxAttempts out of range: $maxAttempts" }
        require(timeoutMs in 1..30_000L) { "timeoutMs out of range: $timeoutMs" }

        val cmd  = cmdTag(requestPacket)
        // Timestamp prefix makes log lines correlatable across system logs without
        // a separate grep on timestamps; counter disambiguates same-ms collisions.
        val txId = "${System.currentTimeMillis()}-${txCounter.incrementAndGet()}"
        // Floor the effective timeout so silence is never accepted before the MCU
        // has had MIN_RESPONSE_WINDOW_MS to respond, even if timeoutMs is shorter.
        val effectiveTimeoutMs = if (allowNoResponseSuccess)
            maxOf(timeoutMs, MIN_RESPONSE_WINDOW_MS) else timeoutMs

        ioLock.withLock {
            var lastError: Throwable? = null
            // Tracks whether out.write() + fd-verify completed successfully.
            // Once true, the MCU may have already acted on the command — do NOT
            // resend on retry when allowNoResponseSuccess=true to prevent duplicate
            // execution (e.g. triggering the physical printer twice).
            var writeCompleted = false
            // Hash of the last non-empty response seen in this transaction.
            // If the MCU returns the same frame twice in a row it is likely replaying
            // a stale buffer; treat it as a failure and drain before retrying.
            var lastResponseHash: Int? = null

            for (attempt in 1..maxAttempts) {
                // Guard: command already dispatched + no ACK required → succeed
                // immediately rather than resend and risk duplicate execution.
                if (writeCompleted && allowNoResponseSuccess) {
                    Log.w(TAG, "tx=$txId cmd=$cmd attempt=$attempt/$maxAttempts " +
                        "port=${openPath ?: "<unknown>"} result=SUCCESS_NO_ACK(no-resend)")
                    return ByteArray(0)
                }

                try {
                    if (!ensureOpen()) {
                        Log.w(TAG, "tx=$txId cmd=$cmd attempt=$attempt/$maxAttempts " +
                            "port=${openPath ?: "<none>"} result=NO_PORT")
                        lastError = IOException("No MCU serial port available")
                        backoff(attempt, maxAttempts)
                        continue
                    }
                    // Read openPath after ensureOpen() — it may have changed if a new
                    // candidate port was just pinned (port cycling after IO error).
                    val portPath = openPath ?: "<unknown>"

                    // Drain stale bytes before sending — partial frames from a
                    // previous retry would corrupt the upcoming response window.
                    drainInput()

                    val port = serialPort!!
                    val out  = port.outputStream ?: throw IOException("outputStream null")
                    val ins  = port.inputStream  ?: throw IOException("inputStream null")

                    out.write(requestPacket)
                    out.flush()
                    // Verify the fd is still live after write. A silently-dropped
                    // write (hw disconnect) surfaces here before we block on read.
                    verifyFdAfterWrite(out)
                    writeCompleted = true   // write confirmed; MCU may have received it

                    val raw      = readResponse(ins, effectiveTimeoutMs)
                    val response = extractFrame(raw, portPath, txId)
                    val rxBytes  = response?.size ?: 0
                    val rawBytes = raw?.size ?: 0

                    if (response == null && allowNoResponseSuccess) {
                        Log.w(TAG, "tx=$txId cmd=$cmd attempt=$attempt/$maxAttempts " +
                            "port=$portPath tx=${requestPacket.size} rx=0 result=SUCCESS_NO_ACK")
                        return ByteArray(0)
                    }

                    // Duplicate-response guard: if the MCU returns the exact same frame
                    // twice in a row it is replaying a stale buffer, not answering our
                    // command. Drain and retry — do not pass to the validator.
                    if (response != null && response.isNotEmpty()) {
                        val hash = response.contentHashCode()
                        if (hash == lastResponseHash) {
                            Log.w(TAG, "tx=$txId cmd=$cmd attempt=$attempt/$maxAttempts " +
                                "port=$portPath rx=$rxBytes result=DUPLICATE_RESPONSE — retrying")
                            lastError = IOException("duplicate response")
                            backoff(attempt, maxAttempts)
                            continue
                        }
                        lastResponseHash = hash
                    }

                    if (response != null && validator(response)) {
                        Log.i(TAG, "tx=$txId cmd=$cmd attempt=$attempt/$maxAttempts " +
                            "port=$portPath tx=${requestPacket.size} rx=$rxBytes result=OK")
                        return response
                    }

                    val reason = when {
                        raw != null && response == null -> "NOISE(raw=$rawBytes)"
                        response == null                -> "TIMEOUT"
                        else                            -> "REJECTED(rx=$rxBytes)"
                    }
                    Log.w(TAG, "tx=$txId cmd=$cmd attempt=$attempt/$maxAttempts " +
                        "port=$portPath tx=${requestPacket.size} rx=$rxBytes result=$reason")
                    lastError = IOException("transact: $reason")
                    backoff(attempt, maxAttempts)

                } catch (e: IOException) {
                    Log.w(TAG, "tx=$txId cmd=$cmd attempt=$attempt/$maxAttempts " +
                        "port=${openPath ?: "<unknown>"} tx=${requestPacket.size} " +
                        "result=IO_ERROR(${e.message})")
                    lastError = e
                    closePortInternal()   // drop fd — ensureOpen() reopens on next attempt
                    backoff(attempt, maxAttempts)
                }
            }
            Log.e(TAG, "tx=$txId cmd=$cmd port=${openPath ?: "<unknown>"} " +
                "exhausted $maxAttempts attempts: ${lastError?.message}")
            return null
        }
    }

    /**
     * Force-closes and discards the cached path. Next [transact] rewalks
     * the candidate list. Call this when the MCU is known to have reset.
     */
    fun reset() {
        ioLock.withLock {
            closePortInternal()
            openPath = null
            prefs.edit().remove(KEY_CACHED_PATH).apply()
        }
    }

    fun close() {
        ioLock.withLock { closePortInternal() }
    }

    // ── Internals ─────────────────────────────────────────────────────────

    /**
     * Opens the serial port if not already open. Priority:
     *   1. In-memory [openPath]
     *   2. Persisted cached path from SharedPreferences
     *   3. Walk [candidatePaths] in order, pinning the first that opens
     */
    private fun ensureOpen(): Boolean {
        if (serialPort != null) return true
        if (!SerialPort.isNativeLibraryLoaded) {
            Log.e(TAG, "native serial_port library not loaded")
            return false
        }

        val ordered = buildTryOrder()
        for (path in ordered) {
            val opened = tryOpen(path)
            if (opened) {
                openPath = path
                prefs.edit().putString(KEY_CACHED_PATH, path).apply()
                Log.i(TAG, "MCU serial open: $path @ $baudRate")
                return true
            }
        }
        Log.e(TAG, "no candidate serial port could be opened")
        return false
    }

    private fun buildTryOrder(): List<String> {
        val cached = prefs.getString(KEY_CACHED_PATH, null)
        if (cached.isNullOrEmpty() || cached !in candidatePaths) return candidatePaths
        if (cached == candidatePaths.first()) return candidatePaths
        // Try cached first, then the rest in their original priority order.
        return listOf(cached) + candidatePaths.filter { it != cached }
    }

    private fun tryOpen(path: String): Boolean {
        val file = File(path)
        if (!file.exists()) return false
        return try {
            serialPort = SerialPort.newBuilder(path, baudRate).build()
            true
        } catch (e: IOException) {
            Log.w(TAG, "open failed for $path: ${e.message}")
            false
        } catch (e: SecurityException) {
            Log.w(TAG, "no permission for $path: ${e.message}")
            false
        }
    }

    private fun closePortInternal() {
        try { serialPort?.tryClose() } catch (_: Exception) {}
        serialPort = null
    }

    /**
     * Sleeps [RETRY_BACKOFF_MS] + a random jitter in [0, RETRY_JITTER_MAX_MS].
     * Jitter prevents thundering-herd retries when multiple commands fail at
     * the same time due to MCU reset. No-op on the last attempt.
     */
    private fun backoff(attempt: Int, maxAttempts: Int) {
        if (attempt >= maxAttempts) return
        val jitter = ThreadLocalRandom.current().nextLong(0L, RETRY_JITTER_MAX_MS + 1)
        try {
            Thread.sleep(RETRY_BACKOFF_MS + jitter)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
    }

    /**
     * Drop any stale bytes in the OS RX buffer before a new request.
     * Prevents a leftover response from a previous retry being mistaken
     * for the reply to the current request.
     */
    private fun drainInput() {
        val ins = serialPort?.inputStream ?: return
        try {
            var available = ins.available()
            val scratch = ByteArray(256)
            while (available > 0) {
                val read = ins.read(scratch, 0, minOf(available, scratch.size))
                if (read <= 0) break
                available = ins.available()
            }
        } catch (_: IOException) {
            // best-effort
        }
    }

    /**
     * Validates the file descriptor after a write. A write to a disconnected
     * UART may succeed silently on Android because the OS buffers the bytes.
     * Checking the fd immediately surfaces the disconnect before we block on
     * a read that will never complete.
     *
     * Uses [FileOutputStream.fd] which calls [FileDescriptor.valid()]. Safe to
     * call with a plain [OutputStream] — the check is skipped if the cast fails.
     */
    private fun verifyFdAfterWrite(out: OutputStream) {
        val fd = try { (out as? FileOutputStream)?.fd } catch (_: IOException) { null }
        if (fd != null && !fd.valid()) {
            throw IOException("fd invalid after write — port may have disconnected")
        }
    }

    /**
     * Scans [response] for the first occurrence of [McuProtocol.HEADER] and returns
     * exactly [McuProtocol.PACKET_SIZE] bytes from that offset (or fewer if the buffer
     * ends before a full frame). Trailing bytes beyond the frame are discarded to prevent
     * garbage from reaching the validator.
     *
     * Rules:
     *  - null                      → null (nothing arrived)
     *  - < 4 bytes                 → pass through unchanged (too short to scan; validator decides)
     *  - header at offset 0, exact size  → return unchanged (zero-copy fast path)
     *  - header at offset 0, oversized   → trim to PACKET_SIZE (drop trailing garbage)
     *  - header at offset N              → copy [N, N+PACKET_SIZE) or [N, end) if partial
     *  - no header found in ≥ 4 bytes    → null (pure noise, nothing to salvage)
     */
    private fun extractFrame(response: ByteArray?, portPath: String, txId: String): ByteArray? {
        if (response == null) return null
        if (response.size < McuProtocol.HEADER.size) return response

        outer@ for (start in 0..response.size - McuProtocol.HEADER.size) {
            for (i in McuProtocol.HEADER.indices) {
                if (response[start + i] != McuProtocol.HEADER[i]) continue@outer
            }
            // Header found — extract exactly PACKET_SIZE bytes to avoid trailing garbage.
            val end = minOf(start + McuProtocol.PACKET_SIZE, response.size)
            if (start > 0 || response.size > McuProtocol.PACKET_SIZE) {
                Log.d(TAG, "tx=$txId port=$portPath extractFrame: " +
                    "offset=$start extracted=${end - start} raw=${response.size}")
            }
            return if (start == 0 && end == response.size) response
                   else response.copyOfRange(start, end)
        }

        Log.w(TAG, "tx=$txId port=$portPath noise: no header in ${response.size} bytes " +
            "[${response.take(4).joinToString { "0x%02X".format(it) }}] — discarding")
        return null
    }

    /** Extracts the 4-byte ASCII command field for structured log lines. */
    private fun cmdTag(packet: ByteArray): String =
        if (packet.size >= McuProtocol.IDX_COMMAND + McuProtocol.CMD_LENGTH)
            String(packet, McuProtocol.IDX_COMMAND, McuProtocol.CMD_LENGTH, Charsets.US_ASCII)
                .trim()
        else "????"

    /**
     * Accumulates bytes from [ins] until [McuProtocol.PACKET_SIZE] bytes arrive
     * or [timeoutMs] elapses — whichever comes first. Returns whatever was
     * collected (1..PACKET_SIZE bytes) as a trimmed array, or null if zero bytes
     * arrived. The caller's validator decides whether the partial payload is
     * acceptable; this layer never rejects a short response by itself.
     *
     * FileInputStream on /dev/tty* has no socket-style read deadline, so we
     * poll [InputStream.available] against a nanoTime deadline.
     */
    private fun readResponse(ins: InputStream, timeoutMs: Long): ByteArray? {
        val buf = ByteArray(McuProtocol.PACKET_SIZE)
        var filled = 0
        val deadline = System.nanoTime() + timeoutMs * 1_000_000L

        while (filled < buf.size) {
            if (System.nanoTime() >= deadline) {
                Log.d(TAG, "read deadline reached ($filled/${buf.size} bytes accumulated)")
                break
            }
            val available = try {
                ins.available()
            } catch (e: IOException) {
                Log.w(TAG, "available() failed at $filled bytes: ${e.message}")
                break
            }
            if (available <= 0) {
                // Short sleep keeps CPU idle between UART byte arrivals.
                // 1 ms once we have data; 2 ms while waiting for first byte.
                try {
                    Thread.sleep(if (filled > 0) 1L else 2L)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    break
                }
                continue
            }
            val toRead = minOf(available, buf.size - filled)
            val n = try {
                ins.read(buf, filled, toRead)
            } catch (e: IOException) {
                Log.w(TAG, "read() failed at $filled bytes: ${e.message}")
                break
            }
            if (n < 0) {
                Log.w(TAG, "inputStream EOF at $filled bytes")
                break
            }
            filled += n
        }

        return if (filled > 0) buf.copyOf(filled) else null
    }

    companion object {
        private const val TAG = "McuConnection"
        private const val PREFS_NAME        = "mcu_connection"
        private const val KEY_CACHED_PATH   = "cached_path"
        private const val DEFAULT_BAUD      = 115200
        private const val DEFAULT_RETRIES   = 3
        const val DEFAULT_TIMEOUT_MS: Long    = 8_000L
        // Minimum listening window before silence is accepted as success.
        // Prevents fire-and-forget commands from returning immediately when the
        // MCU is slow to respond — 300 ms covers typical MCU boot + UART latency.
        private const val MIN_RESPONSE_WINDOW_MS = 300L
        private const val RETRY_BACKOFF_MS        = 150L
        private const val RETRY_JITTER_MAX_MS     = 50L

        /** Priority order — primary first, then fallbacks. */
        val DEFAULT_PATHS: List<String> = listOf(
            "/dev/ttyS3",
            "/dev/ttyS4",
            "/dev/ttyUSB0",
            "/dev/ttyACM0"
        )
    }
}

/** Minimal wrapper so callers don't import OutputStream for a flush. */
@Suppress("unused")
private fun OutputStream.writeAndFlush(data: ByteArray) {
    write(data); flush()
}
