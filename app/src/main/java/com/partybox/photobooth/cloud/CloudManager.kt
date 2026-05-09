package com.partybox.photobooth.cloud

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.widget.Toast
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.storage.FirebaseStorage
import com.google.firebase.storage.StorageException
import com.google.firebase.storage.StorageReference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentLinkedQueue

/**
 * Uploads photos to Firebase Storage and returns the raw Firebase download URL.
 *
 * Design decisions:
 * - NO FirebaseAuth sign-in wait. Storage rules are public (allow read, write: if true).
 *   Adding an auth wait before upload caused delays and failures when the token
 *   refresh hit a network error first.
 * - NO App Check tokens. App Check is unenforced in this project.
 * - Retries up to MAX_RETRIES times for recoverable network errors (SSL_connect,
 *   errno=113 EHOSTUNREACH, timeouts). Non-retryable errors (403, 404, 413) fail fast.
 * - The raw Firebase download URL (firebasestorage.googleapis.com/…?token=…) is
 *   returned directly to the QR code generator — no domain substitution.
 *
 * ── Resilient upload queue ────────────────────────────────────────────────────
 * Photos that fail all MAX_RETRIES attempts are enqueued via [enqueueFailedUpload].
 * [startRetryWorker] launches a background coroutine that drains the queue every
 * [RETRY_WORKER_INTERVAL_MS]. Operator is warned via Toast if the queue depth
 * exceeds [QUEUE_WARN_THRESHOLD] — the camera UI is never blocked.
 */
class CloudManager private constructor() {

    private data class UploadJob(val photoUri: Uri, val eventName: String)

    companion object {
        private const val TAG = "FirebaseUpload"

        /** How many times to attempt an upload before giving up. */
        private const val MAX_RETRIES = 3

        /**
         * Base delay before each retry. Multiplied by the attempt number so the
         * waits are 2 s → 4 s → 6 s. This gives the tablet's WiFi time to
         * stabilise after a brief dropout.
         */
        private const val RETRY_BASE_DELAY_MS = 2_000L

        /** How often the background retry worker checks the queue (30 seconds). */
        private const val RETRY_WORKER_INTERVAL_MS = 30_000L

        /** Show a warning Toast once the queue reaches this depth. */
        private const val QUEUE_WARN_THRESHOLD = 3

        @Volatile
        private var instance: CloudManager? = null

        fun getInstance(): CloudManager {
            return instance ?: synchronized(this) {
                instance ?: CloudManager().also { instance = it }
            }
        }
    }

    // Direct Storage reference — no auth, no App Check, no anonymous sign-in.
    private val storageRef: StorageReference = FirebaseStorage.getInstance().reference

    // Used only to schedule retries on the main thread after a delay.
    private val mainHandler = Handler(Looper.getMainLooper())

    // ── Resilient upload queue ────────────────────────────────────────────────

    private val failedUploadQueue = ConcurrentLinkedQueue<UploadJob>()
    private val retryScope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    // ---------------------------------------------------------------------------
    // Public API
    // ---------------------------------------------------------------------------

    /**
     * Adds a failed upload to the in-memory retry queue.
     * Called from [com.partybox.photobooth.PhotoPreviewActivity] when all
     * immediate attempts have been exhausted.
     */
    fun enqueueFailedUpload(photoUri: Uri, eventName: String) {
        failedUploadQueue.add(UploadJob(photoUri, eventName))
        Log.w(TAG, "Queued failed upload — queue depth now ${failedUploadQueue.size} | URI: $photoUri")
    }

    fun getPendingUploadCount(): Int = failedUploadQueue.size

    /**
     * Starts a background coroutine that polls [failedUploadQueue] every
     * [RETRY_WORKER_INTERVAL_MS]. Call once from [Application.onCreate].
     *
     * Each drain cycle pulls one job at a time and retries it. If the retry
     * succeeds the job is discarded; on failure it is re-added to the tail of
     * the queue so later jobs get a chance. An operator Toast fires on the main
     * thread if the queue depth reaches [QUEUE_WARN_THRESHOLD].
     */
    fun startRetryWorker(context: Context) {
        val appCtx = context.applicationContext
        retryScope.launch {
            Log.d(TAG, "Upload retry worker started (interval ${RETRY_WORKER_INTERVAL_MS}ms).")
            while (isActive) {
                delay(RETRY_WORKER_INTERVAL_MS)
                drainUploadQueue(appCtx)
            }
        }
        Log.d(TAG, "Upload retry worker scheduled.")
    }

