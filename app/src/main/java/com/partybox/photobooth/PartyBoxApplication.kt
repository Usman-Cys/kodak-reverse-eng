package com.partybox.photobooth

import android.app.Application
import android.util.Log
import com.google.firebase.auth.FirebaseAuth
import com.partybox.photobooth.cloud.CloudManager
import com.partybox.photobooth.mcu.McuController
import com.partybox.photobooth.printer.PrinterManager

class PartyBoxApplication : Application() {

    companion object {
        private const val TAG = "FirebaseAuth"
    }

    override fun onCreate() {
        super.onCreate()

        // Initialise internal serial hardware singletons.
        // Ports are opened lazily on first use — these calls are non-blocking.
        McuController.init(this)
        PrinterManager.init()

        // Background upload retry worker.
        CloudManager.getInstance().startRetryWorker(this)

        signInAnonymously()
    }

    /**
     * Silently authenticates the kiosk device with Firebase using an anonymous token.
     * This is required before any Firebase Storage upload can succeed.
     * The token is cached by the Firebase SDK and automatically refreshed — this only
     * performs a network call on first launch or after the token expires.
     */
    private fun signInAnonymously() {
        val auth = FirebaseAuth.getInstance()

        if (auth.currentUser != null) {
            Log.d(TAG, "Already signed in anonymously — UID: ${auth.currentUser!!.uid}")
            return
        }

        Log.d(TAG, "No active Firebase session found. Initiating anonymous sign-in...")

        auth.signInAnonymously()
            .addOnSuccessListener { result ->
                val uid = result.user?.uid ?: "unknown"
                Log.d(TAG, "Anonymous sign-in successful — UID: $uid")
            }
            .addOnFailureListener { exception ->
                Log.e(TAG, "Anonymous sign-in FAILED — uploads will be blocked until auth succeeds.", exception)
                Log.e(TAG, "Error type    : ${exception.javaClass.simpleName}")
                Log.e(TAG, "Error message : ${exception.message}")
                Log.e(TAG, "DIAGNOSIS: Verify that Anonymous Authentication is ENABLED in " +
                        "Firebase Console → Authentication → Sign-in method → Anonymous.")
            }
    }
}
