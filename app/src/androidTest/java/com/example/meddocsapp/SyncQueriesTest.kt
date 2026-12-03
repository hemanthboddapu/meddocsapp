package com.example.meddocsapp

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.meddocsapp.storage.RoomSyncDataSource
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Queries added for sync, search and the recycle bin, against real SQLite. */
@RunWith(AndroidJUnit4::class)
class SyncQueriesTest {

    private lateinit var db: AppDatabase
    private lateinit var patients: PatientDao
    private lateinit var files: PatientFileDao
    private lateinit var bin: RecycleBinDao

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        patients = db.patientDao()
        files = db.patientFileDao()
        bin = db.recycleBinDao()
    }

    @After
    fun tearDown() = db.close()

    private suspend fun patient(name: String, status: String = "Active", tags: String? = null, problem: String? = null) =
        patients.insert(Patient(name = name, bedNumber = "1", status = status, tags = tags, problem = problem))

    private suspend fun file(pid: Long, name: String, createdAt: Long = 0, remoteId: String? = null) =
        files.insert(PatientFile(patientId = pid, uri = "file:///$name", mimeType = "image/jpeg", fileName = name, size = 1, createdAt = createdAt, remoteId = remoteId))

    @Test
    fun insertReturnsTheNewRowId() = runTest {
        val a = patient("A")
        val b = patient("B")
        assertEquals(a + 1, b)
        val f = file(b, "x")
        assertEquals(b, files.getAllOnce().single { it.id == f }.patientId)
    }

    @Test
    fun searchMatchesTagsAndDiagnosis() = runTest {
        patient("Ann", tags = "icu,copd")
        patient("Bob", problem = "Community acquired pneumonia")
        patient("Carl")

        assertEquals(listOf("Ann"), patients.searchPatients("copd").first().map { it.name })
        assertEquals(listOf("Bob"), patients.searchPatients("pneumonia").first().map { it.name })
        assertEquals(3, patients.searchPatients("").first().size)
    }

    @Test
    fun searchListsActivePatientsFirst() = runTest {
        patient("Aaron", status = "Discharged", tags = "x")
        patient("Zed", tags = "x")
        assertEquals(listOf("Zed", "Aaron"), patients.searchPatients("x").first().map { it.name })
    }

    @Test
    fun unsyncedCountTracksRemoteIds() = runTest {
        val p = patient("A")
        val f1 = file(p, "1")
        file(p, "2")
        file(p, "3", remoteId = "r3")
        assertEquals(2, files.getUnsyncedCount().first())

        files.setRemoteId(f1, "r1")
        assertEquals(1, files.getUnsyncedCount().first())

        files.clearAllRemoteIds()
        assertEquals(3, files.getUnsyncedCount().first())
        files.getAllOnce().forEach { assertNull(it.remoteId) }
    }

    @Test
    fun filesForPatientOnceIsScoped() = runTest {
        val a = patient("A")
        val b = patient("B")
        file(a, "a1"); file(a, "a2"); file(b, "b1")
        assertEquals(setOf("a1", "a2"), files.getFilesForPatientOnce(a).map { it.fileName }.toSet())
    }

    @Test
    fun filesAreNewestFirst() = runTest {
        val a = patient("A")
        file(a, "old", createdAt = 1); file(a, "new", createdAt = 3); file(a, "mid", createdAt = 2)
        assertEquals(listOf("new", "mid", "old"), files.getFilesForPatient(a).first().map { it.fileName })
    }

    @Test
    fun imageFilterExcludesOtherTypes() = runTest {
        val a = patient("A")
        file(a, "img")
        files.insert(PatientFile(patientId = a, uri = "u", mimeType = "application/pdf", fileName = "pdf", size = 1, createdAt = 0))
        assertEquals(listOf("img"), files.getImageFilesForPatient(a).first().map { it.fileName })
    }

    @Test
    fun recycleBinExpiryQueries() = runTest {
        bin.insert(RecycleBinItem(itemType = "file", originalId = 1, itemData = "{}", expiresAt = 100))
        bin.insert(RecycleBinItem(itemType = "file", originalId = 2, itemData = "{}", expiresAt = 300))

        assertEquals(listOf(1L), bin.getExpiredItems(200).map { it.originalId })
        bin.deleteExpiredItems(200)
        assertEquals(listOf(2L), bin.getAllOnce().map { it.originalId })
        assertEquals(2L, bin.getItemByOriginalId(2, "file")!!.originalId)
        assertNull(bin.getItemByOriginalId(2, "patient"))
        bin.deleteAll()
        assertEquals(0, bin.getItemCount().first())
    }

    @Test
    fun roomSyncDataSourceDeletesEverythingWithCascade() = runTest {
        val source = RoomSyncDataSource(patients, files, bin)
        val a = source.insertPatient(Patient(name = "A", bedNumber = "1", status = "Active"))
        source.insertFile(PatientFile(patientId = a, uri = "u", mimeType = "m", fileName = "f", size = 1, createdAt = 0))

        source.deleteAllPatients()

        assertTrue(source.patients().isEmpty())
        assertTrue(source.files().isEmpty())
    }

    @Test
    fun repositoryRecycleBinRoundTripOnRealDatabase() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val repo = PatientRepository(patients, files, context, bin)
        val id = repo.insert(Patient(name = "Ann", bedNumber = "1", status = "Active"))
        repo.insertFile(PatientFile(patientId = id, uri = "file:///nowhere/a.jpg", mimeType = "image/jpeg", fileName = "a.jpg", size = 1, createdAt = 0, remoteId = "r1"))

        repo.movePatientToRecycleBin(patients.getAllOnce().single())
        assertTrue(files.getAllOnce().isEmpty())

        repo.restorePatient(bin.getAllOnce().single())
        val restoredFile = files.getAllOnce().single()
        assertEquals("a.jpg", restoredFile.fileName)
        assertEquals("r1", restoredFile.remoteId)
        assertEquals(patients.getAllOnce().single().id, restoredFile.patientId)
    }
}
