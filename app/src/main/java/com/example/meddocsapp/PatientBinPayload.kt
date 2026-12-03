package com.example.meddocsapp

import com.google.gson.Gson
import com.google.gson.JsonParser

/**
 * What the recycle bin stores for a deleted patient: the patient plus the files
 * that were attached to them, so restoring brings the documents back too.
 *
 * Older app versions stored only the [Patient] JSON; [decode] reads both formats.
 */
data class PatientBinPayload(
    val patient: Patient,
    val files: List<PatientFile> = emptyList()
) {
    fun encode(gson: Gson = Gson()): String = gson.toJson(this)

    companion object {
        fun decode(json: String, gson: Gson = Gson()): PatientBinPayload {
            val obj = JsonParser.parseString(json).asJsonObject
            return if (obj.has("patient") && obj.get("patient").isJsonObject) {
                gson.fromJson(json, PatientBinPayload::class.java)
                    .let { it.copy(files = it.files ?: emptyList()) }
            } else {
                PatientBinPayload(gson.fromJson(json, Patient::class.java), emptyList())
            }
        }
    }
}
