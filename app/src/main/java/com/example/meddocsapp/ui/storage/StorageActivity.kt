package com.example.meddocsapp.ui.storage

import android.net.Uri
import android.os.Bundle
import android.text.format.DateUtils
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.example.meddocsapp.BackupManager
import com.example.meddocsapp.MedDocsApplication
import com.example.meddocsapp.R
import com.example.meddocsapp.storage.CloudSyncManager
import com.example.meddocsapp.storage.CloudSyncState
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.google.android.material.snackbar.Snackbar
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Storage & backup: connect the user's own cloud storage (Google Drive first), see sync
 * status, resolve conflicts, and export/import backup files.
 */
class StorageActivity : AppCompatActivity() {

    private val app get() = application as MedDocsApplication
    private val cloudSync get() = app.cloudSync
    private val repository get() = app.repository

    private lateinit var root: View
    private lateinit var progressBar: LinearProgressIndicator
    private lateinit var connectCard: MaterialCardView
    private lateinit var connectedCard: MaterialCardView
    private lateinit var statusIcon: ImageView
    private lateinit var providerNameText: TextView
    private lateinit var accountText: TextView
    private lateinit var syncStatusText: TextView
    private lateinit var reauthBanner: View
    private lateinit var conflictBanner: View
    private lateinit var conflictText: TextView
    private lateinit var wifiOnlySwitch: MaterialSwitch
    private lateinit var syncNowButton: MaterialButton
    private lateinit var restoreCloudButton: MaterialButton
    private lateinit var exportButton: MaterialButton
    private lateinit var importButton: MaterialButton

    private var busy = false

    private val driveConnect = DriveConnectController(this) { result ->
        when (result) {
            is DriveConnectController.Result.Connected -> {
                val existing = result.existing
                if (existing != null && existing.installId != cloudSync.installId) {
                    lifecycleScope.launch { askConflict() }
                } else {
                    snack("Google Drive connected. Your records will sync automatically.")
                }
            }
            is DriveConnectController.Result.Failed -> showError("Couldn't connect Google Drive", result.message)
            DriveConnectController.Result.Cancelled -> Unit
        }
    }

