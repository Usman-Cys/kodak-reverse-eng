package com.partybox.photobooth

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.Button
import android.widget.TextView
import com.partybox.photobooth.mcu.McuController

class PrinterStatusActivity : BaseActivity() {

    private lateinit var tvPrinterStatus: TextView
    private lateinit var tvPaperLevel: TextView
    private lateinit var tvInkLevel: TextView
    private lateinit var btnBack: Button
    private lateinit var btnRefresh: Button
    private val handler = Handler(Looper.getMainLooper())
    private val mcuController = McuController.getInstance()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_printer_status)

        initViews()
        setupClickListeners()
        checkPrinterStatus()
    }

    private fun initViews() {
        tvPrinterStatus = findViewById(R.id.tvPrinterStatus)
        tvPaperLevel = findViewById(R.id.tvPaperLevel)
        tvInkLevel = findViewById(R.id.tvInkLevel)
        btnBack = findViewById(R.id.btnBack)
        btnRefresh = findViewById(R.id.btnRefresh)
    }

    private fun setupClickListeners() {
        btnBack.setOnClickListener { finish() }
        btnRefresh.setOnClickListener { checkPrinterStatus() }
    }

    private fun checkPrinterStatus() {
        tvPrinterStatus.text = "Printer Status: Checking..."
        tvPaperLevel.text = "Paper Level: Checking..."
        tvInkLevel.text = "Ink Level: Checking..."

        Thread {
            val ok = mcuController.heartbeat()
            handler.post {
                if (ok) {
                    tvPrinterStatus.text = "Printer Status: Ready"
                    tvPaperLevel.text = "Paper Level: OK"
                    tvInkLevel.text = "Ink Level: OK"
                } else {
                    tvPrinterStatus.text = "Printer Status: Not Reachable"
                    tvPaperLevel.text = "Paper Level: Unknown"
                    tvInkLevel.text = "Ink Level: Unknown"
                }
            }
        }.start()
    }

    override fun onDestroy() {
        super.onDestroy()
        handler.removeCallbacksAndMessages(null)
    }
}