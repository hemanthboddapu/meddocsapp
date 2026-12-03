package com.example.meddocsapp.ui.storage

import android.content.Context
import android.text.format.DateUtils
import com.example.meddocsapp.storage.CloudSyncManager.Outcome
import com.example.meddocsapp.storage.SyncManifest
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/** Choices offered when the user's storage already holds another install's records. */
enum class ConflictChoice { RESTORE_REPLACE, MERGE, OVERWRITE_CLOUD }

object CloudDialogs {

    fun summary(context: Context, m: SyncManifest): String {
        val updated = DateUtils.getRelativeTimeSpanString(context, m.updatedAt, true)
        return "${count(m.patients.size, "patient")} and ${count(m.files.size, "document")} from ${m.deviceName}, last updated $updated."
    }

    /**
     * Ask what to do with existing cloud records. When this phone has no patients the
     * question collapses to "restore them?".
     */
    fun askConflict(
        context: Context,
        providerName: String,
        remote: SyncManifest,
        localPatientCount: Int,
        onChoice: (ConflictChoice) -> Unit
    ) {
        val found = "Your $providerName already has MedDocs records: ${summary(context, remote)}"
        if (localPatientCount == 0) {
            MaterialAlertDialogBuilder(context)
                .setTitle("Restore your records?")
                .setMessage("$found\n\nRestore them to this phone?")
                .setPositiveButton("Restore") { _, _ -> onChoice(ConflictChoice.RESTORE_REPLACE) }
                .setNeutralButton("Start fresh") { _, _ -> confirmOverwrite(context, providerName, onChoice) }
                .setNegativeButton("Not now", null)
                .show()
            return
        }
        MaterialAlertDialogBuilder(context)
            .setTitle("Records found in $providerName")
            .setMessage(
                "$found\n\nThis phone has $localPatientCount patients.\n\n" +
                    "• Combine: keep both sets (duplicates are skipped).\n" +
                    "• Use $providerName: replace this phone's records.\n" +
                    "• Keep this phone's: replace the $providerName copy."
            )
            .setPositiveButton("Combine") { _, _ -> onChoice(ConflictChoice.MERGE) }
            .setNegativeButton("Use $providerName") { _, _ -> confirmReplaceLocal(context, providerName, localPatientCount, onChoice) }
            .setNeutralButton("Keep this phone's") { _, _ -> confirmOverwrite(context, providerName, onChoice) }
            .show()
    }

    private fun confirmReplaceLocal(context: Context, providerName: String, count: Int, onChoice: (ConflictChoice) -> Unit) {
        MaterialAlertDialogBuilder(context)
            .setTitle("Replace this phone's records?")
            .setMessage("The $count patients on this phone will be replaced by the records in $providerName. This can't be undone.")
            .setPositiveButton("Replace") { _, _ -> onChoice(ConflictChoice.RESTORE_REPLACE) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun confirmOverwrite(context: Context, providerName: String, onChoice: (ConflictChoice) -> Unit) {
        MaterialAlertDialogBuilder(context)
            .setTitle("Replace the $providerName copy?")
            .setMessage("The records currently in $providerName will be replaced by this phone's records. Replaced documents go to your $providerName trash, where you can recover them for 30 days.")
            .setPositiveButton("Replace") { _, _ -> onChoice(ConflictChoice.OVERWRITE_CLOUD) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /** Short, human message for the result of a sync or restore. */
    /** "1 patient", "3 patients" */
    fun count(n: Int, noun: String) = if (n == 1) "1 $noun" else "$n ${noun}s"

    fun describe(outcome: Outcome): String = when (outcome) {
        is Outcome.Synced -> buildString {
            append("Synced")
            if (outcome.report.uploaded > 0) append(" · ${outcome.report.uploaded} uploaded")
            if (outcome.report.failed > 0) append(" · ${outcome.report.failed} will retry")
        }
        is Outcome.Restored -> buildString {
            append("Restored ${count(outcome.report.patientsRestored, "patient")} and ${count(outcome.report.filesRestored, "document")}")
            if (outcome.report.filesMissing > 0) {
                val missing = outcome.report.filesMissing
                append(" (${count(missing, "document")} ${if (missing == 1) "was" else "were"} not found)")
            }
        }
        Outcome.NotConnected -> "No storage connected"
        Outcome.NeedsReauth -> "Sign in to your storage again to continue"
        is Outcome.Conflict -> "Choose which records to keep"
        is Outcome.Transient -> outcome.message
        is Outcome.Failed -> outcome.message
    }
}
