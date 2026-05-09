package com.partybox.photobooth

import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Typeface
import android.hardware.usb.UsbManager
import android.media.AudioManager
import android.os.Bundle
import android.provider.Settings
import android.text.SpannableStringBuilder
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.view.Gravity
import android.widget.Button
import android.widget.EditText
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import com.partybox.photobooth.mcu.McuController

class SettingsActivity : BaseActivity() {

    private lateinit var btnUsbDiagnostic: Button
    private lateinit var btnWifi: Button
    private lateinit var btnBack: Button
    private lateinit var seekBarLed: SeekBar
    private lateinit var tvLedValue: TextView
    private lateinit var seekBarMaxPrints: SeekBar
    private lateinit var tvMaxPrints: TextView
    private lateinit var btnLedOn: Button
    private lateinit var btnLedOff: Button
    private lateinit var seekBarVolume: SeekBar
    private lateinit var tvVolumeValue: TextView
    private lateinit var switchSound: Switch
    private lateinit var switchAutoShare: Switch
    private lateinit var switchAutoUpload: Switch
    private lateinit var switchAutoPrint: Switch
    private lateinit var etCurrentPin: EditText
    private lateinit var etNewPin: EditText
    private lateinit var etConfirmPin: EditText
    private lateinit var btnChangePin: Button
    private lateinit var sharedPreferences: SharedPreferences
    private lateinit var audioManager: AudioManager
    private val mcuController = McuController.getInstance()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)

        sharedPreferences = getSharedPreferences("PartyBoxPrefs", MODE_PRIVATE)
        audioManager = getSystemService(AUDIO_SERVICE) as AudioManager

        initViews()
        loadSavedSettings()
        setupClickListeners()
    }

    override fun onResume() {
        super.onResume()
        val usbManager = getSystemService(USB_SERVICE) as UsbManager
        val devices = usbManager.deviceList
        val message = if (devices.isEmpty()) {
            "No USB Devices Found"
        } else {
            devices.values.joinToString(separator = "\n\n") { device ->
                "Device: ${device.deviceName}\nVendorId: ${device.vendorId}\nProductId: ${device.productId}"
            }
        }
        AlertDialog.Builder(this)
            .setTitle("USB Devices")
            .setMessage(message)
            .setPositiveButton("OK", null)
            .show()
    }

    private fun initViews() {
        btnUsbDiagnostic = findViewById(R.id.btnUsbDiagnostic)
        btnWifi = findViewById(R.id.btnWifi)
        btnBack = findViewById(R.id.btnBack)
        seekBarLed = findViewById(R.id.seekBarLed)
        tvLedValue = findViewById(R.id.tvLedValue)
        seekBarMaxPrints = findViewById(R.id.seekBarMaxPrints)
        tvMaxPrints = findViewById(R.id.tvMaxPrints)
        btnLedOn = findViewById(R.id.btnLedOn)
        btnLedOff = findViewById(R.id.btnLedOff)
        seekBarVolume = findViewById(R.id.seekBarVolume)
        tvVolumeValue = findViewById(R.id.tvVolumeValue)
        switchSound = findViewById(R.id.switchSound)
        switchAutoShare = findViewById(R.id.switchAutoShare)
        switchAutoUpload = findViewById(R.id.switchAutoUpload)
        switchAutoPrint = findViewById(R.id.switchAutoPrint)
        etCurrentPin = findViewById(R.id.etCurrentPin)
        etNewPin = findViewById(R.id.etNewPin)
        etConfirmPin = findViewById(R.id.etConfirmPin)
        btnChangePin = findViewById(R.id.btnChangePin)
    }

    private fun loadSavedSettings() {
        val maxPrints = sharedPreferences.getInt("MAX_PRINTS", 3)
        seekBarMaxPrints.max = 10
        seekBarMaxPrints.progress = maxPrints
        tvMaxPrints.text = "Max Prints Per Guest: $maxPrints"

        seekBarLed.max = 100
        seekBarLed.progress = mcuController.lastLedBrightness
        tvLedValue.text = "LED Brightness: ${mcuController.lastLedBrightness}%"

        val maxVolume = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        val currentVolume = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
        seekBarVolume.max = maxVolume
        seekBarVolume.progress = currentVolume
        tvVolumeValue.text = "Volume: $currentVolume"

        switchSound.isChecked = sharedPreferences.getBoolean("SOUND_ENABLED", true)
        switchAutoShare.isChecked = sharedPreferences.getBoolean("AUTO_SHARE", false)
        switchAutoUpload.isChecked = sharedPreferences.getBoolean("AUTO_UPLOAD", false)
        switchAutoPrint.isChecked = sharedPreferences.getBoolean("AUTO_PRINT", false)
    }

    private fun setupClickListeners() {
        btnUsbDiagnostic.setOnClickListener { showUsbDiagnosticDialog() }

        btnWifi.setOnClickListener {
            startActivity(Intent(Settings.ACTION_WIFI_SETTINGS))
        }

        btnBack.setOnClickListener { finish() }

        btnLedOn.setOnClickListener {
            Thread {
                val success = mcuController.setLedBrightness(100)
                runOnUiThread {
                    if (success) {
                        Toast.makeText(this, "LED ON", Toast.LENGTH_SHORT).show()
                        seekBarLed.progress = 100
                        tvLedValue.text = "LED Brightness: 100%"
                    } else {
                        Toast.makeText(this, "LED Error", Toast.LENGTH_SHORT).show()
                    }
                }
            }.start()
        }

        btnLedOff.setOnClickListener {
            Thread {
                val success = mcuController.setLedBrightness(0)
                runOnUiThread {
                    if (success) {
                        Toast.makeText(this, "LED OFF", Toast.LENGTH_SHORT).show()
                        seekBarLed.progress = 0
                        tvLedValue.text = "LED Brightness: 0%"
                    } else {
                        Toast.makeText(this, "LED Error", Toast.LENGTH_SHORT).show()
                    }
                }
            }.start()
        }

        seekBarLed.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                tvLedValue.text = "LED Brightness: $progress%"
                if (fromUser) {
                    Thread {
                        mcuController.setLedBrightness(progress)
                    }.start()
                }
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })

        seekBarMaxPrints.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                tvMaxPrints.text = "Max Prints Per Guest: $progress"
                if (fromUser) sharedPreferences.edit().putInt("MAX_PRINTS", progress).apply()
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })

        seekBarVolume.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                tvVolumeValue.text = "Volume: $progress"
                if (fromUser) audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, progress, 0)
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })

        switchSound.setOnCheckedChangeListener { _, isChecked ->
            sharedPreferences.edit().putBoolean("SOUND_ENABLED", isChecked).apply()
            Toast.makeText(this,
                if (isChecked) "Sound enabled" else "Sound disabled",
                Toast.LENGTH_SHORT).show()
        }

        switchAutoShare.setOnCheckedChangeListener { _, isChecked ->
            sharedPreferences.edit().putBoolean("AUTO_SHARE", isChecked).apply()
            Toast.makeText(this,
                if (isChecked) "Auto share enabled" else "Auto share disabled",
                Toast.LENGTH_SHORT).show()
        }

        switchAutoUpload.setOnCheckedChangeListener { _, isChecked ->
            sharedPreferences.edit().putBoolean("AUTO_UPLOAD", isChecked).apply()
            Toast.makeText(this,
                if (isChecked) "Auto upload enabled" else "Auto upload disabled",
                Toast.LENGTH_SHORT).show()
        }

        switchAutoPrint.setOnCheckedChangeListener { _, isChecked ->
            sharedPreferences.edit().putBoolean("AUTO_PRINT", isChecked).apply()
            Toast.makeText(this,
                if (isChecked) "Auto print enabled" else "Auto print disabled",
                Toast.LENGTH_SHORT).show()
        }

        btnChangePin.setOnClickListener { changePin() }
    }

    // ── USB Hardware Diagnostic ───────────────────────────────────────────────

    /**
     * Queries UsbManager for every connected USB device and displays VID/PID
     * (in both hex and decimal), device name, manufacturer, and product name
     * in a scrollable AlertDialog.
     *
     * The client can plug in the ring light + printer, tap this button, and
     * photograph the screen to send the hardware IDs remotely.
     */
    private fun showUsbDiagnosticDialog() {
        val usbManager = getSystemService(USB_SERVICE) as UsbManager
        val devices = usbManager.deviceList

        val sb = SpannableStringBuilder()

        fun appendLabel(text: String) {
            val start = sb.length
            sb.append(text)
            sb.setSpan(ForegroundColorSpan(0xFFFF0099.toInt()), start, sb.length, 0)
            sb.setSpan(StyleSpan(Typeface.BOLD), start, sb.length, 0)
        }

        fun appendValue(text: String) {
            sb.append(text)
        }

        if (devices.isEmpty()) {
            appendLabel("NO USB DEVICES DETECTED\n\n")
            appendValue("Make sure the devices are plugged in and\n")
            appendValue("the tablet has granted USB host access.\n")
        } else {
            appendLabel("${devices.size} USB DEVICE(S) FOUND\n\n")

            devices.values.forEachIndexed { index, device ->
                val vidHex = "0x%04X".format(device.vendorId)
                val pidHex = "0x%04X".format(device.productId)

                appendLabel("── Device ${index + 1} ──────────────────────\n")

                appendLabel("Device Name:   "); appendValue("${device.deviceName}\n")
                appendLabel("Manufacturer:  "); appendValue("${device.manufacturerName ?: "N/A"}\n")
                appendLabel("Product:       "); appendValue("${device.productName ?: "N/A"}\n")
                appendLabel("Serial:        "); appendValue("${device.serialNumber ?: "N/A"}\n")
                sb.append("\n")

                // The values the developer needs — large and prominent
                appendLabel("VID (hex):     "); appendValue("$vidHex\n")
                appendLabel("VID (decimal): "); appendValue("${device.vendorId}\n")
                appendLabel("PID (hex):     "); appendValue("$pidHex\n")
                appendLabel("PID (decimal): "); appendValue("${device.productId}\n")
                sb.append("\n")

                appendLabel("Class:         "); appendValue("${device.deviceClass}\n")
                appendLabel("Subclass:      "); appendValue("${device.deviceSubclass}\n")
                appendLabel("Protocol:      "); appendValue("${device.deviceProtocol}\n")
                sb.append("\n")
            }

            // Footer copy-paste hint
            appendLabel("─────────────────────────────────────\n")
            appendValue("Screenshot this screen and send to developer.\n")
            appendValue("Look for VID/PID lines for each device.\n")
        }

        // Scrollable TextView inside AlertDialog — no extra layout file needed.
        val tv = TextView(this).apply {
            text = sb
            textSize = 13f
            setTextColor(0xFFFFFFFF.toInt())
            setBackgroundColor(0xFF0D0D0D.toInt())
            setPadding(40, 40, 40, 40)
            typeface = Typeface.MONOSPACE
            gravity = Gravity.START
            setLineSpacing(4f, 1f)
        }

        val scrollView = ScrollView(this).apply {
            setBackgroundColor(0xFF0D0D0D.toInt())
            addView(tv)
        }

        AlertDialog.Builder(this)
            .setTitle("USB Hardware Diagnostic")
            .setView(scrollView)
            .setPositiveButton("CLOSE", null)
            .show()
            .window?.setLayout(
                (resources.displayMetrics.widthPixels * 0.92).toInt(),
                (resources.displayMetrics.heightPixels * 0.80).toInt()
            )
    }

    private fun changePin() {
        val currentPin = etCurrentPin.text.toString().trim()
        val newPin = etNewPin.text.toString().trim()
        val confirmPin = etConfirmPin.text.toString().trim()
        val savedPin = sharedPreferences.getString("ADMIN_PIN", "1234")

        when {
            currentPin.isEmpty() || newPin.isEmpty() || confirmPin.isEmpty() -> {
                Toast.makeText(this, "Please fill all PIN fields!", Toast.LENGTH_SHORT).show()
            }
            currentPin != savedPin -> {
                Toast.makeText(this, "Current PIN is incorrect!", Toast.LENGTH_SHORT).show()
            }
            newPin.length < 4 -> {
                Toast.makeText(this, "PIN must be at least 4 digits!", Toast.LENGTH_SHORT).show()
            }
            newPin != confirmPin -> {
                Toast.makeText(this, "New PINs do not match!", Toast.LENGTH_SHORT).show()
            }
            else -> {
                sharedPreferences.edit().putString("ADMIN_PIN", newPin).apply()
                Toast.makeText(this, "PIN changed successfully!", Toast.LENGTH_SHORT).show()
                etCurrentPin.text.clear()
                etNewPin.text.clear()
                etConfirmPin.text.clear()
            }
        }
    }
}