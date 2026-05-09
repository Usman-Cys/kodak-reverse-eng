package com.partybox.photobooth

import android.content.ContentValues
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.os.Bundle
import android.provider.MediaStore
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.partybox.photobooth.frames.FrameManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Post-capture frame selection screen.
 *
 * Called from CameraActivity after a photo is taken. Receives the captured photo
 * as a temp cache file path via [EXTRA_PHOTO_TEMP_PATH].
 *
 * On launch, local frames are shown immediately. Simultaneously, FrameManager.syncFrames()
 * runs in the background and each newly downloaded frame is inserted into the RecyclerView
 * the instant it arrives -- buttons are never disabled and the user can proceed at any time.
 */
class FrameSelectionActivity : BaseActivity() {

    companion object {
        const val EXTRA_PHOTO_TEMP_PATH = "PHOTO_TEMP_PATH"
        /** Pass true when launching from EventActivity (no photo — frame pre-selection only). */
        const val EXTRA_SETUP_MODE      = "SETUP_MODE"
        /** Returned via setResult() in setup mode: the chosen Frame.id, or "" for no frame. */
        const val EXTRA_RESULT_FRAME_ID = "RESULT_FRAME_ID"
    }

    private lateinit var tvTitle: TextView
    private lateinit var llSyncStatus: LinearLayout
    private lateinit var tvSyncStatus: TextView
    private lateinit var ivPhotoPreview: ImageView
    private lateinit var ivFrameOverlay: ImageView
    private lateinit var recyclerViewFrames: RecyclerView
    private lateinit var btnNoFrame: Button
    private lateinit var btnConfirm: Button

