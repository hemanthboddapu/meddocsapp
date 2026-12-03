package com.example.meddocsapp

import com.google.gson.Gson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PatientBinPayloadTest {

    private val gson = Gson()
    private val patient = Patient(id = 4, name = "Ann", bedNumber = "2", status = "Active", tags = "icu", createdAt = 9)
    private val files = listOf(
        PatientFile(id = 1, patientId = 4, uri = "file:///a", mimeType = "image/jpeg", fileName = "a.jpg", size = 3, createdAt = 1, remoteId = "r1"),
        PatientFile(id = 2, patientId = 4, uri = "file:///b", mimeType = "application/pdf", fileName = "b.pdf", size = 4, createdAt = 2)
    )

    @Test
    fun `round trip keeps patient and files`() {
        val payload = PatientBinPayload(patient, files)
        assertEquals(payload, PatientBinPayload.decode(payload.encode(gson), gson))
    }

    @Test
    fun `patient without files round trips`() {
        val payload = PatientBinPayload(patient)
        assertEquals(payload, PatientBinPayload.decode(payload.encode()))
    }

    @Test
    fun `legacy items holding only the patient still decode`() {
        val legacy = gson.toJson(patient)
        val decoded = PatientBinPayload.decode(legacy, gson)
        assertEquals(patient, decoded.patient)
        assertTrue(decoded.files.isEmpty())
    }

    @Test
    fun `payload with a null files list decodes to empty`() {
        val json = """{"patient":${gson.toJson(patient)},"files":null}"""
        assertTrue(PatientBinPayload.decode(json, gson).files.isEmpty())
    }

    @Test
    fun `payload without a files key decodes to empty`() {
        val json = """{"patient":${gson.toJson(patient)}}"""
        assertTrue(PatientBinPayload.decode(json, gson).files.isEmpty())
    }

    @Test(expected = Exception::class)
    fun `garbage throws so the caller can skip it`() {
        PatientBinPayload.decode("not json", gson)
    }
}
