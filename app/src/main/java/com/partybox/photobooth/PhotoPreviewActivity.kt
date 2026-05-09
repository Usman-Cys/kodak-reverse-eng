package com.partybox.photobooth

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.widget.Button
import android.widget.ImageView
import android.widget.Toast
import androidx.exifinterface.media.ExifInterface
import com.partybox.photobooth.cloud.CloudManager
import com.partybox.photobooth.printer.PrinterManager

class PhotoPreviewActivity : BaseActivity() {

    private lateinit var ivPhoto: ImageView
    private lateinit var btnPrint: Button
    private lateinit var btnQrCode: Button
    private lateinit var btnRetake: Button
    private lateinit var btnBackPreview: Button

    private var photoUri: String? = null
    private var isUploadInProgress = false

    private val cloudManager = CloudManager.getInstance()
    private val handler = Handler(Looper.getMainLooper())

    // Safety-net timeout: re-enables the UI if the upload never calls back within 90 seconds.
    private val uploadTimeoutRunnable = Runnable {
        if (isUploadInProgress) {
            Log.e("PhotoPreview", "Upload timed out after 90 seconds — unblocking UI.")
            isUploadInProgress = false
            btnQrCode.isEnabled = true
            btnQrCode.text = "SHARE VIA QR CODE"
            Toast.makeText(this, "Upload timed out. Check your connection.", Toast.LENGTH_LONG).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_photo_preview)

        initViews()
        loadPhoto()
        setupClickListeners()

        val sharedPreferences = getSharedPreferences("PartyBoxPrefs", MODE_PRIVATE)
        if (sharedPreferences.getBoolean("AUTO_UPLOAD", false)) {
            uploadToFirebase { _, _ -> }
        }
        if (sharedPreferences.getBoolean("AUTO_PRINT", false)) {
            printPhoto()
        }
    }

    private fun initViews() {
        ivPhoto = findViewById(R.id.ivPhoto)
        btnPrint = findViewById(R.id.btnPrint)
        btnQrCode = findViewById(R.id.btnQrCode)
        btnRetake = findViewById(R.id.btnRetake)
        btnBackPreview = findViewById(R.id.btnBackPreview)
    }

