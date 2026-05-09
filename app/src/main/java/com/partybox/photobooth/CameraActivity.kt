package com.partybox.photobooth

import android.Manifest
import android.animation.ObjectAnimator
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.os.Bundle
import android.os.CountDownTimer
import android.provider.MediaStore
import android.view.View
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import androidx.camera.core.*
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import android.widget.SeekBar
import androidx.lifecycle.lifecycleScope
import com.partybox.photobooth.frames.FrameManager
import com.partybox.photobooth.mcu.McuController
import com.partybox.photobooth.mcu.RingLightController
import kotlinx.coroutines.launch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class CameraActivity : BaseActivity() {

    private lateinit var cameraExecutor: ExecutorService
    private lateinit var imageCapture: ImageCapture
    private lateinit var previewView: PreviewView
    private lateinit var tvCountdown: TextView
    private lateinit var btnCapture: Button
    private lateinit var btnFlash: Button
    private lateinit var btnRingLight: Button
    private lateinit var sbRingLightBrightness: SeekBar
    private lateinit var tvGetReady: TextView
    private lateinit var flashOverlay: View

    private var camera: Camera? = null
    private var isFlashOn = false
    private var isRingLightOn = false

    private val mcuController = McuController.getInstance()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_camera)

        previewView = findViewById(R.id.previewView)
        tvCountdown = findViewById(R.id.tvCountdown)
        btnCapture = findViewById(R.id.btnCapture)
        tvGetReady = findViewById(R.id.tvGetReady)
        flashOverlay = findViewById(R.id.flashOverlay)
        btnFlash = findViewById(R.id.btnFlash)
        btnRingLight = findViewById(R.id.btnRingLight)
        sbRingLightBrightness = findViewById(R.id.sbRingLightBrightness)

        cameraExecutor = Executors.newSingleThreadExecutor()

        if (allPermissionsGranted()) {
            startCamera()
        } else {
            ActivityCompat.requestPermissions(
                this,
                arrayOf(Manifest.permission.CAMERA),
                100
            )
        }

        btnCapture.setOnClickListener {
            startCountdown()
        }

        btnFlash.setOnClickListener {
            val cam = camera ?: run {
                Toast.makeText(this, "Camera not ready", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            // Capture the desired new state before the async call so the lambda
            // can commit or discard it depending on whether enableTorch() succeeds.
            val newState = !isFlashOn
            val torchFuture = cam.cameraControl.enableTorch(newState)
            torchFuture.addListener({
                runOnUiThread {
                    // future.get() throws if the torch command was rejected
                    // (e.g. front camera has no hardware torch on this device).
                    val succeeded = try { torchFuture.get(); true } catch (e: Exception) { false }
                    if (succeeded) isFlashOn = newState
                    btnFlash.backgroundTintList = ContextCompat.getColorStateList(
                        this,
                        if (isFlashOn) android.R.color.holo_orange_light else android.R.color.darker_gray
                    )
                }
            }, ContextCompat.getMainExecutor(this))
        }

        btnRingLight.setOnClickListener {
            // Toggle SeekBar visibility
            if (sbRingLightBrightness.visibility == View.VISIBLE) {
                sbRingLightBrightness.visibility = View.GONE
            } else {
                sbRingLightBrightness.visibility = View.VISIBLE
            }
        }

        sbRingLightBrightness.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {}

            override fun onStartTrackingTouch(seekBar: SeekBar?) {}

            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                seekBar?.let {
                    lifecycleScope.launch {
                        RingLightController.setBrightness(it.progress)
                    }
                }
            }
        })
    }

    private fun startCountdown() {
        btnCapture.isEnabled = false
        tvGetReady.visibility = View.VISIBLE

        object : CountDownTimer(3000, 1000) {
            override fun onTick(millisUntilFinished: Long) {
                tvCountdown.text = (millisUntilFinished / 1000 + 1).toString()
                tvCountdown.visibility = View.VISIBLE
            }

            override fun onFinish() {
                tvCountdown.visibility = View.GONE
                tvGetReady.visibility = View.GONE
                triggerScreenFlash()
            }
        }.start()
    }

    private fun triggerScreenFlash() {
        flashOverlay.visibility = View.VISIBLE
        flashOverlay.alpha = 1f

        // Also trigger the physical strobe flash via MCU.
        Thread { mcuController.triggerFlash() }.start()

        val fadeOut = ObjectAnimator.ofFloat(flashOverlay, "alpha", 1f, 0f)
        fadeOut.duration = 400
        fadeOut.start()

        flashOverlay.postDelayed({
            flashOverlay.visibility = View.GONE
            lockFocusThenCapture()
        }, 400)
    }

    /**
     * Locks AF/AE on the center of the preview, then triggers capture once the
     * focus state converges. If focus does not lock within 3 s the timeout fires
     * and we capture anyway — preventing an indefinite wait on scenes where AF
     * cannot find contrast (e.g. plain white walls).
     */
    private fun lockFocusThenCapture() {
        val cam = camera
        if (cam == null) {
            takePhoto()
            return
        }
        val w = previewView.width.toFloat().coerceAtLeast(1f)
        val h = previewView.height.toFloat().coerceAtLeast(1f)
        val factory = SurfaceOrientedMeteringPointFactory(w, h)
        val point = factory.createPoint(0.5f, 0.5f)
        val action = FocusMeteringAction.Builder(point)
            .setAutoCancelDuration(3, TimeUnit.SECONDS)
            .build()

        cam.cameraControl.startFocusAndMetering(action)
            .addListener({
                // Capture regardless of whether focus locked or timed out.
                takePhoto()
            }, ContextCompat.getMainExecutor(this))
    }

    private fun addEventNameToPhoto(bitmap: Bitmap): Bitmap {
        val sharedPreferences = getSharedPreferences("PartyBoxPrefs", MODE_PRIVATE)
        val eventName = sharedPreferences.getString("CURRENT_EVENT", "") ?: ""

        if (eventName.isEmpty()) return bitmap

        val result = bitmap.copy(Bitmap.Config.ARGB_8888, true)
        val canvas = Canvas(result)
        val paint = Paint().apply {
            color = Color.WHITE
            textSize = 60f
            isAntiAlias = true
            setShadowLayer(5f, 2f, 2f, Color.BLACK)
        }

        val bgPaint = Paint().apply {
            color = Color.parseColor("#AA000000")
        }

        val textWidth = paint.measureText(eventName)
        val x = (result.width - textWidth) / 2
        val y = result.height - 80f

        canvas.drawRect(0f, y - 70f, result.width.toFloat(), y + 20f, bgPaint)
        canvas.drawText(eventName, x, y, paint)

        return result
    }

    private fun takePhoto() {
        imageCapture.takePicture(
            ContextCompat.getMainExecutor(this),
            object : ImageCapture.OnImageCapturedCallback() {
                override fun onCaptureSuccess(image: ImageProxy) {
                    // Read rotation BEFORE closing the ImageProxy — it is lost after close().
                    val rotationDegrees = image.imageInfo.rotationDegrees
                    val buffer = image.planes[0].buffer
                    val bytes = ByteArray(buffer.remaining())
                    buffer.get(bytes)
                    image.close()

                    // All bitmap work runs on a background thread to avoid jank.
                    Thread {
                        val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)

                        val uprightBitmap = if (rotationDegrees != 0) {
                            val matrix = Matrix().apply { postRotate(rotationDegrees.toFloat()) }
                            Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true)
                                .also { if (it !== decoded) decoded.recycle() }
                        } else {
                            decoded
                        }

                        val labelledBitmap = addEventNameToPhoto(uprightBitmap)
                        if (labelledBitmap !== uprightBitmap) uprightBitmap.recycle()

                        // Apply the frame pre-selected during event creation.
                        val prefs = getSharedPreferences("PartyBoxPrefs", MODE_PRIVATE)
                        val currentEvent = prefs.getString("CURRENT_EVENT", "") ?: ""
                        val frameId = prefs.getString("FRAME_$currentEvent", "") ?: ""
                        val frame = if (frameId.isNotEmpty()) {
                            FrameManager.getAvailableFrames(this@CameraActivity).find { it.id == frameId }
                        } else null

                        val finalBitmap = if (frame != null) {
                            FrameManager.applyFrameToPhoto(this@CameraActivity, labelledBitmap, frame)
                                .also { if (it !== labelledBitmap) labelledBitmap.recycle() }
                        } else {
                            labelledBitmap
                        }

                        val contentValues = ContentValues().apply {
                            put(
                                MediaStore.Images.Media.DISPLAY_NAME,
                                "PartyBox_${System.currentTimeMillis()}.jpg"
                            )
                            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                            put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/PartyBox")
                        }

                        val uri = contentResolver.insert(
                            MediaStore.Images.Media.EXTERNAL_CONTENT_URI, contentValues
                        )

                        if (uri != null) {
                            contentResolver.openOutputStream(uri)?.use { stream ->
                                finalBitmap.compress(Bitmap.CompressFormat.JPEG, 95, stream)
                            }
                            finalBitmap.recycle()
                            runOnUiThread {
                                val intent = Intent(this@CameraActivity, PhotoPreviewActivity::class.java)
                                intent.putExtra("PHOTO_URI", uri.toString())
                                startActivity(intent)
                                finish()
                            }
                        } else {
                            finalBitmap.recycle()
                            runOnUiThread {
                                Toast.makeText(
                                    this@CameraActivity,
                                    "Failed to save photo.",
                                    Toast.LENGTH_SHORT
                                ).show()
                                btnCapture.isEnabled = true
                            }
                        }
                    }.start()
                }

                override fun onError(exception: ImageCaptureException) {
                    Toast.makeText(
                        this@CameraActivity,
                        "Error: ${exception.message}",
                        Toast.LENGTH_SHORT
                    ).show()
                    btnCapture.isEnabled = true
                }
            }
        )
    }

    private fun startCamera() {
        val cameraProviderFuture = ProcessCameraProvider.getInstance(this)
        cameraProviderFuture.addListener({
            val cameraProvider = cameraProviderFuture.get()
            bindCamera(cameraProvider)
        }, ContextCompat.getMainExecutor(this))
    }

    private fun bindCamera(existingProvider: ProcessCameraProvider? = null) {
        val task = ProcessCameraProvider.getInstance(this)
        task.addListener({
            val cameraProvider = existingProvider ?: task.get()

            val preview = Preview.Builder().build().also {
                it.setSurfaceProvider(previewView.surfaceProvider)
            }
            imageCapture = ImageCapture.Builder().build()

            try {
                cameraProvider.unbindAll()
                camera = cameraProvider.bindToLifecycle(
                    this,
                    CameraSelector.DEFAULT_FRONT_CAMERA,
                    preview,
                    imageCapture
                )
            } catch (e: Exception) {
                Toast.makeText(this, "Camera error: " + e.message, Toast.LENGTH_SHORT).show()
                e.printStackTrace()
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun allPermissionsGranted() = ContextCompat.checkSelfPermission(
        this, Manifest.permission.CAMERA
    ) == PackageManager.PERMISSION_GRANTED

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 100) {
            if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                startCamera()
            } else {
                Toast.makeText(this, "Camera permission required!", Toast.LENGTH_SHORT).show()
                finish()
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        cameraExecutor.shutdown()
    }
}
