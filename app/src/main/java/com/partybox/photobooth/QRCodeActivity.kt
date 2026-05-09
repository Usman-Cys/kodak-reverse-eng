package com.partybox.photobooth

import android.graphics.Bitmap
import android.graphics.Color
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.lifecycle.lifecycleScope
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class QRCodeActivity : BaseActivity() {

    private lateinit var ivQrCode: ImageView
    private lateinit var tvScanMessage: TextView
    private lateinit var btnBack: Button
    private lateinit var btnShare: Button
    private lateinit var progressBar: ProgressBar

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_qr_code)

        initViews()
        generateQRCode()
        setupClickListeners()
    }

    private fun initViews() {
        ivQrCode = findViewById(R.id.ivQrCode)
        tvScanMessage = findViewById(R.id.tvScanMessage)
        btnBack = findViewById(R.id.btnBack)
        btnShare = findViewById(R.id.btnShare)
        progressBar = findViewById(R.id.progressBar)
    }

    private fun generateQRCode() {
        val photoUri = intent.getStringExtra("PHOTO_URI") ?: return

        // Show spinner, hide QR image while encoding runs off-thread.
        ivQrCode.visibility = View.INVISIBLE
        progressBar.visibility = View.VISIBLE

        lifecycleScope.launch {
            val bitmap = withContext(Dispatchers.Default) {
                encodeQRBitmap(photoUri)
            }

            // Back on Main thread — safe to touch Views.
            progressBar.visibility = View.GONE
            if (bitmap != null) {
                ivQrCode.visibility = View.VISIBLE
                ivQrCode.setImageBitmap(bitmap)
                val isBulk = intent.getBooleanExtra("IS_BULK", false)
                tvScanMessage.text = if (isBulk) {
                    val count = intent.getIntExtra("PHOTO_COUNT", 0)
                    "Scan to download all $count photos from this event"
                } else {
                    "Scan QR code to download your photo"
                }
            } else {
                ivQrCode.visibility = View.VISIBLE
                Toast.makeText(this@QRCodeActivity, "Error generating QR code!", Toast.LENGTH_SHORT).show()
            }
        }
    }

    /**
     * Pure CPU work — runs on Dispatchers.Default, never touches the UI.
     * Uses bulk IntArray pixel fill instead of per-pixel setPixel() calls,
     * which is ~60x faster for a 512×512 matrix.
     */
    private fun encodeQRBitmap(content: String): Bitmap? {
        return try {
            val hints = hashMapOf<EncodeHintType, Any>()
            hints[EncodeHintType.MARGIN] = 1

            val writer = QRCodeWriter()
            val bitMatrix = writer.encode(content, BarcodeFormat.QR_CODE, 512, 512, hints)

            val width = bitMatrix.width
            val height = bitMatrix.height
            val pixels = IntArray(width * height) { index ->
                if (bitMatrix[index % width, index / width]) Color.BLACK else Color.WHITE
            }
            Bitmap.createBitmap(pixels, width, height, Bitmap.Config.RGB_565)
        } catch (e: Exception) {
            null
        }
    }

    private fun setupClickListeners() {
        btnBack.setOnClickListener {
            finish()
        }

        btnShare.setOnClickListener {
            Toast.makeText(this, "Sharing coming soon!", Toast.LENGTH_SHORT).show()
        }
    }
}
