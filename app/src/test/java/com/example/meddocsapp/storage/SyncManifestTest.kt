package com.example.meddocsapp.storage

import com.example.meddocsapp.Patient
import com.example.meddocsapp.PatientFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class SyncManifestTest {

    private val patient = Patient(
        id = 3, patientIdNumber = "MRN-1", name = "Zoë Müller", bedNumber = "12B", status = "Discharged",
        gender = "F", dob = "54", problem = "CAP", admissionDate = 10, dischargeDate = 20, tags = "icu,#copd", createdAt = 5
    )
    private val file = PatientFile(
        id = 7, patientId = 3, uri = "file:///x", mimeType = "application/pdf", fileName = "labs.pdf",
        size = 99, createdAt = 6, remoteId = "drive-id"
    )

    private fun expectIllegal(json: String): IllegalArgumentException {
        try {
            SyncManifest.fromJson(json)
        } catch (e: IllegalArgumentException) {
            return e
        }
        fail("Expected IllegalArgumentException for $json")
        throw AssertionError()
    }

    @Test
    fun `round trip keeps every field`() {
        val m = SyncManifest(installId = "i", appVersion = "1.2.0", deviceName = "Pixel", updatedAt = 77, patients = listOf(patient), files = listOf(file))
        assertEquals(m, SyncManifest.fromJson(m.toJson()))
    }

    @Test
    fun `new manifests use the current schema`() {
        val m = SyncManifest(installId = "i", appVersion = "1", deviceName = "d", updatedAt = 1, patients = emptyList(), files = emptyList())
        assertEquals(SyncManifest.CURRENT_SCHEMA, m.schema)
        assertTrue(m.toJson().contains("\"schema\":${SyncManifest.CURRENT_SCHEMA}"))
    }

    @Test
    fun `nullable patient fields survive`() {
        val bare = Patient(id = 1, name = "A", bedNumber = "1", status = "Active", createdAt = 1)
        val m = SyncManifest(installId = "i", appVersion = "1", deviceName = "d", updatedAt = 1, patients = listOf(bare), files = emptyList())
        val back = SyncManifest.fromJson(m.toJson()).patients.single()
        assertNull(back.gender)
        assertNull(back.admissionDate)
        assertEquals(bare, back)
    }

    @Test
    fun `newer schema is rejected with an update hint`() {
        val e = expectIllegal("""{"schema":${SyncManifest.CURRENT_SCHEMA + 1},"installId":"i","appVersion":"9","deviceName":"d","updatedAt":1,"patients":[],"files":[]}""")
        assertTrue(e.message!!.contains("newer version"))
    }

    @Test
    fun `garbage is rejected`() {
        expectIllegal("{ nope")
        expectIllegal("[1,2,3]")
    }

    @Test
    fun `empty input is rejected`() {
        expectIllegal("")
    }

    @Test
    fun `missing required parts are rejected`() {
        expectIllegal("""{"schema":1,"appVersion":"1","deviceName":"d","updatedAt":1,"patients":[],"files":[]}""")
        expectIllegal("""{"schema":1,"installId":"i","appVersion":"1","deviceName":"d","updatedAt":1,"files":[]}""")
        expectIllegal("""{"schema":1,"installId":"i","appVersion":"1","deviceName":"d","updatedAt":1,"patients":[]}""")
    }

    @Test
    fun `unknown fields from a compatible version are ignored`() {
        val m = SyncManifest.fromJson("""{"schema":1,"installId":"i","appVersion":"1","deviceName":"d","updatedAt":1,"patients":[],"files":[],"extra":{"x":1}}""")
        assertEquals("i", m.installId)
    }
}
