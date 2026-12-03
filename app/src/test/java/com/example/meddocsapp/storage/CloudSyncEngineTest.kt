package com.example.meddocsapp.storage

import com.example.meddocsapp.Patient
import com.example.meddocsapp.PatientFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class CloudSyncEngineTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var cloud: FakeCloudProvider
    private lateinit var data: FakeSyncDataSource
    private lateinit var filesDir: File
    private var now = 1_700_000_000_000L

    @Before
    fun setUp() {
        cloud = FakeCloudProvider()
        data = FakeSyncDataSource()
        filesDir = tmp.newFolder("files")
    }

    private fun engine(installId: String = "install-A", dir: File = filesDir, source: SyncDataSource = data) =
        CloudSyncEngine(cloud, source, dir, installId, "1.2.0", "Test Phone") { now }

    private fun localDoc(name: String, content: String = "content of $name"): File =
        File(filesDir, name).apply { writeText(content) }

    private fun otherInstallManifest(patients: List<Patient> = emptyList(), files: List<PatientFile> = emptyList()) =
        SyncManifest(
            installId = "install-B", appVersion = "1.0", deviceName = "Old Phone",
            updatedAt = 42L, patients = patients, files = files
        ).toJson()

    private suspend fun expectThrows(block: suspend () -> Unit): Throwable {
        try {
            block()
        } catch (t: Throwable) {
            return t
        }
        fail("Expected an exception")
        throw AssertionError()
    }

    // ------------------------------------------------------------------ sync

    @Test
    fun `first sync uploads every document and writes a manifest`() = runTest {
        val p = data.addPatient("Ann")
        data.addFile(p, localDoc("a.jpg"), "a.jpg")
        data.addFile(p, localDoc("b.pdf"), "b.pdf")

        val report = engine().sync()

        assertEquals(2, report.uploaded)
        assertEquals(0, report.failed)
        assertEquals(0, report.missingLocally)
        assertEquals(0, report.trashed)
        assertEquals(1, report.patients)
        assertEquals(2, report.files)
        assertTrue(data.fileList.all { it.remoteId != null })
        assertEquals("content of a.jpg", String(cloud.blobs[data.fileList[0].remoteId]!!))

        val m = cloud.manifestObj()
        assertEquals("install-A", m.installId)
        assertEquals("1.2.0", m.appVersion)
        assertEquals("Test Phone", m.deviceName)
        assertEquals(now, m.updatedAt)
        assertEquals(listOf("Ann"), m.patients.map { it.name })
        assertEquals(data.fileList.map { it.remoteId }, m.files.map { it.remoteId })
    }

    @Test
    fun `blob names identify patient, file and name`() = runTest {
        val p = data.addPatient("Ann")
        data.addFile(p, localDoc("x ray (1).jpg"), "x ray (1).jpg")

        engine().sync()

        assertEquals(listOf("1-1-x_ray__1_.jpg"), cloud.uploadCalls)
    }

    @Test
    fun `second sync does not upload documents again`() = runTest {
        val p = data.addPatient("Ann")
        data.addFile(p, localDoc("a.jpg"))
        engine().sync()

        val report = engine().sync()

        assertEquals(0, report.uploaded)
        assertEquals(1, cloud.uploadCalls.size)
        assertEquals(2, cloud.manifestWrites)
    }

    @Test
    fun `empty phone still writes a manifest`() = runTest {
        val report = engine().sync()
        assertEquals(0, report.patients)
        assertNotNull(cloud.manifest)
        assertTrue(cloud.manifestObj().patients.isEmpty())
    }

    @Test
    fun `sync refuses to overwrite another install's data`() = runTest {
        cloud.manifest = otherInstallManifest()
        val p = data.addPatient("Ann")
        data.addFile(p, localDoc("a.jpg"))

        val e = expectThrows { engine().sync() }

        assertTrue(e is CloudConflictException)
        assertEquals("install-B", (e as CloudConflictException).remote.installId)
        assertTrue(cloud.uploadCalls.isEmpty())
        assertEquals(0, cloud.manifestWrites)
        assertEquals(otherInstallManifest(), cloud.manifest)
    }

    @Test
    fun `forced sync takes over another install's storage and trashes its orphans`() = runTest {
        val stray = cloud.putBlob("old doc")
        cloud.manifest = otherInstallManifest()
        val p = data.addPatient("Ann")
        data.addFile(p, localDoc("a.jpg"))

        val report = engine().sync(force = true)

        assertEquals(1, report.uploaded)
        assertEquals(1, report.trashed)
        assertEquals(listOf(stray), cloud.trashed)
        assertEquals("install-A", cloud.manifestObj().installId)
    }

    @Test
    fun `first write never trashes blobs it cannot account for`() = runTest {
        cloud.putBlob("something already in the folder")
        val report = engine().sync()
        assertEquals(0, report.trashed)
        assertTrue(cloud.trashed.isEmpty())
    }

    @Test
    fun `deleted documents are trashed on the next sync`() = runTest {
        val p = data.addPatient("Ann")
        val keep = data.addFile(p, localDoc("keep.jpg"))
        val gone = data.addFile(p, localDoc("gone.jpg"))
        engine().sync()
        val goneRemote = data.fileList.first { it.id == gone.id }.remoteId!!
        data.fileList.removeIf { it.id == gone.id }

        val report = engine().sync()

        assertEquals(1, report.trashed)
        assertEquals(listOf(goneRemote), cloud.trashed)
        assertTrue(cloud.blobs.containsKey(data.fileList.first { it.id == keep.id }.remoteId))
    }

    @Test
    fun `documents in the recycle bin keep their cloud copy`() = runTest {
        val p = data.addPatient("Ann")
        data.addFile(p, localDoc("a.jpg"))
        engine().sync()
        val binnedFile = data.fileList.single()
        data.fileList.clear()
        data.binned += binnedFile

        val report = engine().sync()

        assertEquals(0, report.trashed)
        assertTrue(cloud.blobs.containsKey(binnedFile.remoteId))
    }

    @Test
    fun `missing local documents are counted and retried later`() = runTest {
        val p = data.addPatient("Ann")
        data.addFile(p, null, "lost.jpg")
        data.addFile(p, localDoc("ok.jpg"))

        val report = engine().sync()

        assertEquals(1, report.missingLocally)
        assertEquals(1, report.uploaded)
        assertNull(data.fileList.first { it.fileName == "lost.jpg" }.remoteId)
        assertNotNull(cloud.manifest)
    }

    @Test
    fun `a directory where a document should be counts as missing`() = runTest {
        val p = data.addPatient("Ann")
        data.addFile(p, File(filesDir, "dir").apply { mkdirs() }, "dir")
        assertEquals(1, engine().sync().missingLocally)
    }

    @Test
    fun `one failed upload does not stop the others`() = runTest {
        val p = data.addPatient("Ann")
        data.addFile(p, localDoc("bad.jpg"), "bad.jpg")
        data.addFile(p, localDoc("good.jpg"), "good.jpg")
        cloud.uploadFailures["bad"] = TransientException()

        val report = engine().sync()

        assertEquals(1, report.failed)
        assertEquals(1, report.uploaded)
        assertNull(data.fileList.first { it.fileName == "bad.jpg" }.remoteId)
        assertNotNull(data.fileList.first { it.fileName == "good.jpg" }.remoteId)
        assertNotNull(cloud.manifest)
    }

    @Test
    fun `failed upload is retried on the next sync`() = runTest {
        val p = data.addPatient("Ann")
        data.addFile(p, localDoc("bad.jpg"), "bad.jpg")
        cloud.uploadFailures["bad"] = TransientException()
        engine().sync()
        cloud.uploadFailures.clear()

        val report = engine().sync()

        assertEquals(1, report.uploaded)
        assertNotNull(data.fileList.single().remoteId)
    }

    @Test
    fun `auth errors stop the sync without writing the manifest`() = runTest {
        val p = data.addPatient("Ann")
        data.addFile(p, localDoc("a.jpg"), "a.jpg")
        cloud.uploadFailures["a.jpg"] = CloudAuthException("revoked")

        val e = expectThrows { engine().sync() }

        assertTrue(e is CloudAuthException)
        assertNull(cloud.manifest)
    }

    @Test
    fun `quota errors stop the sync`() = runTest {
        val p = data.addPatient("Ann")
        data.addFile(p, localDoc("a.jpg"), "a.jpg")
        cloud.uploadFailures["a.jpg"] = CloudQuotaException("full")

        assertTrue(expectThrows { engine().sync() } is CloudQuotaException)
        assertNull(cloud.manifest)
    }

    @Test
    fun `cancellation propagates instead of being counted as a failure`() = runTest {
        val p = data.addPatient("Ann")
        data.addFile(p, localDoc("a.jpg"), "a.jpg")
        cloud.uploadFailures["a.jpg"] = CancellationException("stopped")

        assertTrue(expectThrows { engine().sync() } is CancellationException)
        assertNull(cloud.manifest)
    }

    @Test
    fun `failing to trash an orphan is retried next time`() = runTest {
        val p = data.addPatient("Ann")
        data.addFile(p, localDoc("a.jpg"))
        engine().sync()
        data.fileList.clear()
        cloud.trashFailure = TransientException()

        val first = engine().sync()
        cloud.trashFailure = null
        val second = engine().sync()

        assertEquals(0, first.trashed)
        assertEquals(1, second.trashed)
    }

    @Test
    fun `unreadable remote manifest is reported, not overwritten`() = runTest {
        cloud.manifest = "{ not json"
        assertTrue(expectThrows { engine().sync() } is IllegalArgumentException)
        assertEquals("{ not json", cloud.manifest)
    }

    @Test
    fun `manifest from a newer app version is not overwritten`() = runTest {
        cloud.manifest = SyncManifest(
            schema = SyncManifest.CURRENT_SCHEMA + 1, installId = "install-A", appVersion = "9",
            deviceName = "x", updatedAt = 1, patients = emptyList(), files = emptyList()
        ).toJson()
        assertTrue(expectThrows { engine().sync(force = true) } is IllegalArgumentException)
    }

    @Test
    fun `network errors reading the manifest propagate`() = runTest {
        cloud.readManifestFailure = TransientException()
        assertTrue(expectThrows { engine().sync() } is TransientException)
    }

    @Test
    fun `progress reports each upload and the index`() = runTest {
        val p = data.addPatient("Ann")
        data.addFile(p, localDoc("a.jpg"))
        data.addFile(p, localDoc("b.jpg"))
        val steps = mutableListOf<Triple<String, Int, Int>>()

        engine().sync { step, done, total -> steps += Triple(step, done, total) }

        assertEquals(
            listOf(
                Triple("Uploading documents", 0, 2),
                Triple("Uploading documents", 1, 2),
                Triple("Uploading documents", 2, 2),
                Triple("Saving index", 0, 1)
            ),
            steps
        )
    }

    @Test
    fun `peekManifest returns null for an empty account`() = runTest {
        assertNull(engine().peekManifest())
    }

    // ------------------------------------------------------------------ restore

    /** Build cloud contents as if another phone had synced them. */
    private fun seedCloud(): SyncManifest {
        val r1 = cloud.putBlob("scan of ann")
        val r2 = cloud.putBlob("labs of ann")
        val r3 = cloud.putBlob("photo of bob")
        val ann = Patient(id = 10, name = "Ann", bedNumber = "4", status = "Active", createdAt = 111)
        val bob = Patient(id = 20, name = "Bob", bedNumber = "7", status = "Discharged", createdAt = 222)
        fun f(id: Long, pid: Long, name: String, r: String) =
            PatientFile(id = id, patientId = pid, uri = "file:///old/$name", mimeType = "image/jpeg", fileName = name, size = 1, createdAt = 9, remoteId = r)
        val m = SyncManifest(
            installId = "install-B", appVersion = "1.1", deviceName = "Old Phone", updatedAt = 5,
            patients = listOf(ann, bob),
            files = listOf(f(1, 10, "scan.jpg", r1), f(2, 10, "labs.pdf", r2), f(3, 20, "photo.jpg", r3))
        )
        cloud.manifest = m.toJson()
        return m
    }

    @Test
    fun `restore without cloud data fails clearly`() = runTest {
        assertTrue(expectThrows { engine().restore(replaceLocal = false) } is NoCloudDataException)
    }

    @Test
    fun `restore onto an empty phone brings back patients and documents`() = runTest {
        seedCloud()

        val report = engine().restore(replaceLocal = false)

        assertEquals(2, report.patientsRestored)
        assertEquals(0, report.patientsSkipped)
        assertEquals(3, report.filesRestored)
        assertEquals(0, report.filesMissing)
        assertEquals(listOf("Ann", "Bob"), data.patientList.map { it.name })

        val ann = data.patientList.first { it.name == "Ann" }
        val annFiles = data.fileList.filter { it.patientId == ann.id }
        assertEquals(setOf("scan.jpg", "labs.pdf"), annFiles.map { it.fileName }.toSet())
        annFiles.forEach { f ->
            val local = CloudSyncEngine.localFile(f.uri)!!
            assertTrue(local.isFile)
            assertEquals(filesDir.canonicalPath, local.parentFile!!.canonicalPath)
            assertEquals(local.length(), f.size)
        }
        assertEquals("scan of ann", CloudSyncEngine.localFile(annFiles.first { it.fileName == "scan.jpg" }.uri)!!.readText())
    }

    @Test
    fun `restore takes ownership of the storage without trashing restored documents`() = runTest {
        seedCloud()

        engine().restore(replaceLocal = false)

        val m = cloud.manifestObj()
        assertEquals("install-A", m.installId)
        assertTrue(cloud.trashed.isEmpty())
        assertEquals(3, cloud.blobs.size)
        // A later normal sync works without a conflict.
        assertEquals(0, engine().sync().uploaded)
    }

    @Test
    fun `merge keeps local records and skips duplicates`() = runTest {
        seedCloud()
        val localAnn = data.addPatient("Ann", bed = "4", createdAt = 111)
        data.addPatient("Carl", bed = "9", createdAt = 333)
        data.addFile(localAnn, localDoc("mine.jpg"), "mine.jpg")

        val report = engine().restore(replaceLocal = false)

        assertEquals(1, report.patientsRestored) // Bob
        assertEquals(1, report.patientsSkipped) // Ann already here
        assertEquals(listOf("Ann", "Carl", "Bob"), data.patientList.map { it.name })
        // Ann's cloud documents attach to the existing Ann.
        assertEquals(3, data.fileList.count { it.patientId == localAnn.id })
        // Local-only document was uploaded by the ownership sync.
        assertTrue(data.fileList.all { it.remoteId != null })
    }

    @Test
    fun `restoring twice does not duplicate anything`() = runTest {
        seedCloud()
        engine().restore(replaceLocal = false)

        val second = engine().restore(replaceLocal = false)

        assertEquals(0, second.patientsRestored)
        assertEquals(2, second.patientsSkipped)
        assertEquals(0, second.filesRestored)
        assertEquals(2, data.patientList.size)
        assertEquals(3, data.fileList.size)
    }

    @Test
    fun `replace deletes this phone's records and files first`() = runTest {
        seedCloud()
        val carl = data.addPatient("Carl")
        val doc = localDoc("carl.jpg")
        data.addFile(carl, doc, "carl.jpg")

        val report = engine().restore(replaceLocal = true)

        assertEquals(2, report.patientsRestored)
        assertFalse(doc.exists())
        assertEquals(listOf("Ann", "Bob"), data.patientList.map { it.name })
        assertEquals(3, data.fileList.size)
    }

    @Test
    fun `missing cloud documents are counted and leave no partial files`() = runTest {
        val m = seedCloud()
        val missingRemote = m.files.first().remoteId!!
        cloud.blobs.remove(missingRemote)

        val report = engine().restore(replaceLocal = false)

        assertEquals(2, report.filesRestored)
        assertEquals(1, report.filesMissing)
        assertEquals(2, data.fileList.size)
        assertEquals(2, filesDir.listFiles()!!.size)
    }

    @Test
    fun `manifest entries without a patient or remote copy are counted missing`() = runTest {
        val r = cloud.putBlob("x")
        cloud.manifest = SyncManifest(
            installId = "install-B", appVersion = "1", deviceName = "d", updatedAt = 1,
            patients = listOf(Patient(id = 1, name = "Ann", bedNumber = "1", status = "Active")),
            files = listOf(
                PatientFile(id = 1, patientId = 99, uri = "", mimeType = "x", fileName = "orphan", size = 1, createdAt = 1, remoteId = r),
                PatientFile(id = 2, patientId = 1, uri = "", mimeType = "x", fileName = "never-uploaded", size = 1, createdAt = 1, remoteId = null)
            )
        ).toJson()

        val report = engine().restore(replaceLocal = false)

        assertEquals(1, report.patientsRestored)
        assertEquals(0, report.filesRestored)
        assertEquals(2, report.filesMissing)
    }

    @Test
    fun `auth error during download stops the restore`() = runTest {
        val m = seedCloud()
        cloud.downloadFailures[m.files.first().remoteId!!] = CloudAuthException("revoked")

        assertTrue(expectThrows { engine().restore(replaceLocal = false) } is CloudAuthException)
        assertTrue(filesDir.listFiles()!!.isEmpty())
    }

    @Test
    fun `cancellation during download stops the restore and cleans up`() = runTest {
        val m = seedCloud()
        cloud.downloadFailures[m.files[1].remoteId!!] = CancellationException("stop")

        assertTrue(expectThrows { engine().restore(replaceLocal = false) } is CancellationException)
        assertEquals(1, filesDir.listFiles()!!.size)
    }

    @Test
    fun `restore creates the documents folder if needed`() = runTest {
        seedCloud()
        val dir = File(tmp.root, "fresh/install/files")

        engine(dir = dir).restore(replaceLocal = false)

        assertEquals(3, dir.listFiles()!!.size)
    }

    @Test
    fun `restore reports download progress`() = runTest {
        seedCloud()
        val steps = mutableListOf<String>()
        engine().restore(replaceLocal = false) { step, done, total -> steps += "$step $done/$total" }
        assertTrue(steps.containsAll(listOf("Downloading documents 0/3", "Downloading documents 3/3")))
    }

    // ------------------------------------------------------------------ helpers

    @Test
    fun `safeName strips unsafe characters`() {
        assertEquals("report__1_.pdf", CloudSyncEngine.safeName("report (1).pdf"))
        assertEquals("a_b_c", CloudSyncEngine.safeName("a/b\\c"))
        assertEquals("file", CloudSyncEngine.safeName("..."))
        assertEquals("file", CloudSyncEngine.safeName(""))
        assertEquals("etc_passwd", CloudSyncEngine.safeName("../etc/passwd"))
        assertEquals(120, CloudSyncEngine.safeName("x".repeat(500)).length)
        assertEquals("name.with-dash_ok", CloudSyncEngine.safeName("name.with-dash_ok"))
    }

    @Test
    fun `safeName never produces a path`() {
        listOf("../../x", "/abs", "a/../b", "\u0000evil", "ü.jpg").forEach {
            val s = CloudSyncEngine.safeName(it)
            assertFalse(s, s.contains('/') || s.contains('\\') || s.startsWith("."))
        }
    }

    @Test
    fun `fileUri and localFile round trip`() {
        val f = File(filesDir, "a_b.jpg")
        assertEquals(f.absolutePath, CloudSyncEngine.localFile(CloudSyncEngine.fileUri(f))!!.absolutePath)
    }

    @Test
    fun `localFile understands Android file URIs and bare paths`() {
        assertEquals("/data/user/0/x/files/a.jpg", CloudSyncEngine.localFile("file:///data/user/0/x/files/a.jpg")!!.path)
        assertEquals("/data/a b.jpg", CloudSyncEngine.localFile("file:///data/a%20b.jpg")!!.path)
        assertEquals("/sdcard/x.jpg", CloudSyncEngine.localFile("/sdcard/x.jpg")!!.path)
        assertNull(CloudSyncEngine.localFile("content://media/external/1"))
        assertNull(CloudSyncEngine.localFile(""))
        assertNull(CloudSyncEngine.localFile(null))
    }

    @Test
    fun `localFile falls back for malformed file URIs`() {
        assertEquals("/data/a b.jpg", CloudSyncEngine.localFile("file:///data/a b.jpg")!!.path)
    }

    @Test
    fun `blobName is unique per file row`() {
        val a = PatientFile(id = 1, patientId = 2, uri = "", mimeType = "", fileName = "x.jpg", size = 0, createdAt = 0)
        assertEquals("2-1-x.jpg", CloudSyncEngine.blobName(a))
        assertFalse(CloudSyncEngine.blobName(a) == CloudSyncEngine.blobName(a.copy(id = 3)))
    }

    @Test
    fun `conflict exception carries the remote manifest`() = runTest {
        cloud.manifest = otherInstallManifest()
        val e = expectThrows { engine().sync() } as CloudConflictException
        assertEquals("Old Phone", e.remote.deviceName)
    }
}
