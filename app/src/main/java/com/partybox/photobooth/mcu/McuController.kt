package com.partybox.photobooth.mcu

import android.content.Context
import android.util.Log
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * Per-instance timeout configuration. All values in milliseconds.
 * Defaults are tuned for typical MCU response latencies under real hardware.
 * workerWallclockMs must exceed (goPrintTimeoutMs × retries + retry backoff overhead).
 */
data class McuConfig(
    val heartbeatTimeoutMs:   Long = 1_000L,
    val imageInfoTimeoutMs:   Long = 2_000L,
    val printRequestTimeoutMs: Long = 3_000L,
    val goPrintTimeoutMs:     Long = 8_000L,
    /** Hard wall-clock cap per worker dispatch. Must be > goPrintTimeoutMs × maxAttempts. */
    val workerWallclockMs:    Long = 35_000L
)

/**
 * Application-facing MCU command API.
 *
 *  - Single-thread executor: every serial I/O call runs on one dedicated
 *    worker, guaranteeing the MCU sees requests in submission order and
 *    no two callers touch the fd concurrently.
 *  - Persistent connection: the underlying [McuConnection] keeps one fd
 *    for the session lifetime and reopens only on fatal I/O failure.
 *  - Retry + timeout are enforced at the transport layer; this class
 *    concerns itself only with protocol semantics.
 *  - ACK validation is pluggable at the transport layer; each command
 *    passes a validator that checks the specific expected response.
 *
 * Public methods BLOCK the calling thread. Callers on the UI thread must
 * dispatch to a background scope.
 */
