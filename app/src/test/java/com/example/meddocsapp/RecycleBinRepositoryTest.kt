package com.example.meddocsapp

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.google.gson.Gson
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

/** Recycle bin behaviour of [PatientRepository], including physical file cleanup. */
@RunWith(RobolectricTestRunner::class)
class RecycleBinRepositoryTest {

    private lateinit var context: Context
    private lateinit var patients: FakePatientDao
    private lateinit var files: FakePatientFileDao
    private lateinit var bin: FakeRecycleBinDao
    private lateinit var repo: PatientRepository
    private var changes = 0

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        val (p, f) = linkedDaos()
        patients = p
        files = f
        bin = FakeRecycleBinDao()
        changes = 0
        repo = PatientRepository(patients, files, context, bin) { changes++ }
    }

    private fun doc(name: String) = File(context.filesDir, name).apply { writeText(name) }

    private suspend fun patientWithDocs(name: String, vararg docs: String): Pair<Patient, List<File>> {
        val id = repo.insert(Patient(name = name, bedNumber = "1", status = "Active"))
        val localFiles = docs.map { doc(it) }
        localFiles.forEach {
            repo.insertFile(PatientFile(patientId = id, uri = Uri.fromFile(it).toString(), mimeType = "image/jpeg", fileName = it.name, size = 1, createdAt = 1))
        }
        return patients.insertedPatients.first { it.id == id } to localFiles
    }

    // ---------------------------------------------------------------- patients

    @Test
    fun `binning a patient keeps their documents on disk`() = runTest {
        val (ann, docs) = patientWithDocs("Ann", "a.jpg", "b.jpg")

        repo.movePatientToRecycleBin(ann)

        assertTrue(patients.insertedPatients.isEmpty())
        assertTrue(files.insertedFiles.isEmpty())
        assertEquals(1, bin.items.size)
        assertEquals("Ann", bin.items[0].patientName)
        assertTrue(docs.all { it.exists() })
        assertEquals(2, PatientBinPayload.decode(bin.items[0].itemData).files.size)
    }

    @Test
    fun `restoring a patient brings back their documents`() = runTest {
        val (ann, _) = patientWithDocs("Ann", "a.jpg", "b.jpg")
        repo.movePatientToRecycleBin(ann)

        repo.restorePatient(bin.items.single())

        val restored = patients.insertedPatients.single()
        assertEquals("Ann", restored.name)
        assertEquals(setOf("a.jpg", "b.jpg"), files.insertedFiles.filter { it.patientId == restored.id }.map { it.fileName }.toSet())
        assertTrue(bin.items.isEmpty())
        assertEquals(2, repo.getFilesForPatient(restored.id).first().size)
    }

    @Test
    fun `restoring a legacy patient item works without documents`() = runTest {
        val legacy = RecycleBinItem(itemType = "patient", originalId = 9, itemData = Gson().toJson(Patient(id = 9, name = "Old", bedNumber = "1", status = "Active")))
        bin.insert(legacy)

        repo.restorePatient(bin.items.single())

        assertEquals("Old", patients.insertedPatients.single().name)
        assertTrue(files.insertedFiles.isEmpty())
    }

    @Test
    fun `restorePatient ignores file items`() = runTest {
        bin.insert(RecycleBinItem(itemType = "file", originalId = 1, itemData = "{}"))
        repo.restorePatient(bin.items.single())
        assertEquals(1, bin.items.size)
        assertEquals(0, changes)
    }

    @Test
    fun `retention period sets the expiry`() = runTest {
        val (ann, _) = patientWithDocs("Ann")
        val before = System.currentTimeMillis()
        repo.movePatientToRecycleBin(ann, retentionDays = 30)
        val expires = bin.items.single().expiresAt
        assertTrue(expires >= before + 30L * 24 * 60 * 60 * 1000)
        assertTrue(expires <= System.currentTimeMillis() + 30L * 24 * 60 * 60 * 1000)
    }

    // ---------------------------------------------------------------- files

    @Test
    fun `binning a file keeps it on disk and restoring brings it back`() = runTest {
        patientWithDocs("Ann", "a.jpg")
        val file = files.insertedFiles.single()

        repo.moveFileToRecycleBin(file)
        assertTrue(files.insertedFiles.isEmpty())
        assertTrue(File(context.filesDir, "a.jpg").exists())
        assertEquals("a.jpg", bin.items.single().fileName)

        assertTrue(repo.restoreFile(bin.items.single()))
        assertEquals("a.jpg", files.insertedFiles.single().fileName)
        assertTrue(bin.items.isEmpty())
    }

    @Test
    fun `a file cannot be restored after its patient is gone`() = runTest {
        val (ann, _) = patientWithDocs("Ann", "a.jpg")
        repo.moveFileToRecycleBin(files.insertedFiles.single())
        repo.delete(ann)

        assertFalse(repo.restoreFile(bin.items.single { it.itemType == "file" }))
        assertEquals(1, bin.items.size)
        assertTrue(files.insertedFiles.isEmpty())
    }

    @Test
    fun `restoreFile ignores patient items`() = runTest {
        val (ann, _) = patientWithDocs("Ann")
        repo.movePatientToRecycleBin(ann)
        assertFalse(repo.restoreFile(bin.items.single()))
    }

    // ---------------------------------------------------------------- permanent deletion

    @Test
    fun `permanently deleting a patient item deletes their documents`() = runTest {
        val (ann, docs) = patientWithDocs("Ann", "a.jpg", "b.jpg")
        val (_, otherDocs) = patientWithDocs("Bob", "c.jpg")
        repo.movePatientToRecycleBin(ann)

        repo.permanentlyDelete(bin.items.single())

        assertTrue(bin.items.isEmpty())
        assertTrue(docs.none { it.exists() })
        assertTrue(otherDocs.all { it.exists() })
    }

    @Test
    fun `permanently deleting a file item deletes that file`() = runTest {
        patientWithDocs("Ann", "a.jpg", "b.jpg")
        repo.moveFileToRecycleBin(files.insertedFiles.first { it.fileName == "a.jpg" })

        repo.permanentlyDelete(bin.items.single())

        assertFalse(File(context.filesDir, "a.jpg").exists())
        assertTrue(File(context.filesDir, "b.jpg").exists())
    }

    @Test
    fun `emptying the bin deletes every binned document`() = runTest {
        val (ann, annDocs) = patientWithDocs("Ann", "a.jpg")
        patientWithDocs("Bob", "b.jpg", "c.jpg")
        repo.movePatientToRecycleBin(ann)
        repo.moveFileToRecycleBin(files.insertedFiles.first { it.fileName == "b.jpg" })

        repo.clearRecycleBin()

        assertTrue(bin.items.isEmpty())
        assertFalse(annDocs.single().exists())
        assertFalse(File(context.filesDir, "b.jpg").exists())
        assertTrue(File(context.filesDir, "c.jpg").exists())
    }

    @Test
    fun `expired items are cleaned up, others kept`() = runTest {
        val (ann, annDocs) = patientWithDocs("Ann", "a.jpg")
        val (bob, bobDocs) = patientWithDocs("Bob", "b.jpg")
        repo.movePatientToRecycleBin(ann)
        repo.movePatientToRecycleBin(bob)
        val annItem = bin.items.first { it.patientName == "Ann" }
        bin.items[bin.items.indexOf(annItem)] = annItem.copy(expiresAt = System.currentTimeMillis() - 1)

        repo.cleanupExpiredRecycleBinItems()

        assertEquals(listOf("Bob"), bin.items.map { it.patientName })
        assertFalse(annDocs.single().exists())
        assertTrue(bobDocs.single().exists())
    }

    @Test
    fun `cleanup with nothing expired changes nothing`() = runTest {
        val (ann, _) = patientWithDocs("Ann")
        repo.movePatientToRecycleBin(ann)
        val before = changes

        repo.cleanupExpiredRecycleBinItems()

        assertEquals(1, bin.items.size)
        assertEquals(before, changes)
    }

    @Test
    fun `unreadable bin items are deleted without crashing`() = runTest {
        bin.insert(RecycleBinItem(itemType = "patient", originalId = 1, itemData = "garbage"))
        repo.permanentlyDelete(bin.items.single())
        assertTrue(bin.items.isEmpty())
    }

    @Test
    fun `deleting a file directly removes the row and the content`() = runTest {
        patientWithDocs("Ann", "a.jpg")
        repo.delete(files.insertedFiles.single())
        assertTrue(files.insertedFiles.isEmpty())
        assertFalse(File(context.filesDir, "a.jpg").exists())
    }

    @Test
    fun `deleting a file whose content is already gone is fine`() = runTest {
        patientWithDocs("Ann", "a.jpg")
        File(context.filesDir, "a.jpg").delete()
        repo.delete(files.insertedFiles.single())
        assertTrue(files.insertedFiles.isEmpty())
    }

    // ---------------------------------------------------------------- without a bin

    @Test
    fun `without a recycle bin, deletes are immediate`() = runTest {
        val noBin = PatientRepository(patients, files, context)
        val id = noBin.insert(Patient(name = "Ann", bedNumber = "1", status = "Active"))
        val d = doc("x.jpg")
        noBin.insertFile(PatientFile(patientId = id, uri = Uri.fromFile(d).toString(), mimeType = "image/jpeg", fileName = "x.jpg", size = 1, createdAt = 1))

        noBin.moveFileToRecycleBin(files.insertedFiles.single())
        assertFalse(d.exists())

        noBin.movePatientToRecycleBin(patients.insertedPatients.single())
        assertTrue(patients.insertedPatients.isEmpty())
        assertEquals(0, noBin.recycleBinCount.first())
    }

    // ---------------------------------------------------------------- change notifications

    @Test
    fun `every mutation asks for a sync`() = runTest {
        val id = repo.insert(Patient(name = "Ann", bedNumber = "1", status = "Active")); assertEquals(1, changes)
        val p = patients.insertedPatients.single()
        repo.update(p.copy(bedNumber = "2")); assertEquals(2, changes)
        repo.dischargePatient(p); assertEquals(3, changes)
        repo.insertFile(PatientFile(patientId = id, uri = Uri.fromFile(doc("a")).toString(), mimeType = "x", fileName = "a", size = 1, createdAt = 1)); assertEquals(4, changes)
        repo.updateFile(files.insertedFiles.single().copy(fileName = "b")); assertEquals(5, changes)
        repo.moveFileToRecycleBin(files.insertedFiles.single()); assertEquals(6, changes)
        repo.restoreFile(bin.items.single()); assertEquals(7, changes)
        repo.movePatientToRecycleBin(patients.insertedPatients.single()); assertEquals(8, changes)
        repo.restorePatient(bin.items.single()); assertEquals(9, changes)
        repo.movePatientToRecycleBin(patients.insertedPatients.single()); assertEquals(10, changes)
        repo.permanentlyDelete(bin.items.single()); assertEquals(11, changes)
        repo.clearRecycleBin(); assertEquals(12, changes)
        repo.insert(Patient(name = "Bob", bedNumber = "1", status = "Active"))
        repo.delete(patients.insertedPatients.single()); assertEquals(14, changes)
    }

    @Test
    fun `discharge sets status and date`() = runTest {
        repo.insert(Patient(name = "Ann", bedNumber = "1", status = "Active"))
        repo.dischargePatient(patients.insertedPatients.single(), dischargeDate = 1234L)
        val p = patients.insertedPatients.single()
        assertEquals("Discharged", p.status)
        assertEquals(1234L, p.dischargeDate)
    }

    @Test
    fun `unsynced count follows remote ids`() = runTest {
        val (_, _) = patientWithDocs("Ann", "a.jpg", "b.jpg")
        assertEquals(2, repo.unsyncedFileCount.first())
        files.setRemoteId(files.insertedFiles[0].id, "r1")
        assertEquals(1, repo.unsyncedFileCount.first())
    }
}
