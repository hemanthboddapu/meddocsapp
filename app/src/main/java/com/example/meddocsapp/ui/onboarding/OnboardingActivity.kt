package com.example.meddocsapp.ui.onboarding

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.example.meddocsapp.HomeActivity
import com.example.meddocsapp.MedDocsApplication
import com.example.meddocsapp.R
import com.example.meddocsapp.storage.CloudSyncManager
import com.example.meddocsapp.ui.storage.CloudDialogs
import com.example.meddocsapp.ui.storage.ConflictChoice
import com.example.meddocsapp.ui.storage.DriveConnectController
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.progressindicator.LinearProgressIndicator
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * First run: the user picks where their records are backed up
 * (their own Google Drive, or this phone only).
 */
class OnboardingActivity : AppCompatActivity() {

    private val app get() = application as MedDocsApplication
    private lateinit var progress: LinearProgressIndicator
    private lateinit var progressText: TextView

    private val driveConnect = DriveConnectController(this) { result ->
        when (result) {
            is DriveConnectController.Result.Connected -> {
                val existing = result.existing
                if (existing != null && existing.installId != app.cloudSync.installId) {
                    lifecycleScope.launch {
                        val local = app.repository.allPatients.first().size
                        CloudDialogs.askConflict(this@OnboardingActivity, "Google Drive", existing, local) { choice ->
                            when (choice) {
                                ConflictChoice.RESTORE_REPLACE -> runThenFinish { app.cloudSync.restore(replaceLocal = true) }
                                ConflictChoice.MERGE -> runThenFinish { app.cloudSync.restore(replaceLocal = false) }
                                ConflictChoice.OVERWRITE_CLOUD -> runThenFinish { app.cloudSync.syncNow(force = true) }
                            }
                        }
                    }
                } else {
                    finishOnboarding()
                }
            }
            is DriveConnectController.Result.Failed -> {
                setBusy(false)
                MaterialAlertDialogBuilder(this)
                    .setTitle("Couldn't connect Google Drive")
                    .setMessage("${result.message}\n\nYou can keep records on this phone for now and connect later from Storage & backup.")
                    .setPositiveButton("OK", null)
                    .show()
            }
            DriveConnectController.Result.Cancelled -> setBusy(false)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_onboarding)
        progress = findViewById(R.id.progress)
        progressText = findViewById(R.id.progress_text)

        findViewById<View>(R.id.option_drive).setOnClickListener {
            setBusy(true, "Connecting to Google Drive…")
            driveConnect.connect()
        }
        findViewById<View>(R.id.option_device).setOnClickListener { finishOnboarding() }

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                app.cloudSync.state.collect { s -> if (s.running) s.progress?.let { progressText.text = it } }
            }
        }
    }

    private fun runThenFinish(block: suspend () -> CloudSyncManager.Outcome) {
        setBusy(true, "Restoring your records…")
        lifecycleScope.launch {
            val outcome = block()
            setBusy(false)
            MaterialAlertDialogBuilder(this@OnboardingActivity)
                .setMessage(CloudDialogs.describe(outcome))
                .setPositiveButton("Continue") { _, _ -> finishOnboarding() }
                .setCancelable(false)
                .show()
        }
    }

    private fun setBusy(busy: Boolean, text: String? = null) {
        progress.visibility = if (busy) View.VISIBLE else View.GONE
        progressText.visibility = if (busy && text != null) View.VISIBLE else View.GONE
        text?.let { progressText.text = it }
        findViewById<View>(R.id.option_drive).isEnabled = !busy
        findViewById<View>(R.id.option_device).isEnabled = !busy
    }

    private fun finishOnboarding() {
        app.cloudSync.onboardingDone = true
        startActivity(Intent(this, HomeActivity::class.java))
        finish()
    }
}