    // Drains the queue one job at a time on the IO thread.
    // Uses a simple flag to avoid requeuing a job we just retried this cycle.
    private suspend fun drainUploadQueue(context: Context) {
        val depth = failedUploadQueue.size
        if (depth == 0) return

        Log.w(TAG, "Retry worker — draining $depth pending upload(s).")

        // Warn the operator if backlog is growing.
        if (depth >= QUEUE_WARN_THRESHOLD) {
            mainHandler.post {
                Toast.makeText(
                    context,
                    "$depth photos queued for upload — check WiFi connection!",
                    Toast.LENGTH_LONG
                ).show()
            }
        }

        // Process up to `depth` jobs this cycle so newly-added failures
        // are not retried until the next interval.
        repeat(depth) {
            val job = failedUploadQueue.poll() ?: return
            Log.d(TAG, "Retrying queued upload — URI: ${job.photoUri} | Event: ${job.eventName}")
            retryJobSync(job)
        }
    }

    /**
     * Retries [job] synchronously inside the coroutine. On failure, re-enqueues
     * to the tail of the queue so the next cycle can try again.
     */
    private fun retryJobSync(job: UploadJob) {
        // Use a simple CountDownLatch-style approach: uploadPhoto is callback-based,
        // so we bridge it to coroutine land via a boolean result captured in the lambda.
        var succeeded = false
        val latch = java.util.concurrent.CountDownLatch(1)

        uploadPhoto(
            context      = null,   // not needed — no anonymous sign-in path uses context
            photoUri     = job.photoUri,
            eventName    = job.eventName,
            onProgress   = {},     // silent retry — no UI feedback
            onResult     = { ok, _ ->
                succeeded = ok
                latch.countDown()
            }
        )

        try {
            latch.await(60, java.util.concurrent.TimeUnit.SECONDS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }

        if (!succeeded) {
            Log.w(TAG, "Queued retry failed — re-enqueuing URI: ${job.photoUri}")
            failedUploadQueue.add(job)
        } else {
            Log.d(TAG, "Queued retry succeeded — URI: ${job.photoUri}")
        }
    }

    fun uploadPhoto(
        context: Context?,
        photoUri: Uri,
        eventName: String,
        onProgress: (Int) -> Unit,
        onResult: (Boolean, String) -> Unit
    ) {
        Log.d(TAG, "uploadPhoto() called — URI: $photoUri | Event: $eventName")

        // Firebase Storage SDK internally requests an auth token even when rules allow
        // public writes. Without a signed-in user this produces FirebaseNoSignedInUserException
        // which blocks the upload. Anonymous sign-in costs nothing and satisfies the SDK.
        val auth = FirebaseAuth.getInstance()
        if (auth.currentUser != null) {
            uploadWithRetry(photoUri, eventName, onProgress, onResult, attempt = 1)
        } else {
            auth.signInAnonymously()
                .addOnSuccessListener {
                    Log.d(TAG, "Anonymous sign-in succeeded (uid=${it.user?.uid})")
                    uploadWithRetry(photoUri, eventName, onProgress, onResult, attempt = 1)
                }
                .addOnFailureListener { e ->
                    Log.w(TAG, "Anonymous sign-in failed — attempting upload anyway: ${e.message}")
                    // Upload may still succeed if Storage rules do not require auth.
                    uploadWithRetry(photoUri, eventName, onProgress, onResult, attempt = 1)
                }
        }
    }

    // ---------------------------------------------------------------------------
    // Internal retry loop
    // ---------------------------------------------------------------------------

    private fun uploadWithRetry(
        photoUri: Uri,
        eventName: String,
        onProgress: (Int) -> Unit,
        onResult: (Boolean, String) -> Unit,
        attempt: Int
    ) {
        if (attempt > 1) {
            Log.w(TAG, "──── Retry attempt $attempt / $MAX_RETRIES ────")
        }

        onProgress(if (attempt == 1) 10 else 5)

        // Each attempt uses a fresh unique filename so partial uploads from
        // previous attempts do not collide in Storage.
        val fileName = "PartyBox_${System.currentTimeMillis()}.jpg"
        val photoRef: StorageReference = storageRef
            .child("events")
            .child(eventName)
            .child(fileName)

        Log.d(TAG, "Attempt $attempt — path: ${photoRef.path}")
        onProgress(20)

        try {
            val uploadTask = photoRef.putFile(photoUri)

            uploadTask.addOnProgressListener { snapshot ->
                val pct = (100.0 * snapshot.bytesTransferred / snapshot.totalByteCount)
                    .toInt()
                    .coerceIn(20, 90)
                Log.d(TAG, "Progress: $pct% (${snapshot.bytesTransferred}/${snapshot.totalByteCount} bytes)")
                onProgress(pct)
            }

            uploadTask.addOnSuccessListener {
                onProgress(95)
                Log.d(TAG, "File uploaded. Fetching raw Firebase download URL…")

                // Fetch the URL directly from the StorageReference of the file
                // that was just uploaded. This is the real Firebase URL with
                // token — no hardcoded domain, no URL manipulation.
                photoRef.downloadUrl
                    .addOnSuccessListener { downloadUri ->
                        val rawUrl = downloadUri.toString()
                        Log.d(TAG, "Raw Firebase download URL: $rawUrl")
                        onProgress(100)
                        onResult(true, rawUrl)
                    }
                    .addOnFailureListener { exception ->
                        val storageEx = exception as? StorageException
                        Log.e(TAG, "Upload succeeded but download URL fetch failed", exception)
                        logDiagnosis(storageEx)
                        onResult(false, "Upload succeeded but URL fetch failed: ${exception.message}")
                    }
            }

            uploadTask.addOnFailureListener { exception ->
                val storageEx = exception as? StorageException
                Log.e(TAG, "Upload attempt $attempt FAILED — ${exception.message}")
                Log.e(TAG, "Error code: ${storageEx?.errorCode} | HTTP: ${storageEx?.httpResultCode}")
                logDiagnosis(storageEx)

                if (attempt < MAX_RETRIES && isRetryable(storageEx)) {
                    // Exponential-style backoff: 2 s, 4 s, 6 s
                    val delayMs = RETRY_BASE_DELAY_MS * attempt
                    Log.w(TAG, "Retryable error — waiting ${delayMs}ms then retrying…")
                    onProgress(0)
                    mainHandler.postDelayed({
                        uploadWithRetry(photoUri, eventName, onProgress, onResult, attempt + 1)
                    }, delayMs)
                } else {
                    val msg = if (attempt >= MAX_RETRIES)
                        "Upload failed after $MAX_RETRIES attempts: ${exception.message}"
                    else
                        "Upload failed (non-retryable error): ${exception.message}"
                    Log.e(TAG, msg)
                    onResult(false, msg)
                }
            }

            uploadTask.addOnCanceledListener {
                Log.w(TAG, "Upload task was canceled by the system.")
                onResult(false, "Upload was canceled.")
            }

        } catch (e: Exception) {
            Log.e(TAG, "Upload crashed before task started (bad URI or SDK init failure): ", e)
            onResult(false, "Upload error: ${e.message}")
        }
    }

    // ---------------------------------------------------------------------------
    // Helpers
    // ---------------------------------------------------------------------------

    /**
     * Returns true for errors where retrying the same upload might succeed.
     *
     * Retryable:
     *   ERROR_RETRY_LIMIT_EXCEEDED — Firebase's own SDK hit its retry limit; we reset.
     *   httpResultCode <= 0        — no HTTP response at all (SSL failure, errno=113
     *                                EHOSTUNREACH, connection timeout on unstable WiFi).
     *   HTTP 408 / 429 / 5xx — server-side timeouts or rate limiting.
     *   No HTTP response (code ≤ 0) — network was unreachable entirely.
     *
     * Not retryable (fail fast — retrying won't help):
     *   HTTP 401 / 403 — auth or rules issue.
     *   HTTP 404 — bucket or path not found (config problem).
     *   HTTP 413 — file too large.
     */
    private fun isRetryable(ex: StorageException?): Boolean {
        if (ex == null) return true
        // ERROR_RETRY_LIMIT_EXCEEDED is the only reliable StorageException error-code
        // constant for network failures. All other network errors (SSL, EHOSTUNREACH,
        // timeout) come through as httpResultCode <= 0 with no dedicated constant.
        if (ex.errorCode == StorageException.ERROR_RETRY_LIMIT_EXCEEDED) return true
        return when (val http = ex.httpResultCode) {
            408, 429, 500, 502, 503, 504 -> true   // server-side / timeout
            401, 403, 404, 413          -> false   // config / auth — retrying won't help
            else                        -> http <= 0  // no HTTP response = network unreachable
        }
    }

    private fun logDiagnosis(ex: StorageException?) {
        val msg = when (ex?.httpResultCode) {
            403  -> "HTTP 403 FORBIDDEN — Firebase Security Rules are blocking the upload. " +
                    "Open Firebase Console → Storage → Rules and ensure they allow public writes."
            401  -> "HTTP 401 UNAUTHORIZED — Auth token rejected (rules require auth but none provided)."
            404  -> "HTTP 404 NOT FOUND — Bucket not found. Verify google-services.json matches your project."
            413  -> "HTTP 413 PAYLOAD TOO LARGE — Photo exceeds Firebase Storage upload size limit."
            null, 0, -1 ->
                    "NO HTTP RESPONSE — Network unreachable. Possible causes: " +
                    "(1) tablet date/time is wrong → SSL certificate validation fails, " +
                    "(2) WiFi just reconnected → wait 2–3 s and retry, " +
                    "(3) Firebase Storage endpoint blocked by network firewall."
            else -> "HTTP ${ex?.httpResultCode} — Unexpected. Check Firebase console for details."
        }
        Log.e(TAG, "DIAGNOSIS: $msg")
    }
}