    private var tempPhotoPath: String? = null
    private var photoBitmap: Bitmap? = null
    private var selectedFrame: FrameManager.Frame? = null
    private var isSetupMode = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_frame_selection)

        isSetupMode = intent.getBooleanExtra(EXTRA_SETUP_MODE, false)
        tempPhotoPath = intent.getStringExtra(EXTRA_PHOTO_TEMP_PATH)
        if (!isSetupMode && tempPhotoPath == null) {
            Toast.makeText(this, "No photo to apply frame to.", Toast.LENGTH_SHORT).show()
            finish()
            return
        }

        initViews()
        loadPhoto()
        setupButtons()
        loadFrames()
    }

    // -------------------------------------------------------------------------
    // Initialisation
    // -------------------------------------------------------------------------

    private fun initViews() {
        tvTitle            = findViewById(R.id.tvTitle)
        llSyncStatus       = findViewById(R.id.llDownloadStatus)
        tvSyncStatus       = findViewById(R.id.tvDownloadStatus)
        ivPhotoPreview     = findViewById(R.id.ivPhotoPreview)
        ivFrameOverlay     = findViewById(R.id.ivFrameOverlay)
        recyclerViewFrames = findViewById(R.id.recyclerViewFrames)
        btnNoFrame         = findViewById(R.id.btnNoFrame)
        btnConfirm         = findViewById(R.id.btnConfirm)

        recyclerViewFrames.layoutManager =
            LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
    }

    private fun loadPhoto() {
        if (isSetupMode) {
            // No photo in setup mode — show a neutral placeholder so the frame overlay
            // preview is still visible when the user taps a thumbnail.
            ivPhotoPreview.setBackgroundColor(android.graphics.Color.parseColor("#222222"))
            return
        }
        val path = tempPhotoPath ?: return
        photoBitmap = BitmapFactory.decodeFile(path)
        if (photoBitmap == null) {
            Toast.makeText(this, "Could not load photo.", Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        ivPhotoPreview.setImageBitmap(photoBitmap)
    }

    private fun setupButtons() {
        if (isSetupMode) {
            tvTitle.text = "CHOOSE EVENT FRAME"
            btnNoFrame.text = "SKIP"
            btnNoFrame.setOnClickListener {
                // No frame for this event.
                setResult(RESULT_OK, android.content.Intent().putExtra(EXTRA_RESULT_FRAME_ID, ""))
                finish()
            }
            btnConfirm.setOnClickListener {
                setResult(
                    RESULT_OK,
                    android.content.Intent().putExtra(EXTRA_RESULT_FRAME_ID, selectedFrame?.id ?: "")
                )
                finish()
            }
            return
        }
        btnNoFrame.setOnClickListener {
            selectedFrame = null
            ivFrameOverlay.visibility = View.GONE
            saveAndProceed()
        }
        btnConfirm.setOnClickListener {
            saveAndProceed()
        }
    }
    // -------------------------------------------------------------------------
    // Frame loading -- immediate local scan + background Firebase sync
    // -------------------------------------------------------------------------

    private fun loadFrames() {
        lifecycleScope.launch {
            // Step 1: Show whatever is already on disk immediately (buttons stay enabled).
            val existingFrames = withContext(Dispatchers.IO) {
                FrameManager.getAvailableFrames(this@FrameSelectionActivity)
            }.toMutableList()

            val adapter = FrameAdapter(existingFrames) { onFrameSelected(it) }
            recyclerViewFrames.adapter = adapter

            // Track shown file paths to avoid duplicates as the sync flow emits.
            val knownPaths = existingFrames.mapTo(mutableSetOf()) { it.filePath }

            // Step 2: Show non-intrusive sync indicator (does NOT disable buttons).
            setSyncIndicatorVisible(true)

            // Step 3: Collect the progressive sync Flow.
            // Each emission is a freshly-saved local File -- insert it into the adapter.
            // .flowOn(Dispatchers.IO) in syncFrames() ensures downloads run off the main thread;
            // the collect block itself runs on Main (lifecycleScope default).
            FrameManager.syncFrames(this@FrameSelectionActivity)
                .collect { file ->
                    if (file.absolutePath !in knownPaths) {
                        knownPaths.add(file.absolutePath)
                        val frame = FrameManager.fileToFrame(this@FrameSelectionActivity, file)
                        adapter.addFrame(frame)
                    }
                }

            // Step 4: Hide the indicator once the flow completes (all synced or error).
            setSyncIndicatorVisible(false)
        }
    }

    private fun setSyncIndicatorVisible(visible: Boolean) {
        llSyncStatus.visibility = if (visible) View.VISIBLE else View.GONE
        if (visible) tvSyncStatus.text = "Syncing frames..."
    }

    private fun onFrameSelected(frame: FrameManager.Frame) {
        selectedFrame = frame
        Glide.with(this)
            .load(frame.filePath)
            .into(ivFrameOverlay)
        ivFrameOverlay.visibility = View.VISIBLE
    }
    // -------------------------------------------------------------------------
    // Save & proceed
    // -------------------------------------------------------------------------

    private fun saveAndProceed() {
        val base = photoBitmap ?: return

        btnNoFrame.isEnabled = false
        btnConfirm.isEnabled = false
        btnConfirm.text = "Saving..."

        Thread {
            val finalBitmap: Bitmap = if (selectedFrame != null) {
                FrameManager.applyFrameToPhoto(this, base, selectedFrame!!)
            } else {
                base
            }

            val contentValues = ContentValues().apply {
                put(
                    MediaStore.Images.Media.DISPLAY_NAME,
                    "PartyBox_" + System.currentTimeMillis() + ".jpg"
                )
                put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/PartyBox")
            }

            val uri = contentResolver.insert(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                contentValues
            )

            if (uri != null) {
                contentResolver.openOutputStream(uri)?.use { stream ->
                    finalBitmap.compress(Bitmap.CompressFormat.JPEG, 95, stream)
                }

                tempPhotoPath?.let { File(it).delete() }

                runOnUiThread {
                    val intent = Intent(this, PhotoPreviewActivity::class.java)
                    intent.putExtra("PHOTO_URI", uri.toString())
                    startActivity(intent)
                    finish()
                }
            } else {
                runOnUiThread {
                    Toast.makeText(this, "Failed to save photo.", Toast.LENGTH_SHORT).show()
                    btnNoFrame.isEnabled = true
                    btnConfirm.isEnabled = true
                    btnConfirm.text = "CONFIRM"
                }
            }

            if (finalBitmap !== base) finalBitmap.recycle()
        }.start()
    }
    // -------------------------------------------------------------------------
    // RecyclerView adapter
    // -------------------------------------------------------------------------

    inner class FrameAdapter(
        private val frames: MutableList<FrameManager.Frame>,
        private val onFrameClick: (FrameManager.Frame) -> Unit
    ) : RecyclerView.Adapter<FrameAdapter.FrameViewHolder>() {

        private var selectedPosition = RecyclerView.NO_ID.toInt()

        /** Appends a new frame and notifies the RecyclerView to insert the last item. */
        fun addFrame(frame: FrameManager.Frame) {
            frames.add(frame)
            notifyItemInserted(frames.size - 1)
        }

        inner class FrameViewHolder(view: View) : RecyclerView.ViewHolder(view) {
            val ivFrame: ImageView = view.findViewById(R.id.ivFrameThumb)
            val tvFrameName: TextView = view.findViewById(R.id.tvFrameName)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): FrameViewHolder {
            val view = LayoutInflater.from(parent.context)
                .inflate(R.layout.item_frame, parent, false)
            return FrameViewHolder(view)
        }

        override fun onBindViewHolder(holder: FrameViewHolder, position: Int) {
            val frame = frames[position]

            Glide.with(this@FrameSelectionActivity)
                .load(frame.filePath)
                .into(holder.ivFrame)

            holder.tvFrameName.text = frame.name

            holder.itemView.setBackgroundColor(
                if (position == selectedPosition) 0x66FF00AA.toInt()
                else Color.TRANSPARENT
            )

            holder.itemView.setOnClickListener {
                val previous = selectedPosition
                selectedPosition = holder.adapterPosition
                if (previous >= 0) notifyItemChanged(previous)
                notifyItemChanged(selectedPosition)
                onFrameClick(frame)
            }
        }

        override fun getItemCount() = frames.size
    }
}
