package com.example.meddocsapp.storage

import com.example.meddocsapp.Patient
import com.example.meddocsapp.PatientFile
import com.google.gson.Gson
import com.google.gson.GsonBuilder

/**
 * The index MedDocs keeps in the user's storage. Document contents live in separate blobs;
 * [files] point at them through [PatientFile.remoteId].
 *
 * @property installId Random ID of the app install that last wrote this manifest. A different
 *   install finding someone else's manifest must ask the user before overwriting it.
 */
data class SyncManifest(
    val schema: Int = CURRENT_SCHEMA,
    val installId: String,
    val appVersion: String,
    val deviceName: String,
    val updatedAt: Long,
    val patients: List<Patient>,
    val files: List<PatientFile>
) {
    fun toJson(): String = gson.toJson(this)

    companion object {
        const val CURRENT_SCHEMA = 1
        private val gson: Gson = GsonBuilder().create()

        /** @throws IllegalArgumentException if the JSON is not a manifest this version understands */
        fun fromJson(json: String): SyncManifest {
            val m = try {
                gson.fromJson(json, SyncManifest::class.java)
            } catch (e: Exception) {
                throw IllegalArgumentException("Unreadable MedDocs manifest", e)
            } ?: throw IllegalArgumentException("Empty MedDocs manifest")
            @Suppress("SENSELESS_COMPARISON")
            require(m.installId != null && m.patients != null && m.files != null) { "Incomplete MedDocs manifest" }
            require(m.schema <= CURRENT_SCHEMA) {
                "This backup was made by a newer version of MedDocs. Update the app to restore it."
            }
            return m
        }
    }
}