    private fun loadPhoto() {
        photoUri = intent.getStringExtra("PHOTO_URI")
        val uri = Uri.parse(photoUri ?: run {
            Toast.makeText(this, "No photo found!", Toast.LENGTH_SHORT).show()
            return
        })

        val bitmap = contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it)
        } ?: run {
            Toast.makeText(this, "Could not load photo!", Toast.LENGTH_SHORT).show()
            return
        }

        // Read EXIF orientation and rotate the bitmap so it displays upright.
        val degrees = contentResolver.openInputStream(uri)?.use { stream ->
            val exif = ExifInterface(stream)
            when (exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                ExifInterface.ORIENTATION_ROTATE_90  -> 90f
                ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                else -> 0f
            }
        } ?: 0f

        val displayBitmap: Bitmap = if (degrees != 0f) {
            val matrix = Matrix().apply { postRotate(degrees) }
            Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
        } else {
            bitmap
        }

        ivPhoto.setImageBitmap(displayBitmap)
    }

    private fun setupClickListeners() {
        btnPrint.setOnClickListener {
            printPhoto()
        }

        btnQrCode.setOnClickListener {
            if (isUploadInProgress) {
                Log.d("PhotoPreview", "Upload already in progress — ignoring tap.")
                return@setOnClickListener
            }

            isUploadInProgress = true
            btnQrCode.isEnabled = false
            btnQrCode.text = "Uploading..."

            // Arm the 90-second safety-net timeout.
            handler.postDelayed(uploadTimeoutRunnable, 90_000L)

            uploadToFirebase { success, url ->
                handler.post {
                    // Cancel the safety-net — we got a real callback.
                    handler.removeCallbacks(uploadTimeoutRunnable)
                    isUploadInProgress = false
                    btnQrCode.isEnabled = true
                    btnQrCode.text = "SHARE VIA QR CODE"

                    if (success) {
                        val intent = Intent(this, QRCodeActivity::class.java)
                        intent.putExtra("PHOTO_URI", url)
                        startActivity(intent)
                    } else {
                        // Enqueue for background retry so the photo isn't lost.
                        val uri = photoUri
                        if (uri != null) {
                            val sharedPreferences = getSharedPreferences("PartyBoxPrefs", MODE_PRIVATE)
                            val eventName = sharedPreferences.getString("CURRENT_EVENT", "General") ?: "General"
                            cloudManager.enqueueFailedUpload(Uri.parse(uri), eventName)
                        }

                        val pending = cloudManager.getPendingUploadCount()
                        val msg = if (pending > 1)
                            "Upload failed — $pending photos queued. Check WiFi!"
                        else
                            "Upload failed — queued for retry when WiFi returns."
                        Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
                    }
                }
            }
        }

        btnRetake.setOnClickListener {
            startActivity(Intent(this, CameraActivity::class.java))
            finish()
        }

        btnBackPreview.setOnClickListener {
            finish()
        }
    }

    private fun uploadToFirebase(onResult: (Boolean, String) -> Unit) {
        val uri = photoUri ?: run {
            Log.e("PhotoPreview", "uploadToFirebase called with null photoUri — aborting.")
            onResult(false, "No photo URI")
            return
        }
        val sharedPreferences = getSharedPreferences("PartyBoxPrefs", MODE_PRIVATE)
        val eventName = sharedPreferences.getString("CURRENT_EVENT", "General") ?: "General"

        cloudManager.uploadPhoto(
            context = this,
            photoUri = Uri.parse(uri),
            eventName = eventName,
            onProgress = { progress ->
                handler.post {
                    if (isUploadInProgress) {
                        btnQrCode.text = "Uploading $progress%"
                    }
                }
            },
            onResult = onResult
        )
    }

    private fun printPhoto() {
        val uri = photoUri ?: return
        btnPrint.isEnabled = false
        btnPrint.text = "Printing..."

        Toast.makeText(this, "Sending to printer...", Toast.LENGTH_SHORT).show()

        val bitmap = contentResolver.openInputStream(Uri.parse(uri))?.use {
            BitmapFactory.decodeStream(it)
        }

        if (bitmap == null) {
            Toast.makeText(this, "Could not load photo!", Toast.LENGTH_SHORT).show()
            btnPrint.isEnabled = true
            btnPrint.text = "PRINT PHOTO"
            return
        }

        Thread {
            val ok = try {
                val bytes = bitmapToEscPosRaster(bitmap)
                if (bytes.isEmpty()) false else PrinterManager.getInstance().write(bytes)
            } catch (e: Exception) {
                Log.e("PhotoPreview", "print error: ${e.message}")
                false
            }
            handler.post {
                if (ok) {
                    Toast.makeText(this, "Print job sent!", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(this, "Print failed: serial write error", Toast.LENGTH_SHORT).show()
                }
                btnPrint.isEnabled = true
                btnPrint.text = "PRINT PHOTO"
                bitmap.recycle()
            }
        }.start()
    }

    private fun bitmapToEscPosRaster(src: Bitmap): ByteArray {
        if (src.width <= 0 || src.height <= 0) return ByteArray(0)
        val printerWidthPx = 384
        val scaledHeight = (src.height.toLong() * printerWidthPx / src.width).toInt()
        if (scaledHeight <= 0) return ByteArray(0)
        val widthBytes = printerWidthPx / 8
        val result = ByteArray(8 + widthBytes * scaledHeight)
        result[0] = 0x1D
        result[1] = 0x76
        result[2] = 0x30
        result[3] = 0x00
        result[4] = (widthBytes and 0xFF).toByte()
        result[5] = (widthBytes shr 8 and 0xFF).toByte()
        result[6] = (scaledHeight and 0xFF).toByte()
        result[7] = (scaledHeight shr 8 and 0xFF).toByte()
        val scaled = Bitmap.createScaledBitmap(src, printerWidthPx, scaledHeight, true)
        val pixels = IntArray(printerWidthPx * scaledHeight)
        scaled.getPixels(pixels, 0, printerWidthPx, 0, 0, printerWidthPx, scaledHeight)
        if (scaled !== src) scaled.recycle()
        for (y in 0 until scaledHeight) {
            val rowBase = y * printerWidthPx
            val outBase = 8 + y * widthBytes
            for (bx in 0 until widthBytes) {
                var b = 0
                val xBase = bx * 8
                for (bit in 0 until 8) {
                    val px = pixels[rowBase + xBase + bit]
                    val lum = ((px shr 16 and 0xFF) * 299 +
                               (px shr 8  and 0xFF) * 587 +
                               (px        and 0xFF) * 114) / 1000
                    if (lum < 128) b = b or (0x80 ushr bit)
                }
                result[outBase + bx] = b.toByte()
            }
        }
        return result
    }

    override fun onDestroy() {
        super.onDestroy()
        handler.removeCallbacksAndMessages(null)
    }
}
