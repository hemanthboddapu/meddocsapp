package com.example.meddocsapp.storage

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.meddocsapp.FakePatientFileDao
import com.example.meddocsapp.PatientFile
import com.example.meddocsapp.storage.drive.GoogleDriveProvider
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

@RunWith(RobolectricTestRunner::class)
class CloudSyncManagerTest {

    class RecordingScheduler : SyncScheduler {
        val requests = mutableListOf<Pair<Boolean, Boolean>>()
        val periodic = mutableListOf<Boolean>()
        var cancelled = 0
        override fun requestSync(wifiOnly: Boolean, immediate: Boolean) { requests += wifiOnly to immediate }
        override fun schedulePeriodic(wifiOnly: Boolean) { periodic += wifiOnly }
        override fun cancelAll() { cancelled++ }
    }

    private lateinit var context: Context
    private lateinit var cloud: FakeCloudProvider
    private lateinit var data: FakeSyncDataSource
    private lateinit var fileDao: FakePatientFileDao
    private lateinit var scheduler: RecordingScheduler
    private lateinit var manager: CloudSyncManager

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        cloud = FakeCloudProvider()
        data = FakeSyncDataSource()
        fileDao = FakePatientFileDao()
        scheduler = RecordingScheduler()
        manager = newManager()
    }

    private fun newManager() = CloudSyncManager(context, data, fileDao, scheduler) { id ->
        if (id == GoogleDriveProvider.ID) cloud else null
    }

    private fun foreignManifest() = SyncManifest(
        installId = "someone-else", appVersion = "1.0", deviceName = "Old Phone",
        updatedAt = 1, patients = emptyList(), files = emptyList()
    ).toJson()

    private fun addDoc() {
        val p = data.addPatient("Ann")
        data.addFile(p, File(context.filesDir, "a.jpg").apply { writeText("x") }, "a.jpg")
    }

    // ---------------------------------------------------------------- connection

    @Test
    fun `starts disconnected`() {
        val s = manager.state.value
        assertFalse(s.connected)
        assertNull(s.providerName)
        assertFalse(s.running)
    }

    @Test
    fun `connecting to an empty Drive schedules syncs`() = runTest {
        val remote = manager.onGoogleDriveConnected()

        assertNull(remote)
        val s = manager.state.value
        assertTrue(s.connected)
        assertEquals("Google Drive", s.providerName)
        assertEquals("user@example.test", s.account)
        assertEquals(listOf(false), scheduler.periodic)
        assertEquals(listOf(false to true), scheduler.requests)
    }

    @Test
    fun `connecting to a Drive with another phone's data asks the user`() = runTest {
        cloud.manifest = foreignManifest()

        val remote = manager.onGoogleDriveConnected()

        assertEquals("someone-else", remote!!.installId)
        assertEquals("Old Phone", manager.state.value.conflict!!.deviceName)
        assertTrue(scheduler.requests.isEmpty())
    }

    @Test
    fun `reconnecting to our own data just syncs`() = runTest {
        cloud.manifest = SyncManifest(
            installId = manager.installId, appVersion = "1", deviceName = "d", updatedAt = 1,
            patients = emptyList(), files = emptyList()
        ).toJson()

        manager.onGoogleDriveConnected()

        assertNull(manager.state.value.conflict)
        assertEquals(1, scheduler.requests.size)
    }

    @Test
    fun `connection survives an unreadable account label or manifest`() = runTest {
        cloud.account = null
        cloud.readManifestFailure = TransientException()

        assertNull(manager.onGoogleDriveConnected())

        assertTrue(manager.state.value.connected)
        assertNull(manager.state.value.account)
    }

    @Test
    fun `connection is remembered across app restarts`() = runTest {
        manager.onGoogleDriveConnected()
        manager.syncNow()

        val restarted = newManager().state.value
        assertTrue(restarted.connected)
        assertEquals("user@example.test", restarted.account)
        assertTrue(restarted.lastSyncAt > 0)
    }

    @Test
    fun `disconnect stops syncing and forgets cloud copies`() = runTest {
        manager.onGoogleDriveConnected()
        fileDao.insert(PatientFile(patientId = 1, uri = "u", mimeType = "m", fileName = "f", size = 1, createdAt = 1, remoteId = "r"))

        manager.disconnect()

        assertFalse(manager.state.value.connected)
        assertEquals(1, scheduler.cancelled)
        assertNull(fileDao.insertedFiles.single().remoteId)
        assertFalse(newManager().state.value.connected)
        assertEquals(CloudSyncManager.Outcome.NotConnected, manager.syncNow())
    }

    @Test
    fun `disconnect keeps the user's data in their storage`() = runTest {
        addDoc()
        manager.onGoogleDriveConnected()
        manager.syncNow()
        val blobs = cloud.blobs.size

        manager.disconnect()

        assertEquals(blobs, cloud.blobs.size)
        assertNotNull(cloud.manifest)
    }

    // ---------------------------------------------------------------- requestSync

    @Test
    fun `requestSync does nothing when disconnected`() {
        manager.requestSync()
        assertTrue(scheduler.requests.isEmpty())
    }

    @Test
    fun `requestSync passes the wifi preference`() = runTest {
        manager.onGoogleDriveConnected()
        manager.setWifiOnly(true)
        manager.requestSync()
        assertEquals(true to false, scheduler.requests.last())
    }

    @Test
    fun `wifi preference reschedules the periodic sync and persists`() = runTest {
        manager.setWifiOnly(true)
        assertTrue(scheduler.periodic.isEmpty()) // not connected yet
        manager.onGoogleDriveConnected()
        assertEquals(true, scheduler.periodic.last())
        manager.setWifiOnly(false)
        assertEquals(false, scheduler.periodic.last())
        assertFalse(newManager().state.value.wifiOnly)
    }

    // ---------------------------------------------------------------- outcomes

    @Test
    fun `successful sync updates the state`() = runTest {
        addDoc()
        manager.onGoogleDriveConnected()

        val outcome = manager.syncNow()

        assertTrue(outcome is CloudSyncManager.Outcome.Synced)
        assertEquals(1, (outcome as CloudSyncManager.Outcome.Synced).report.uploaded)
        val s = manager.state.value
        assertFalse(s.running)
        assertNull(s.progress)
        assertNull(s.error)
        assertTrue(s.lastSyncAt > 0)
    }

    @Test
    fun `sync without storage reports not connected`() = runTest {
        assertEquals(CloudSyncManager.Outcome.NotConnected, manager.syncNow())
        assertEquals(CloudSyncManager.Outcome.NotConnected, manager.restore(replaceLocal = false))
    }

    @Test
    fun `conflict blocks background syncs until resolved`() = runTest {
        manager.onGoogleDriveConnected()
        cloud.manifest = foreignManifest()

        val outcome = manager.syncNow()

        assertTrue(outcome is CloudSyncManager.Outcome.Conflict)
        assertNotNull(manager.state.value.conflict)
        val before = scheduler.requests.size
        manager.requestSync()
        assertEquals(before, scheduler.requests.size)

        assertTrue(manager.syncNow(force = true) is CloudSyncManager.Outcome.Synced)
        assertNull(manager.state.value.conflict)
        manager.requestSync()
        assertEquals(before + 1, scheduler.requests.size)
    }

    @Test
    fun `revoked access asks the user to sign in again`() = runTest {
        addDoc()
        manager.onGoogleDriveConnected()
        cloud.uploadFailures["a.jpg"] = CloudAuthException("revoked")

        assertEquals(CloudSyncManager.Outcome.NeedsReauth, manager.syncNow())

        assertTrue(manager.state.value.needsReauth)
        assertTrue(newManager().state.value.needsReauth)
        val before = scheduler.requests.size
        manager.requestSync()
        assertEquals(before, scheduler.requests.size)
    }

    @Test
    fun `reconnecting clears the sign-in prompt`() = runTest {
        addDoc()
        manager.onGoogleDriveConnected()
        cloud.uploadFailures["a.jpg"] = CloudAuthException("revoked")
        manager.syncNow()
        cloud.uploadFailures.clear()

        manager.onGoogleDriveConnected()

        assertFalse(manager.state.value.needsReauth)
        assertNull(manager.state.value.error)
    }

    @Test
    fun `full storage is a failure with a message`() = runTest {
        addDoc()
        manager.onGoogleDriveConnected()
        cloud.uploadFailures["a.jpg"] = CloudQuotaException("Your Google Drive is full")

        val outcome = manager.syncNow()

        assertEquals(CloudSyncManager.Outcome.Failed("Your Google Drive is full"), outcome)
        assertEquals("Your Google Drive is full", manager.state.value.error)
    }

    @Test
    fun `network problems are transient`() = runTest {
        manager.onGoogleDriveConnected()
        cloud.readManifestFailure = TransientException()

        val outcome = manager.syncNow()

        assertTrue(outcome is CloudSyncManager.Outcome.Transient)
        assertEquals("Couldn't reach Fake Cloud. Will retry.", manager.state.value.error)
        assertFalse(manager.state.value.running)
    }

    @Test
    fun `provider errors are failures`() = runTest {
        manager.onGoogleDriveConnected()
        cloud.readManifestFailure = CloudProviderException(400, "Bad request")
        assertEquals(CloudSyncManager.Outcome.Failed("Bad request"), manager.syncNow())
    }

    @Test
    fun `unreadable cloud data is a failure`() = runTest {
        manager.onGoogleDriveConnected()
        cloud.manifest = "{broken"
        assertTrue(manager.syncNow() is CloudSyncManager.Outcome.Failed)
    }

    @Test
    fun `a later success clears the last error`() = runTest {
        manager.onGoogleDriveConnected()
        cloud.readManifestFailure = TransientException()
        manager.syncNow()
        cloud.readManifestFailure = null

        manager.syncNow()

        assertNull(manager.state.value.error)
        assertNull(newManager().state.value.error)
    }

    @Test
    fun `restore with no cloud data fails`() = runTest {
        manager.onGoogleDriveConnected()
        cloud.manifest = null
        assertTrue(manager.restore(replaceLocal = false) is CloudSyncManager.Outcome.Failed)
    }

    @Test
    fun `restore brings data back and resolves the conflict`() = runTest {
        val r = cloud.putBlob("doc")
        cloud.manifest = SyncManifest(
            installId = "someone-else", appVersion = "1", deviceName = "Old", updatedAt = 1,
            patients = listOf(com.example.meddocsapp.Patient(id = 5, name = "Ann", bedNumber = "1", status = "Active")),
            files = listOf(PatientFile(id = 1, patientId = 5, uri = "", mimeType = "image/jpeg", fileName = "a.jpg", size = 3, createdAt = 1, remoteId = r))
        ).toJson()
        manager.onGoogleDriveConnected()
        assertNotNull(manager.state.value.conflict)

        val outcome = manager.restore(replaceLocal = true)

        assertTrue(outcome is CloudSyncManager.Outcome.Restored)
        assertEquals(1, (outcome as CloudSyncManager.Outcome.Restored).report.filesRestored)
        assertNull(manager.state.value.conflict)
        assertEquals(manager.installId, cloud.manifestObj().installId)
        assertEquals(listOf("Ann"), data.patientList.map { it.name })
    }

    // ---------------------------------------------------------------- identity

    @Test
    fun `install id is stable`() {
        val id = manager.installId
        assertEquals(id, manager.installId)
        assertEquals(id, newManager().installId)
        assertTrue(id.length >= 32)
    }

    @Test
    fun `onboarding flag persists`() {
        assertFalse(manager.onboardingDone)
        manager.onboardingDone = true
        assertTrue(newManager().onboardingDone)
    }
}
