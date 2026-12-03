package com.example.meddocsapp

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

/** Pure formatting helpers for patient summaries (unit-tested). */
object PatientFormat {

    private const val DAY_MS = 24 * 60 * 60 * 1000L

    /**
     * Day of stay, counting the admission day as Day 1. Null without an admission date
     * or when the admission date is in the future.
     */
    fun dayOfStay(admissionDate: Long?, now: Long = System.currentTimeMillis()): Int? {
        if (admissionDate == null || admissionDate > now) return null
        return (TimeUnit.MILLISECONDS.toDays(now - admissionDate) + 1).toInt()
    }

    /** Two-line summary for the patient list. */
    fun listDetails(patient: Patient, now: Long = System.currentTimeMillis(), locale: Locale = Locale.getDefault()): String {
        val line1 = buildString {
            append("Bed ${patient.bedNumber}")
            if (patient.patientIdNumber.isNotBlank()) append(" · ${patient.patientIdNumber}")
        }
        val date = SimpleDateFormat("d MMM", locale)
        val stay = if (patient.status == "Discharged") {
            patient.dischargeDate?.let { "Discharged ${date.format(Date(it))}" }
        } else {
            dayOfStay(patient.admissionDate, now)?.let { "Day $it" }
        }
        val line2 = listOfNotNull(stay, patient.problem?.trim()?.takeIf { it.isNotEmpty() }).joinToString(" · ")
        return if (line2.isEmpty()) line1 else "$line1\n$line2"
    }

    /** Tags as display chips text: "#a  #b". Accepts "a, #b ,c". */
    fun tagLine(tags: String?): String =
        parseTags(tags).joinToString("  ") { "#$it" }

    fun parseTags(tags: String?): List<String> =
        tags?.split(",")?.map { it.trim().removePrefix("#").trim() }?.filter { it.isNotEmpty() }.orEmpty()

    /** "jOHN   doe" -> "John Doe" */
    fun titleCase(input: String, locale: Locale = Locale.getDefault()): String =
        input.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }.joinToString(" ") { w ->
            w.lowercase(locale).replaceFirstChar { it.titlecase(locale) }
        }

    /** Label/value rows for the patient detail header; blank values are skipped. */
    fun infoRows(
        p: Patient,
        dateFormat: SimpleDateFormat,
        now: Long = System.currentTimeMillis()
    ): List<Pair<String, String>> = buildList {
        val ageGender = listOfNotNull(p.dob?.trim()?.takeIf { it.isNotEmpty() }, p.gender?.trim()?.takeIf { it.isNotEmpty() })
        if (ageGender.isNotEmpty()) add("Age / sex" to ageGender.joinToString(" · "))
        p.problem?.trim()?.takeIf { it.isNotEmpty() }?.let { add("Diagnosis" to it) }
        p.admissionDate?.let { adm ->
            val day = if (p.status != "Discharged") dayOfStay(adm, now)?.let { " (day $it)" } ?: "" else ""
            add("Admitted" to dateFormat.format(Date(adm)) + day)
        }
        p.dischargeDate?.takeIf { p.status == "Discharged" }?.let { add("Discharged" to dateFormat.format(Date(it))) }
        tagLine(p.tags).takeIf { it.isNotEmpty() }?.let { add("Tags" to it) }
    }
}
