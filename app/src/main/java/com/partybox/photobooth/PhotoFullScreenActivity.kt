package com.partybox.photobooth

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.widget.Button
import android.widget.ImageView
import android.widget.Toast
import com.partybox.photobooth.cloud.CloudManager

class PhotoFullScreenActivity : BaseActivity() {

    private lateinit var ivFullPhoto: ImageView
    private lateinit var btnClose: Button
    private lateinit var btnPrint: Button
    private lateinit var btnShare: Button

    private var isUploadInProgress = false
    private val cloudManager = CloudManager.getInstance()
    private val handler = Handler(Looper.getMainLooper())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_photo_full_screen)

        initViews()
        loadPhoto()
        setupClickListeners()
    }

    private fun initViews() {
        ivFullPhoto = findViewById(R.id.ivFullPhoto)
        btnClose = findViewById(R.id.btnClose)
        btnPrint = findViewById(R.id.btnPrint)
        btnShare = findViewById(R.id.btnShare)
    }

    private fun loadPhoto() {
        val photoUri = intent.getStringExtra("PHOTO_URI")
        if (photoUri != null) {
            ivFullPhoto.setImageURI(Uri.parse(photoUri))
        }
    }

    private fun setupClickListeners() {
        btnClose.setOnClickListener {
            finish()
        }

        btnPrint.setOnClickListener {
            val photoUri = intent.getStringExtra("PHOTO_URI") ?: return@setOnClickListener
            val intent = Intent(this, PhotoPreviewActivity::class.java)
            intent.putExtra("PHOTO_URI", photoUri)
            startActivity(intent)
        }

        btnShare.setOnClickListener {
            val photoUri = intent.getStringExtra("PHOTO_URI") ?: return@setOnClickListener

            if (isUploadInProgress) return@setOnClickListener

            isUploadInProgress = true
            btnShare.isEnabled = false
            btnShare.text = "Uploading..."

            val sharedPreferences = getSharedPreferences("PartyBoxPrefs", MODE_PRIVATE)
            val eventName = sharedPreferences.getString("CURRENT_EVENT", "General") ?: "General"

            cloudManager.uploadPhoto(
                context = this,
                photoUri = Uri.parse(photoUri),
                eventName = eventName,
                onProgress = { progress ->
                    handler.post {
                        if (isUploadInProgress) btnShare.text = "Uploading $progress%"
                    }
                },
                onResult = { success, url ->
                    handler.post {
                        isUploadInProgress = false
                        btnShare.isEnabled = true
                        btnShare.text = "SHARE"

                        val qrIntent = Intent(this, QRCodeActivity::class.java)
                        if (success) {
                            qrIntent.putExtra("PHOTO_URI", url)
                        } else {
                            Log.w("PhotoFullScreen", "Upload failed — falling back to local URI in QR code.")
                            Toast.makeText(this, "Upload failed. QR may not work outside this device.", Toast.LENGTH_LONG).show()
                            qrIntent.putExtra("PHOTO_URI", photoUri)
                        }
                        startActivity(qrIntent)
                    }
                }
            )
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        handler.removeCallbacksAndMessages(null)
    }
}
