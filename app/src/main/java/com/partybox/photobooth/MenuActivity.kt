package com.partybox.photobooth

import android.content.Intent
import android.os.Bundle
import android.widget.LinearLayout

class MenuActivity : BaseActivity() {

    private lateinit var btnEvents: LinearLayout
    private lateinit var btnGallery: LinearLayout
    private lateinit var btnSettings: LinearLayout
    private lateinit var btnPrinterStatus: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_menu)

        initViews()
        setupClickListeners()
    }

    private fun initViews() {
        btnEvents = findViewById(R.id.btnEvents)
        btnGallery = findViewById(R.id.btnGallery)
        btnSettings = findViewById(R.id.btnSettings)
        btnPrinterStatus = findViewById(R.id.btnPrinterStatus)
    }

    private fun setupClickListeners() {
        btnEvents.setOnClickListener {
            startActivity(Intent(this, EventActivity::class.java))
        }

        btnGallery.setOnClickListener {
            startActivity(Intent(this, GalleryActivity::class.java))
        }

        btnSettings.setOnClickListener {
            val intent = Intent(this, AdminPinActivity::class.java)
            intent.putExtra("DESTINATION", "SETTINGS")
            startActivity(intent)
        }

        btnPrinterStatus.setOnClickListener {
            startActivity(Intent(this, PrinterStatusActivity::class.java))
        }
    }
}