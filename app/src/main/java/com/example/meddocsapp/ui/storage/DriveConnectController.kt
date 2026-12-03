package com.example.meddocsapp.ui.storage

import android.app.Activity
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.example.meddocsapp.AppLogger
import com.example.meddocsapp.MedDocsApplication
import com.example.meddocsapp.storage.SyncManifest
import com.example.meddocsapp.storage.drive.GoogleDriveAuth
import kotlinx.coroutines.launch

/**
 * Runs the "Connect Google Drive" flow from any activity: consent screen (if needed),
 * then registers the connection. Create it as a property so the result launcher is
 * registered before the activity starts.
 */
class DriveConnectController(
    private val activity: AppCompatActivity,
    private val onResult: (Result) -> Unit
) {
    sealed class Result {
        /** Connected. [existing] is the data already in that Drive (from another install), if any. */
        data class Connected(val existing: SyncManifest?) : Result()
        data class Failed(val message: String) : Result()
        object Cancelled : Result()
    }

    private val cloudSync get() = (activity.application as MedDocsApplication).cloudSync

    private val consentLauncher = activity.registerForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        if (result.resultCode != Activity.RESULT_OK) {
            onResult(Result.Cancelled)
            return@registerForActivityResult
        }
        try {
            val auth = cloudSync.driveAuth.resultFromIntent(result.data)
            if (auth.accessToken != null) finishConnect() else onResult(Result.Failed("Google didn't grant access to Drive."))
        } catch (e: Exception) {
            AppLogger.e(TAG, "Drive consent failed", e)
            onResult(Result.Failed(GoogleDriveAuth.describe(e)))
        }
    }

    fun connect() {
        activity.lifecycleScope.launch {
            try {
                val auth = cloudSync.driveAuth.requestAuthorization(activity)
                val pending = auth.pendingIntent
                if (auth.hasResolution() && pending != null) {
                    consentLauncher.launch(IntentSenderRequest.Builder(pending.intentSender).build())
                } else {
                    finishConnect()
                }
            } catch (e: Exception) {
                AppLogger.e(TAG, "Drive authorization failed", e)
                onResult(Result.Failed(GoogleDriveAuth.describe(e)))
            }
        }
    }

    private fun finishConnect() {
        activity.lifecycleScope.launch {
            val existing = cloudSync.onGoogleDriveConnected()
            onResult(Result.Connected(existing))
        }
    }

    private companion object { const val TAG = "DriveConnect" }
}
