package com.example.meddocsapp.storage

import com.example.meddocsapp.FakeRecycleBinDao
import com.example.meddocsapp.Patient
import com.example.meddocsapp.PatientBinPayload
import com.example.meddocsapp.PatientFile
import com.example.meddocsapp.RecycleBinItem
import com.example.meddocsapp.linkedDaos
import com.example.meddocsapp.storage.CloudSyncManager.Outcome
import com.example.meddocsapp.ui.storage.CloudDialogs
import com.google.gson.Gson
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RoomSyncDataSourceTest {

    private val gson = Gson()
    private val daos = linkedDaos()
    private val patientDao = daos.first
    private val fileDao = daos.second
    private val binDao = FakeRecycleBinDao()
    private val source = RoomSyncDataSource(patientDao, fileDao, binDao, gson)

    private fun file(id: Long, pid: Long, remote: String?) =
        PatientFile(id = id, patientId = pid, uri = "u$id", mimeType = "m", fileName = "f$id", size = 1, createdAt = 1, remoteId = remote)

    @Test
    fun `binned files come from both file and patient items`() = runTest {
        binDao.insert(RecycleBinItem(itemType = "file", originalId = 1, itemData = gson.toJson(file(1, 1, "r1"))))
        binDao.insert(RecycleBinItem(
            itemType = "patient", originalId = 2,
            itemData = PatientBinPayload(Patient(id = 2, name = "A", bedNumber = "1", status = "Active"), listOf(file(2, 2, "r2"), file(3, 2, null))).encode(gson)
        ))

        assertEquals(setOf("r1", "r2", null), source.binnedFiles().map { it.remoteId }.toSet())
    }

    @Test
    fun `unreadable or unknown bin items are skipped`() = runTest {
        binDao.insert(RecycleBinItem(itemType = "patient", originalId = 1, itemData = "nope"))
        binDao.insert(RecycleBinItem(itemType = "other", originalId = 2, itemData = "{}"))
        binDao.insert(RecycleBinItem(itemType = "file", originalId = 3, itemData = gson.toJson(file(3, 1, "r3"))))

        assertEquals(listOf("r3"), source.binnedFiles().map { it.remoteId })
    }

    @Test
    fun `legacy patient bin items hold no files`() = runTest {
        binDao.insert(RecycleBinItem(itemType = "patient", originalId = 1, itemData = gson.toJson(Patient(id = 1, name = "A", bedNumber = "1", status = "Active"))))
        assertTrue(source.binnedFiles().isEmpty())
    }

    @Test
    fun `inserts return ids and setRemoteId records the cloud copy`() = runTest {
        val pid = source.insertPatient(Patient(name = "A", bedNumber = "1", status = "Active"))
        val fid = source.insertFile(file(0, pid, null))

        source.setRemoteId(fid, "r9")

        assertEquals("r9", source.files().single().remoteId)
        assertEquals(pid, source.patients().single().id)
    }

    @Test
    fun `deleteAllPatients removes patients and their files`() = runTest {
        val a = source.insertPatient(Patient(name = "A", bedNumber = "1", status = "Active"))
        val b = source.insertPatient(Patient(name = "B", bedNumber = "2", status = "Active"))
        source.insertFile(file(0, a, null))
        source.insertFile(file(0, b, null))

        source.deleteAllPatients()

        assertTrue(source.patients().isEmpty())
        assertTrue(source.files().isEmpty())
    }
}

class CloudDialogsDescribeTest {

    @Test
    fun `sync summary mentions uploads and retries only when present`() {
        assertEquals("Synced", CloudDialogs.describe(Outcome.Synced(CloudSyncEngine.SyncReport(0, 0, 0, 0, 1, 1))))
        assertEquals("Synced · 3 uploaded", CloudDialogs.describe(Outcome.Synced(CloudSyncEngine.SyncReport(3, 0, 0, 0, 1, 3))))
        assertEquals("Synced · 2 uploaded · 1 will retry", CloudDialogs.describe(Outcome.Synced(CloudSyncEngine.SyncReport(2, 1, 0, 0, 1, 3))))
    }

    @Test
    fun `restore summary mentions missing documents`() {
        assertEquals("Restored 2 patients and 5 documents", CloudDialogs.describe(Outcome.Restored(CloudSyncEngine.RestoreReport(2, 0, 5, 0))))
        assertEquals(
            "Restored 2 patients and 4 documents (1 document was not found)",
            CloudDialogs.describe(Outcome.Restored(CloudSyncEngine.RestoreReport(2, 0, 4, 1)))
        )
    }

    @Test
    fun `restore summary uses singular forms`() {
        assertEquals(
            "Restored 1 patient and 1 document (2 documents were not found)",
            CloudDialogs.describe(Outcome.Restored(CloudSyncEngine.RestoreReport(1, 0, 1, 2)))
        )
    }

    @Test
    fun `other outcomes`() {
        assertEquals("No storage connected", CloudDialogs.describe(Outcome.NotConnected))
        assertEquals("Sign in to your storage again to continue", CloudDialogs.describe(Outcome.NeedsReauth))
        assertEquals("Offline", CloudDialogs.describe(Outcome.Transient("Offline")))
        assertEquals("Broken", CloudDialogs.describe(Outcome.Failed("Broken")))
        val m = SyncManifest(installId = "i", appVersion = "1", deviceName = "d", updatedAt = 1, patients = emptyList(), files = emptyList())
        assertEquals("Choose which records to keep", CloudDialogs.describe(Outcome.Conflict(m)))
    }

    @Test
    fun `state is connected only with a provider`() {
        assertEquals(false, CloudSyncState().connected)
        assertEquals(true, CloudSyncState(providerId = "x").connected)
        assertNull(CloudSyncState().conflict)
    }
}
