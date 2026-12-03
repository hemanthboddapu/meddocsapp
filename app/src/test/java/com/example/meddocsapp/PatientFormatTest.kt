package com.example.meddocsapp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

class PatientFormatTest {

    private val hour = 60 * 60 * 1000L
    private val day = 24 * hour

    private fun date(y: Int, m: Int, d: Int, h: Int = 9): Long =
        Calendar.getInstance().apply { clear(); set(y, m - 1, d, h, 0) }.timeInMillis

    private fun patient(
        status: String = "Active",
        admission: Long? = null,
        discharge: Long? = null,
        problem: String? = null,
        idNumber: String = "",
        tags: String? = null,
        dob: String? = null,
        gender: String? = null
    ) = Patient(
        name = "Ann", bedNumber = "12", status = status, patientIdNumber = idNumber,
        admissionDate = admission, dischargeDate = discharge, problem = problem, tags = tags, dob = dob, gender = gender
    )

    // ---------------------------------------------------------------- dayOfStay

    @Test
    fun `admission day is day 1`() {
        val adm = date(2026, 3, 1)
        assertEquals(1, PatientFormat.dayOfStay(adm, adm))
        assertEquals(1, PatientFormat.dayOfStay(adm, adm + 23 * hour))
    }

    @Test
    fun `day count increases every 24 hours`() {
        val adm = date(2026, 3, 1)
        assertEquals(2, PatientFormat.dayOfStay(adm, adm + day))
        assertEquals(11, PatientFormat.dayOfStay(adm, adm + 10 * day + hour))
    }

    @Test
    fun `no admission date or a future one gives no day`() {
        assertNull(PatientFormat.dayOfStay(null, 0))
        assertNull(PatientFormat.dayOfStay(1000, 999))
    }

    // ---------------------------------------------------------------- listDetails

    @Test
    fun `bed only`() {
        assertEquals("Bed 12", PatientFormat.listDetails(patient(), 0, Locale.US))
    }

    @Test
    fun `bed and hospital id`() {
        assertEquals("Bed 12 · MRN9", PatientFormat.listDetails(patient(idNumber = "MRN9"), 0, Locale.US))
    }

    @Test
    fun `blank hospital id is hidden`() {
        assertEquals("Bed 12", PatientFormat.listDetails(patient(idNumber = "  "), 0, Locale.US))
    }

    @Test
    fun `active patient shows day of stay and problem`() {
        val adm = date(2026, 3, 1)
        assertEquals(
            "Bed 12\nDay 3 · Sepsis",
            PatientFormat.listDetails(patient(admission = adm, problem = "  Sepsis "), adm + 2 * day, Locale.US)
        )
    }

    @Test
    fun `discharged patient shows discharge date instead of day`() {
        val adm = date(2026, 3, 1)
        val dis = date(2026, 3, 5)
        assertEquals(
            "Bed 12\nDischarged 5 Mar",
            PatientFormat.listDetails(patient(status = "Discharged", admission = adm, discharge = dis), dis + day, Locale.US)
        )
    }

    @Test
    fun `discharged without a date shows just the problem`() {
        assertEquals("Bed 12\nCOPD", PatientFormat.listDetails(patient(status = "Discharged", problem = "COPD"), 0, Locale.US))
    }

    @Test
    fun `blank problem is ignored`() {
        val adm = date(2026, 3, 1)
        assertEquals("Bed 12\nDay 1", PatientFormat.listDetails(patient(admission = adm, problem = "   "), adm, Locale.US))
    }

    // ---------------------------------------------------------------- tags

    @Test
    fun `tags are parsed from comma lists with or without hashes`() {
        assertEquals(listOf("icu", "copd", "follow up"), PatientFormat.parseTags(" icu, #copd ,, # follow up "))
    }

    @Test
    fun `empty and null tags parse to nothing`() {
        assertTrue(PatientFormat.parseTags(null).isEmpty())
        assertTrue(PatientFormat.parseTags("").isEmpty())
        assertTrue(PatientFormat.parseTags(" , #, ").isEmpty())
    }

    @Test
    fun `tag line prefixes hashes`() {
        assertEquals("#icu  #copd", PatientFormat.tagLine("icu,#copd"))
        assertEquals("", PatientFormat.tagLine(null))
    }

    // ---------------------------------------------------------------- titleCase

    @Test
    fun `title case normalises spacing and case`() {
        assertEquals("John Doe", PatientFormat.titleCase("  jOHN    doe ", Locale.US))
        assertEquals("Ann", PatientFormat.titleCase("ann", Locale.US))
        assertEquals("", PatientFormat.titleCase("   ", Locale.US))
    }

    @Test
    fun `title case keeps hyphenated and apostrophe names readable`() {
        assertEquals("O'neil Smith-jones", PatientFormat.titleCase("o'neil smith-jones", Locale.US))
    }

    // ---------------------------------------------------------------- infoRows

    private val fmt = SimpleDateFormat("d MMM yyyy", Locale.US)

    @Test
    fun `info rows for a full active record`() {
        val adm = date(2026, 3, 1)
        val rows = PatientFormat.infoRows(
            patient(admission = adm, problem = "CAP", tags = "icu", dob = "54", gender = "F"),
            fmt, adm + 4 * day
        )
        assertEquals(
            listOf(
                "Age / sex" to "54 · F",
                "Diagnosis" to "CAP",
                "Admitted" to "1 Mar 2026 (day 5)",
                "Tags" to "#icu"
            ),
            rows
        )
    }

    @Test
    fun `discharged record shows discharge and no day count`() {
        val adm = date(2026, 3, 1)
        val dis = date(2026, 3, 9)
        val rows = PatientFormat.infoRows(patient(status = "Discharged", admission = adm, discharge = dis), fmt, dis)
        assertEquals(listOf("Admitted" to "1 Mar 2026", "Discharged" to "9 Mar 2026"), rows)
    }

    @Test
    fun `discharge date is hidden while still active`() {
        val rows = PatientFormat.infoRows(patient(discharge = date(2026, 3, 9)), fmt, date(2026, 3, 10))
        assertTrue(rows.isEmpty())
    }

    @Test
    fun `age without sex and sex without age`() {
        assertEquals(listOf("Age / sex" to "54"), PatientFormat.infoRows(patient(dob = "54", gender = " "), fmt))
        assertEquals(listOf("Age / sex" to "M"), PatientFormat.infoRows(patient(gender = "M"), fmt))
    }

    @Test
    fun `future admission shows date without a day`() {
        val adm = date(2026, 4, 1)
        assertEquals(listOf("Admitted" to "1 Apr 2026"), PatientFormat.infoRows(patient(admission = adm), fmt, adm - day))
    }
}
