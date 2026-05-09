package com.partybox.photobooth

import android.content.Intent
import android.content.SharedPreferences
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast

class AdminPinActivity : BaseActivity() {

    private lateinit var etPin: EditText
    private lateinit var btnEnter: Button
    private lateinit var btnCancel: Button
    private lateinit var tvError: TextView
    private lateinit var sharedPreferences: SharedPreferences

    private val DEFAULT_PIN = "1234"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_admin_pin)

        sharedPreferences = getSharedPreferences("PartyBoxPrefs", MODE_PRIVATE)

        initViews()
        setupClickListeners()
    }

    private fun initViews() {
        etPin = findViewById(R.id.etPin)
        btnEnter = findViewById(R.id.btnEnter)
        btnCancel = findViewById(R.id.btnCancel)
        tvError = findViewById(R.id.tvError)
    }

    private fun setupClickListeners() {
        btnEnter.setOnClickListener {
            validatePin()
        }

        btnCancel.setOnClickListener {
            finish()
        }
    }

    private fun validatePin() {
        val enteredPin = etPin.text.toString().trim()
        val savedPin = sharedPreferences.getString("ADMIN_PIN", DEFAULT_PIN)

        if (enteredPin == savedPin) {
            tvError.visibility = View.GONE
            val destination = intent.getStringExtra("DESTINATION") ?: "SETTINGS"
            when (destination) {
                "SETTINGS" -> startActivity(Intent(this, SettingsActivity::class.java))
                "DELETE" -> {
                    setResult(RESULT_OK)
                    finish()
                }
            }
            finish()
        } else {
            tvError.visibility = View.VISIBLE
            tvError.text = "Incorrect PIN. Please try again."
            etPin.text.clear()
        }
    }
}