    private val exportLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/zip")
    ) { uri -> uri?.let(::exportTo) }

    private val importLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri -> uri?.let(::confirmImport) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_storage)

        root = findViewById(android.R.id.content)
        val toolbar = findViewById<MaterialToolbar>(R.id.toolbar)
        setSupportActionBar(toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        toolbar.setNavigationOnClickListener { finish() }

        progressBar = findViewById(R.id.progress_bar)
        connectCard = findViewById(R.id.connect_card)
        connectedCard = findViewById(R.id.connected_card)
        statusIcon = findViewById(R.id.status_icon)
        providerNameText = findViewById(R.id.provider_name_text)
        accountText = findViewById(R.id.account_text)
        syncStatusText = findViewById(R.id.sync_status_text)
        reauthBanner = findViewById(R.id.reauth_banner)
        conflictBanner = findViewById(R.id.conflict_banner)
        conflictText = findViewById(R.id.conflict_text)
        wifiOnlySwitch = findViewById(R.id.wifi_only_switch)
        syncNowButton = findViewById(R.id.sync_now_button)
        restoreCloudButton = findViewById(R.id.restore_cloud_button)
        exportButton = findViewById(R.id.export_button)
        importButton = findViewById(R.id.import_button)

        findViewById<MaterialButton>(R.id.connect_drive_button).setOnClickListener { driveConnect.connect() }
        findViewById<MaterialButton>(R.id.reauth_button).setOnClickListener { driveConnect.connect() }
        findViewById<MaterialButton>(R.id.conflict_choose_button).setOnClickListener {
            lifecycleScope.launch { askConflict() }
        }
        findViewById<MaterialButton>(R.id.disconnect_button).setOnClickListener { confirmDisconnect() }
        syncNowButton.setOnClickListener { runCloud { cloudSync.syncNow() } }
        restoreCloudButton.setOnClickListener { lifecycleScope.launch { confirmCloudRestore() } }
        wifiOnlySwitch.setOnCheckedChangeListener { button, checked ->
            if (button.isPressed) cloudSync.setWifiOnly(checked)
        }
        exportButton.setOnClickListener { exportLauncher.launch(BackupManager.suggestedFileName()) }
        importButton.setOnClickListener {
            importLauncher.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream"))
        }

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                cloudSync.state.combine(repository.unsyncedFileCount) { s, pending -> s to pending }
                    .collect { (state, pending) -> render(state, pending) }
            }
        }
    }

    private fun render(state: CloudSyncState, pending: Int) {
        val running = state.running || busy
        progressBar.visibility = if (running) View.VISIBLE else View.GONE
        connectCard.visibility = if (state.connected) View.GONE else View.VISIBLE
        connectedCard.visibility = if (state.connected) View.VISIBLE else View.GONE
        exportButton.isEnabled = !running
        importButton.isEnabled = !running
        if (!state.connected) return

        providerNameText.text = state.providerName
        accountText.text = state.account ?: "Connected"
        accountText.visibility = View.VISIBLE
        wifiOnlySwitch.isChecked = state.wifiOnly
        reauthBanner.visibility = if (state.needsReauth) View.VISIBLE else View.GONE
        conflictBanner.visibility = if (state.conflict != null) View.VISIBLE else View.GONE
        state.conflict?.let {
            conflictText.text = "This ${state.providerName} already has MedDocs records: ${CloudDialogs.summary(this, it)} Nothing will sync until you choose what to keep."
        }
        syncNowButton.isEnabled = !running && !state.needsReauth && state.conflict == null
        restoreCloudButton.isEnabled = !running && !state.needsReauth

        val (iconRes, tint) = when {
            state.needsReauth || state.conflict != null -> R.drawable.ic_warning to R.color.statusWarning
            state.error != null -> R.drawable.ic_cloud_off to R.color.statusWarning
            running || pending > 0 -> R.drawable.ic_sync to R.color.md_onPrimaryContainer
            else -> R.drawable.ic_cloud_done to R.color.md_onPrimaryContainer
        }
        statusIcon.setImageResource(iconRes)
        statusIcon.imageTintList = ContextCompat.getColorStateList(this, tint)

        syncStatusText.text = when {
            running -> state.progress ?: "Syncing…"
            state.needsReauth -> "Paused: sign in needed"
            state.conflict != null -> "Paused: choose which records to keep"
            state.error != null -> state.error
            pending > 0 -> "$pending ${if (pending == 1) "document" else "documents"} waiting to upload"
            state.lastSyncAt > 0 -> "Up to date · synced ${DateUtils.getRelativeTimeSpanString(state.lastSyncAt)}"
            else -> "Connected · first sync pending"
        }
    }

    // ---------------------------------------------------------------- cloud actions

    private fun runCloud(block: suspend () -> CloudSyncManager.Outcome) {
        lifecycleScope.launch {
            busy = true
            render(cloudSync.state.value, 0)
            val outcome = try { block() } finally { busy = false }
            render(cloudSync.state.value, repository.unsyncedFileCount.first())
            when (outcome) {
                is CloudSyncManager.Outcome.Conflict -> askConflict()
                is CloudSyncManager.Outcome.Failed -> showError("Something went wrong", outcome.message)
                else -> snack(CloudDialogs.describe(outcome))
            }
        }
    }

    private suspend fun askConflict() {
        val remote = cloudSync.state.value.conflict ?: return
        val local = repository.allPatients.first().size
        CloudDialogs.askConflict(this, cloudSync.state.value.providerName ?: "cloud", remote, local) { choice ->
            when (choice) {
                ConflictChoice.RESTORE_REPLACE -> runCloud { cloudSync.restore(replaceLocal = true) }
                ConflictChoice.MERGE -> runCloud { cloudSync.restore(replaceLocal = false) }
                ConflictChoice.OVERWRITE_CLOUD -> runCloud { cloudSync.syncNow(force = true) }
            }
        }
    }

    private suspend fun confirmCloudRestore() {
        val provider = cloudSync.state.value.providerName ?: "cloud"
        val local = repository.allPatients.first().size
        if (local == 0) {
            runCloud { cloudSync.restore(replaceLocal = true) }
            return
        }
        MaterialAlertDialogBuilder(this)
            .setTitle("Restore from $provider")
            .setMessage("This phone has $local patients. Combine them with the $provider copy, or replace them?")
            .setPositiveButton("Combine") { _, _ -> runCloud { cloudSync.restore(replaceLocal = false) } }
            .setNeutralButton("Replace") { _, _ ->
                MaterialAlertDialogBuilder(this)
                    .setTitle("Replace this phone's records?")
                    .setMessage("The $local patients on this phone will be replaced by the $provider copy. This can't be undone.")
                    .setPositiveButton("Replace") { _, _ -> runCloud { cloudSync.restore(replaceLocal = true) } }
                    .setNegativeButton("Cancel", null)
                    .show()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun confirmDisconnect() {
        val provider = cloudSync.state.value.providerName ?: "storage"
        MaterialAlertDialogBuilder(this)
            .setTitle("Disconnect $provider?")
            .setMessage("MedDocs will stop backing up to $provider. Records already there stay in your account. You can delete the MedDocs folder yourself.")
            .setPositiveButton("Disconnect") { _, _ ->
                lifecycleScope.launch {
                    cloudSync.disconnect()
                    snack("$provider disconnected")
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    // ---------------------------------------------------------------- backup file

    private fun exportTo(uri: Uri) {
        lifecycleScope.launch {
            busy = true
            render(cloudSync.state.value, 0)
            val result = app.backupManager.exportToUri(uri, repository)
            busy = false
            render(cloudSync.state.value, repository.unsyncedFileCount.first())
            when (result) {
                is BackupManager.BackupResult.Success ->
                    snack("Backup saved: ${CloudDialogs.count(result.patientCount, "patient")}, ${CloudDialogs.count(result.fileCount, "document")}")
                is BackupManager.BackupResult.Error -> showError("Backup failed", result.message)
            }
        }
    }

    private fun confirmImport(uri: Uri) {
        lifecycleScope.launch {
            val meta = app.backupManager.readMetadata(uri)
            if (meta == null) {
                showError("Can't read this file", "Choose a MedDocs backup (.zip) file.")
                return@launch
            }
            val created = if (System.currentTimeMillis() - meta.createdAt < DateUtils.MINUTE_IN_MILLIS) "just now"
                else DateUtils.getRelativeTimeSpanString(meta.createdAt)
            MaterialAlertDialogBuilder(this@StorageActivity)
                .setTitle("Restore backup?")
                .setMessage("${CloudDialogs.count(meta.patientCount, "patient")} and ${CloudDialogs.count(meta.fileCount, "document")}, made $created.\n\nAdd them to the records on this phone, or replace them?")
                .setPositiveButton("Add") { _, _ -> importFrom(uri, clearExisting = false) }
                .setNeutralButton("Replace") { _, _ ->
                    MaterialAlertDialogBuilder(this@StorageActivity)
                        .setTitle("Replace all records?")
                        .setMessage("Every patient on this phone will be removed and replaced by the backup. This can't be undone.")
                        .setPositiveButton("Replace") { _, _ -> importFrom(uri, clearExisting = true) }
                        .setNegativeButton("Cancel", null)
                        .show()
                }
                .setNegativeButton("Cancel", null)
                .show()
        }
    }

    private fun importFrom(uri: Uri, clearExisting: Boolean) {
        lifecycleScope.launch {
            busy = true
            render(cloudSync.state.value, 0)
            val result = app.backupManager.restoreFromUri(uri, repository, clearExisting)
            busy = false
            render(cloudSync.state.value, repository.unsyncedFileCount.first())
            when (result) {
                is BackupManager.RestoreResult.Success ->
                    snack("Restored ${CloudDialogs.count(result.patientCount, "patient")} and ${CloudDialogs.count(result.fileCount, "document")}")
                is BackupManager.RestoreResult.Error -> showError("Restore failed", result.message)
            }
        }
    }

    // ---------------------------------------------------------------- helpers

    private fun snack(message: String) = Snackbar.make(root, message, Snackbar.LENGTH_LONG).show()

    private fun showError(title: String, message: String) {
        MaterialAlertDialogBuilder(this).setTitle(title).setMessage(message).setPositiveButton("OK", null).show()
    }
}