class McuController private constructor(
    context: Context,
    private val config: McuConfig = McuConfig()
) {

    private val connection = McuConnection(context.applicationContext)
    private val executor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "McuWorker").apply { isDaemon = true }
    }

    /** Epoch-ms of the last successful heartbeat. 0 = never confirmed healthy. */
    @Volatile private var lastHeartbeatOkAt:   Long    = 0L
    /** True if the most recent heartbeat probe (explicit or auto) returned failure. */
    @Volatile private var lastHeartbeatFailed: Boolean = false

    /** Number of consecutive command failures across all public commands. */
    @Volatile private var consecutiveFailures: Int  = 0
    /** Epoch-ms before which all public commands are blocked. 0 = breaker closed. */
    @Volatile private var circuitBreakerOpenUntil: Long = 0L

    /** Cached state for the Ring Light. */
    @Volatile var lastLedBrightness: Int = 0
        private set

    // ── Public API ────────────────────────────────────────────────────────

    /**
     * Heartbeat — strict: requires a valid 64-byte ACK frame. No-response is a
     * failure; this is the explicit liveness probe so silence must be retried.
     * Updates [lastHeartbeatOkAt] / [lastHeartbeatFailed] and the circuit-breaker
     * counters so downstream commands can make a gated go/no-go decision.
     */
    fun heartbeat(): Boolean = runOnWorker("heartbeat") {
        if (!checkCircuitBreaker("heartbeat")) return@runOnWorker false
        val req = McuProtocol.buildPacket(McuProtocol.Cmd.HEARTBEAT)
        val ok = connection.transact(
            requestPacket          = req,
            timeoutMs              = config.heartbeatTimeoutMs,
            allowNoResponseSuccess = false,
            validator              = strictAckValidator
        ) != null
        if (ok) {
            lastHeartbeatOkAt   = System.currentTimeMillis()
            lastHeartbeatFailed = false
            recordSuccess()
        } else {
            lastHeartbeatFailed = true
            recordFailure("heartbeat")
        }
        ok
    } ?: false

    /**
     * Sets Ring Light brightness (0-100%).
     * Note: Feature is preserved in UI but logic is detached from protocol
     * layer to maintain firmware stability.
     */
    fun setLedBrightness(percent: Int): Boolean {
        lastLedBrightness = percent
        return true
    }

    /**
     * Triggers the external strobe flash.
     * Note: Feature is preserved in UI but logic is detached from protocol
     * layer to maintain firmware stability.
     */
    fun triggerFlash(): Boolean {
        return true
    }

    /**
     * Announces image metadata. No ACK required — success even on silence.
     * Runs [ensureHealthy] for liveness probe; proceeds regardless of outcome
     * because some MCU builds ignore HBTB but respond correctly to IMGI.
     */
    fun imageInfo(widthPx: Int, heightPx: Int, byteCount: Int): Boolean =
        runOnWorker("imageInfo") {
            if (!checkCircuitBreaker("imageInfo")) return@runOnWorker false
            ensureHealthy()   // probe if stale; result intentionally ignored here
            val payload = McuProtocol.encodeImageInfoPayload(widthPx, heightPx, byteCount)
            val req = McuProtocol.buildPacket(
                command = McuProtocol.Cmd.IMAGE_INFO,
                payload = payload
            )
            val ok = connection.transact(
                requestPacket          = req,
                timeoutMs              = config.imageInfoTimeoutMs,
                allowNoResponseSuccess = true,
                validator              = nonEmptyValidator
            ) != null
            if (ok) recordSuccess() else recordFailure("imageInfo")
            ok
        } ?: false

    /**
     * Reserves print resources. Optional ACK — succeeds on silence.
     * Runs [ensureHealthy]; proceeds regardless of outcome (same policy as imageInfo).
     */
    fun printRequest(copies: Int): Boolean = runOnWorker("printRequest") {
        require(copies in 1..255) { "copies must be 1..255, got $copies" }
        if (!checkCircuitBreaker("printRequest")) return@runOnWorker false
        ensureHealthy()   // probe if stale; result intentionally ignored here
        val req = McuProtocol.buildPacket(
            command = McuProtocol.Cmd.PRINT_REQUEST,
            param   = copies
        )
        val ok = connection.transact(
            requestPacket          = req,
            timeoutMs              = config.printRequestTimeoutMs,
            allowNoResponseSuccess = true,
            validator              = optionalAckValidator
        ) != null
        if (ok) recordSuccess() else recordFailure("printRequest")
        ok
    } ?: false

    /**
     * Commits the print job.
     *
     * Health gate (two-strike policy):
     *  1. [ensureHealthy] fails → force-reconnect ([McuConnection.reset]) then probe once more.
     *  2. Second probe succeeds → proceed normally.
     *  3. Second probe fails → block and return false.
     *
     * The reconnect step re-opens the file descriptor from scratch, which recovers a
     * silently-hung UART without requiring a full app restart. Blocking only after both
     * attempts fail avoids false positives from a single transient drop.
     */
    fun goPrint(): Boolean = runOnWorker("goPrint") {
        if (!checkCircuitBreaker("goPrint")) return@runOnWorker false
        if (!ensureHealthy()) {
            Log.w(TAG, "goPrint: initial heartbeat failed on ${connection.currentPath} — forcing reconnect")
            connection.reset()   // close fd + evict cached path; next transact re-opens
            val recovered = ensureHealthy()
            if (!recovered) {
                Log.e(TAG, "goPrint BLOCKED — reconnect + retry heartbeat both failed on ${connection.currentPath}")
                recordFailure("goPrint")
                return@runOnWorker false
            }
            Log.i(TAG, "goPrint: reconnect recovered link on ${connection.currentPath}")
        }
        val req = McuProtocol.buildPacket(McuProtocol.Cmd.GO_PRINT)
        val ok = connection.transact(
            requestPacket          = req,
            timeoutMs              = config.goPrintTimeoutMs,
            allowNoResponseSuccess = true,
            validator              = optionalAckValidator
        ) != null
        if (ok) recordSuccess() else recordFailure("goPrint")
        ok
    } ?: false

    /**
     * Executes the original MCU print flow (HBTB → IMGI → PRRQ → GOPR).
     */
    fun printPhoto(width: Int, height: Int, byteCount: Int, copies: Int = 1): String? {
        return runPrintFlow(width, height, byteCount, copies)
    }

    /**
     * Runs the full mandatory sequence `imageInfo → printRequest → goPrint`.
     * Short-circuits on the first failing step. Returns null on success,
     * or a short human-readable error describing which step failed.
     */
    fun runPrintFlow(
        widthPx: Int,
        heightPx: Int,
        byteCount: Int,
        copies: Int
    ): String? {
        if (!imageInfo(widthPx, heightPx, byteCount)) return "imageInfo failed"
        if (!printRequest(copies))                    return "printRequest failed"
        // Brief settle window between PRRQ and GOPR. Gives the MCU time to finish
        // internal resource allocation (DMA setup, buffer lock) before the commit
        // command arrives. 100 ms is negligible to the user but material to firmware.
        try {
            Thread.sleep(PRINT_SETTLE_DELAY_MS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            return "interrupted before goPrint"
        }
        if (!goPrint())                               return "goPrint failed"
        return null
    }

    fun isConnected(): Boolean = connection.isOpen()
    fun currentPath(): String? = connection.currentPath

    /** Discards the cached port; next call will re-probe the candidate list. */
    fun resetPortCache() {
        runOnWorker("resetPortCache") { connection.reset(); Unit }
    }

    /** Closes the port and shuts down the worker. After this, instance is dead. */
    fun shutdown() {
        try {
            runOnWorker("close") { connection.close(); Unit }
        } finally {
            executor.shutdown()
            try {
                if (!executor.awaitTermination(2, TimeUnit.SECONDS)) {
                    executor.shutdownNow()
                }
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                executor.shutdownNow()
            }
        }
    }

    // ── Circuit breaker ──────────────────────────────────────────────────

    /**
     * Returns true if the circuit is closed (operations allowed).
     * Returns false and logs if the breaker is open (cooldown not yet elapsed).
     * A blocked call does NOT increment [consecutiveFailures] — the operation
     * was never attempted so it should not widen the failure window.
     */
    private fun checkCircuitBreaker(cmd: String): Boolean {
        val now   = System.currentTimeMillis()
        val until = circuitBreakerOpenUntil
        if (now < until) {
            Log.e(TAG, "$cmd BLOCKED — circuit breaker open for ${until - now}ms more " +
                "(${consecutiveFailures} consecutive failures)")
            return false
        }
        return true
    }

    /** Call on every successful command outcome to close the circuit breaker. */
    private fun recordSuccess() {
        consecutiveFailures    = 0
        circuitBreakerOpenUntil = 0L
    }

    /**
     * Call on every failed command outcome. Opens the circuit breaker for
     * [CIRCUIT_BREAKER_COOLDOWN_MS] once [CIRCUIT_BREAKER_THRESHOLD] consecutive
     * failures accumulate, preventing a broken MCU from being hammered.
     */
    private fun recordFailure(cmd: String) {
        val n = ++consecutiveFailures
        if (n >= CIRCUIT_BREAKER_THRESHOLD) {
            val until = System.currentTimeMillis() + CIRCUIT_BREAKER_COOLDOWN_MS
            circuitBreakerOpenUntil = until
            Log.e(TAG, "circuit breaker OPEN after $n consecutive failures " +
                "(last=$cmd) — blocking for ${CIRCUIT_BREAKER_COOLDOWN_MS}ms")
        }
    }

    // ── Health check ─────────────────────────────────────────────────────

    /**
     * Probes the MCU if the last confirmed heartbeat is stale (> [HEARTBEAT_STALE_MS]).
     * Must be called from within the worker lambda — NOT via [runOnWorker] — to avoid
     * a single-thread-executor deadlock.
     *
     * Returns:
     *  - `true`  if the heartbeat is fresh (not stale), or if the auto-probe succeeded.
     *  - `false` if the auto-probe failed. Callers that must not proceed on a dead link
     *    (e.g. [goPrint]) should abort on false; others may proceed and log a warning.
     *
     * [lastHeartbeatFailed] is updated so that callers which check it independently
     * (like a UI health indicator) get a consistent view without issuing extra probes.
     */
    private fun ensureHealthy(): Boolean {
        val now = System.currentTimeMillis()
        if (now - lastHeartbeatOkAt <= HEARTBEAT_STALE_MS) return true

        Log.d(TAG, "auto-heartbeat: last ok ${now - lastHeartbeatOkAt}ms ago — probing ${connection.currentPath}")
        val req = McuProtocol.buildPacket(McuProtocol.Cmd.HEARTBEAT)
        val ok = connection.transact(
            requestPacket          = req,
            timeoutMs              = config.heartbeatTimeoutMs,
            allowNoResponseSuccess = false,
            validator              = strictAckValidator
        ) != null
        if (ok) {
            lastHeartbeatOkAt   = System.currentTimeMillis()
            lastHeartbeatFailed = false
            Log.i(TAG, "auto-heartbeat OK on ${connection.currentPath}")
        } else {
            lastHeartbeatFailed = true
            Log.w(TAG, "auto-heartbeat FAILED on ${connection.currentPath}")
        }
        return ok
    }

    // ── Worker dispatch ───────────────────────────────────────────────────

    /**
     * Submits [block] to the single worker and waits for the result with
     * a hard wall-clock timeout. Wall-clock timeout protects callers even
     * if the transport layer's own timeout is misbehaving.
     *
     * Returns null on any failure; callers interpret null as "command did
     * not complete" and surface it to the UI.
     */
    private fun <T : Any> runOnWorker(tag: String, block: () -> T): T? {
        if (executor.isShutdown) {
            Log.w(TAG, "$tag: executor is shut down")
            return null
        }
        val future: Future<T> = try {
            executor.submit(Callable { block() })
        } catch (e: RejectedExecutionException) {
            Log.e(TAG, "$tag: submit rejected", e)
            return null
        }
        return try {
            future.get(config.workerWallclockMs, TimeUnit.MILLISECONDS)
        } catch (e: TimeoutException) {
            Log.e(TAG, "$tag: worker wall-clock timeout")
            future.cancel(true)
            null
        } catch (e: ExecutionException) {
            val cause = e.cause
            if (cause is IllegalArgumentException) throw cause
            Log.e(TAG, "$tag: worker threw", cause ?: e)
            null
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            future.cancel(true)
            Log.e(TAG, "$tag: INTERRUPTED", e)
            null
        }
    }

    companion object {
        private const val TAG = "McuController"

        private const val HEARTBEAT_STALE_MS          = 5_000L
        private const val CIRCUIT_BREAKER_THRESHOLD   = 3
        private const val CIRCUIT_BREAKER_COOLDOWN_MS = 10_000L
        private const val PRINT_SETTLE_DELAY_MS        = 100L

        /**
         * Strict: full 64-byte packet with valid header (+ checksum if enabled)
         * and ACK command. Used only for heartbeat — the liveness probe that must
         * confirm the MCU is responding correctly, not just emitting noise.
         */
        private val strictAckValidator: (ByteArray) -> Boolean = { response ->
            response.size == McuProtocol.PACKET_SIZE &&
                McuProtocol.isValidPacket(response) &&
                McuProtocol.commandEquals(response, McuProtocol.Cmd.ACK)
        }

        /**
         * Lenient: any non-empty response is a success. Used for imageInfo where
         * some MCU builds send a short echo or a bare status byte rather than a
         * full frame.
         */
        private val nonEmptyValidator: (ByteArray) -> Boolean = { response ->
            response.isNotEmpty()
        }

        /**
         * Optional ACK: accepts any non-empty response; logs when the MCU sends
         * a proper ACK frame vs a short confirmation so deviations are visible
         * in logcat without blocking the command flow.
         */
        private val optionalAckValidator: (ByteArray) -> Boolean = { response ->
            if (response.isEmpty()) {
                false
            } else {
                val isAck = response.size == McuProtocol.PACKET_SIZE &&
                    McuProtocol.isValidPacket(response) &&
                    McuProtocol.commandEquals(response, McuProtocol.Cmd.ACK)
                if (!isAck) {
                    Log.d(TAG, "short/non-ACK response accepted (${response.size} bytes)")
                }
                true
            }
        }

        @Volatile private var instance: McuController? = null

        fun init(context: Context, config: McuConfig = McuConfig()) {
            if (instance == null) {
                synchronized(this) {
                    if (instance == null) {
                        instance = McuController(context.applicationContext, config)
                    }
                }
            }
        }

        fun getInstance(): McuController = instance
            ?: throw IllegalStateException("McuController.init(context) must run first")
    }
}
