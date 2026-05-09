package com.partybox.photobooth.frames

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.util.Log
import com.google.firebase.storage.FirebaseStorage
import com.google.firebase.storage.ListResult
import com.google.firebase.storage.StorageReference
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.File

object FrameManager {

    private const val TAG = "FrameManager"

    /**
     * Sub-directory inside getExternalFilesDir(null).
     * Full path: /sdcard/Android/data/com.partybox.photobooth/files/PhotoboothFrames/
     * No storage permissions required -- the app owns this directory.
     */
    private const val FRAMES_SUBDIR = "PhotoboothFrames"

    /** Root folder in Firebase Storage. All frame PNGs live directly inside this folder. */
    private const val FIREBASE_FRAMES_PATH = "frames"

    data class Frame(
        val id: String,
        val name: String,
        val category: String,
        val filePath: String
    )
    // -------------------------------------------------------------------------
    // Directory helpers
    // -------------------------------------------------------------------------

    private fun getFramesDir(context: Context): File? {
        val external = context.getExternalFilesDir(null) ?: return null
        val dir = File(external, FRAMES_SUBDIR)
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    // -------------------------------------------------------------------------
    // Firebase recursive list
    // -------------------------------------------------------------------------

    /**
     * Recursively calls listAll() on [ref] and returns every StorageReference
     * leaf (file) found under it, including items inside sub-folder prefixes.
     * Returns an empty list (never throws) if any listAll() call fails.
     */
    private suspend fun listAllRecursive(ref: StorageReference): List<StorageReference> {
        val result = mutableListOf<StorageReference>()

        val listResult = suspendCancellableCoroutine<ListResult?> { cont ->
            ref.listAll()
                .addOnSuccessListener { lr -> cont.resumeWith(Result.success(lr)) }
                .addOnFailureListener { e ->
                    Log.e(TAG, "listAll() failed for " + ref.path + ": " + e.message)
                    cont.resumeWith(Result.success(null))
                }
        } ?: return result

        result.addAll(listResult.items)

        for (prefix in listResult.prefixes) {
            result.addAll(listAllRecursive(prefix))
        }

        return result
    }
    // -------------------------------------------------------------------------
    // Progressive sync Flow
    // -------------------------------------------------------------------------

    /**
     * Lists every PNG under [FIREBASE_FRAMES_PATH] in Firebase Storage and
     * downloads any that are not already present locally.
     *
     * - Already-cached files are emitted immediately (no network hit).
     * - New files are emitted the instant they finish writing to disk.
     * - Runs entirely on [Dispatchers.IO] -- collect on Main to touch the UI.
     * - If the coroutine is cancelled the in-flight Firebase download is cancelled too.
     */
    fun syncFrames(context: Context): Flow<File> = flow {
        val framesDir = getFramesDir(context) ?: run {
            Log.e(TAG, "External storage unavailable -- cannot sync frames.")
            return@flow
        }

        val rootRef = FirebaseStorage.getInstance().reference.child(FIREBASE_FRAMES_PATH)
        val allItems = listAllRecursive(rootRef)

        if (allItems.isEmpty()) {
            Log.w(TAG, "No items found under frames/ in Firebase Storage.")
            return@flow
        }

        Log.d(TAG, "Found " + allItems.size.toString() + " frame(s) to sync.")

        for (item in allItems) {
            // Strip "/frames/" prefix to get path relative to PhotoboothFrames/.
            val relativePath = item.path.removePrefix("/" + FIREBASE_FRAMES_PATH + "/")
            if (relativePath.isBlank() || !relativePath.lowercase().endsWith(".png")) continue

            val localFile = File(framesDir, relativePath)

            if (localFile.exists()) {
                // Already downloaded in a previous session -- emit immediately.
                emit(localFile)
                continue
            }

            // Ensure the category sub-folder exists (e.g. PhotoboothFrames/Birthday/).
            localFile.parentFile?.mkdirs()

            val downloaded = suspendCancellableCoroutine<Boolean> { cont ->
                val task = item.getFile(localFile)
                task.addOnSuccessListener {
                    cont.resumeWith(Result.success(true))
                }
                task.addOnFailureListener { e ->
                    Log.e(TAG, "Download failed for " + item.path + ": " + e.message)
                    localFile.delete() // Remove any partial write.
                    cont.resumeWith(Result.success(false))
                }
                cont.invokeOnCancellation { task.cancel() }
            }

            if (downloaded) {
                Log.d(TAG, "Downloaded: " + localFile.absolutePath)
                emit(localFile)
            }
        }

        Log.d(TAG, "Frame sync complete.")
    }.flowOn(Dispatchers.IO)

    // -------------------------------------------------------------------------
    // File -> Frame conversion
    // -------------------------------------------------------------------------

    /**
     * Converts a local PNG [file] (inside the PhotoboothFrames directory) into a
     * [Frame] object. Category is the immediate parent folder name, or "General"
     * for files sitting directly in the PhotoboothFrames root.
     */
    fun fileToFrame(context: Context, file: File): Frame {
        val external = context.getExternalFilesDir(null)
        val framesDir = if (external != null) File(external, FRAMES_SUBDIR) else null

        val parent = file.parentFile
        val category = if (parent != null && framesDir != null &&
            parent.canonicalPath != framesDir.canonicalPath
        ) {
            parent.name
        } else {
            "General"
        }

        val id = if (category == "General") file.nameWithoutExtension
                 else category + "/" + file.nameWithoutExtension

        return Frame(
            id = id,
            name = file.nameWithoutExtension,
            category = category,
            filePath = file.absolutePath
        )
    }
    // -------------------------------------------------------------------------
    // Frame scanning (local directory only)
    // -------------------------------------------------------------------------

    /**
     * Scans the local PhotoboothFrames directory and returns all unique PNG frames.
     * Sub-folder frames take priority over root-level files with the same filename.
     * Safe to call on any thread; performs only file-system reads.
     */
    fun getAvailableFrames(context: Context): List<Frame> {
        val external = context.getExternalFilesDir(null) ?: run {
            Log.e(TAG, "External storage unavailable -- cannot load frames.")
            return emptyList()
        }

        val framesDir = File(external, FRAMES_SUBDIR)

        if (!framesDir.exists()) {
            framesDir.mkdirs()
            Log.i(TAG, "Created frames directory: " + framesDir.absolutePath)
            return emptyList()
        }

        if (!framesDir.isDirectory) {
            Log.e(TAG, "Frames path is not a directory: " + framesDir.absolutePath)
            return emptyList()
        }

        val seen = linkedMapOf<String, Frame>()

        val topEntries = framesDir.listFiles() ?: run {
            Log.w(TAG, "listFiles() returned null for " + framesDir.absolutePath)
            return emptyList()
        }

        // Pass 1: sub-folder frames (each sub-folder is a category).
        for (entry in topEntries.sortedBy { it.name }) {
            if (!entry.isDirectory) continue
            val subFiles = entry.listFiles() ?: continue
            for (file in subFiles.sortedBy { it.name }) {
                if (!file.isFile || file.extension.lowercase() != "png") continue
                val key = file.name.lowercase()
                if (!seen.containsKey(key)) {
                    seen[key] = Frame(
                        id = entry.name + "/" + file.nameWithoutExtension,
                        name = file.nameWithoutExtension,
                        category = entry.name,
                        filePath = file.absolutePath
                    )
                }
            }
        }

        // Pass 2: root-level PNGs -- only if not covered by a sub-folder entry.
        for (file in topEntries.sortedBy { it.name }) {
            if (!file.isFile || file.extension.lowercase() != "png") continue
            val key = file.name.lowercase()
            if (!seen.containsKey(key)) {
                seen[key] = Frame(
                    id = file.nameWithoutExtension,
                    name = file.nameWithoutExtension,
                    category = "General",
                    filePath = file.absolutePath
                )
            }
        }

        val frames = seen.values.toList()
        Log.d(TAG, "Loaded " + frames.size.toString() + " unique frame(s) from " + framesDir.absolutePath)
        return frames
    }

    // -------------------------------------------------------------------------
    // Overlay compositing
    // -------------------------------------------------------------------------

    /**
     * Draws [frame] over [photoBitmap] at the photo exact pixel dimensions.
     * Returns a new composited bitmap. [photoBitmap] is not recycled.
     */
    fun applyFrameToPhoto(context: Context, photoBitmap: Bitmap, frame: Frame): Bitmap {
        val frameBitmap = BitmapFactory.decodeFile(frame.filePath)
        if (frameBitmap == null) {
            Log.e(TAG, "Could not decode frame: " + frame.filePath)
            return photoBitmap
        }

        val result = photoBitmap.copy(Bitmap.Config.ARGB_8888, true)
        val canvas = Canvas(result)

        val scaledFrame = Bitmap.createScaledBitmap(
            frameBitmap, result.width, result.height, true
        )
        canvas.drawBitmap(scaledFrame, 0f, 0f, null)

        scaledFrame.recycle()
        frameBitmap.recycle()
        return result
    }
}
