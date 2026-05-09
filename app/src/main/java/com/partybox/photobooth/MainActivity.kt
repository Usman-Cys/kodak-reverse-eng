package com.partybox.photobooth

import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.Toast

class MainActivity : BaseActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        findViewById<Button>(R.id.btnEvents).setOnClickListener {
            startActivity(Intent(this, EventActivity::class.java))
        }

        findViewById<Button>(R.id.btnGallery).setOnClickListener {
            startActivity(Intent(this, GalleryActivity::class.java))
        }

        findViewById<Button>(R.id.btnSettings).setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }

        findViewById<Button>(R.id.btnPrinterStatus).setOnClickListener {
            startActivity(Intent(this, PrinterStatusActivity::class.java))
        }

        findViewById<Button>(R.id.btnWifi).setOnClickListener {
            openWifiSettings()
        }
    }

    /**
     * Opens the system WiFi settings panel.
     *
     * Why this needs special handling:
     * - Custom Android ROMs on photobooth/kiosk tablets (especially Chinese OEM builds)
     *   do not always register a handler for Settings.ACTION_WIFI_SETTINGS.
     *   Calling startActivity() with an unhandled intent throws ActivityNotFoundException
     *   and crashes the app with no visible error.
     * - FLAG_ACTIVITY_NEW_TASK is required when launching a system Activity from a
     *   non-standard task context. Without it some custom ROMs silently block the launch
     *   or leave the app in a frozen/hung state.
     * - SecurityException can be thrown on enterprise/kiosk-locked devices where the
     *   device policy manager restricts access to system settings.
     *
     * The three intents below are tried in order of specificity:
     *   1. ACTION_WIFI_SETTINGS   → opens the WiFi panel directly (ideal)
     *   2. ACTION_WIRELESS_SETTINGS → opens wireless & networks (broader fallback)
     *   3. ACTION_SETTINGS        → opens main Settings (last resort)
     */
    private fun openWifiSettings() {
        val candidates = listOf(
            Intent(Settings.ACTION_WIFI_SETTINGS),
            Intent(Settings.ACTION_WIRELESS_SETTINGS),
            Intent(Settings.ACTION_SETTINGS)
        )

        for (intent in candidates) {
            // FLAG_ACTIVITY_NEW_TASK: opens Settings in its own task so the app's
            // back-stack is not disrupted and the app does not hang when Settings exits.
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            try {
                startActivity(intent)
                return  // success — stop trying further intents
            } catch (e: ActivityNotFoundException) {
                // This Settings action is not handled on this ROM — try the next candidate.
            } catch (e: SecurityException) {
                // Device policy is blocking access to this Settings panel — try the next.
            } catch (e: Exception) {
                // Catch-all for any other unexpected failure from the system.
            }
        }

        // All three intents failed — inform the user instead of crashing.
        Toast.makeText(
            this,
            "Cannot open WiFi settings on this device",
            Toast.LENGTH_LONG
        ).show()
    }
}
