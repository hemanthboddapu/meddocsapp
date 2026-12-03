package com.example.meddocsapp

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Calendar
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
class BackupManagerTest {

    private lateinit var context: Context
    private lateinit var manager: BackupManager

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        manager = BackupManager(context)
    }

    private fun newRepo(): Pair<PatientRepository, FakePatientFileDao> {
        val (p, f) = linkedDaos()
        return PatientRepository(p, f, context, FakeRecycleBinDao()) to f
    }

    private suspend fun seeded(): PatientRepository {
        val (repo, _) = newRepo()
        val ann = repo.insert(Patient(name = "Ann", bedNumber = "4", status = "Active", tags = "icu", problem = "CAP", createdAt = 11))
        val bob = repo.insert(Patient(name = "Bob", bedNumber = "7", status = "Discharged", dischargeDate = 99, createdAt = 22))
        fun add(pid: Long, name: String, content: String) = File(context.filesDir, "src_$name").apply { writeText(content) }.let {
            PatientFile(patientId = pid, uri = Uri.fromFile(it).toString(), mimeType = "image/jpeg", fileName = name, size = it.length(), createdAt = 5)
        }
        repo.insertFile(add(ann, "scan.jpg", "ann scan"))
        repo.insertFile(add(ann, "labs.pdf", "ann labs"))
        repo.insertFile(add(bob, "x-ray.jpg", "bob xray"))
        return repo
    }

    private suspend fun backupBytes(repo: PatientRepository): ByteArray =
        ByteArrayOutputStream().also { manager.writeBackup(it, repo) }.toByteArray()

    private fun entries(zip: ByteArray): List<String> = ZipInputStream(ByteArrayInputStream(zip)).use { z ->
        generateSequence { z.nextEntry }.map { it.name }.toList()
    }

    private suspend fun restoreBytes(zip: ByteArray, repo: PatientRepository, clear: Boolean): BackupManager.RestoreResult {
        val dir = File(context.cacheDir, "extract_${System.nanoTime()}")
        manager.extractZip(ByteArrayInputStream(zip), dir)
        return manager.restoreFromExtractedDir(dir, repo, clear).also { dir.deleteRecursively() }
    }

    @Test
    fun `backup contains metadata, patients, file index and documents`() = runTest {
        val bytes = backupBytes(seeded())
        val names = entries(bytes)
        assertTrue(names.containsAll(listOf("backup_metadata.json", "patients.json", "files_metadata.json")))
        assertEquals(3, names.count { it.startsWith("files/") })
    }

    @Test
    fun `backup of an empty phone is still valid`() = runTest {
        val (empty, _) = newRepo()
        val result = manager.writeBackup(ByteArrayOutputStream(), empty)
        assertEquals(BackupManager.BackupResult.Success(0, 0), result)
    }

    @Test
    fun `round trip into an empty phone restores everything`() = runTest {
        val bytes = backupBytes(seeded())
        val (target, targetFiles) = newRepo()

        val result = restoreBytes(bytes, target, clear = false)

        assertEquals(BackupManager.RestoreResult.Success(2, 3), result)
        val patients = target.allPatients.first()
        assertEquals(listOf("Ann", "Bob"), patients.map { it.name })
        val ann = patients.first { it.name == "Ann" }
        assertEquals("icu", ann.tags)
        assertEquals("CAP", ann.problem)
        assertEquals(11L, ann.createdAt)
        val annDocs = targetFiles.insertedFiles.filter { it.patientId == ann.id }
        assertEquals(setOf("scan.jpg", "labs.pdf"), annDocs.map { it.fileName }.toSet())
        assertEquals("ann scan", File(Uri.parse(annDocs.first { it.fileName == "scan.jpg" }.uri).path!!).readText())
        assertTrue(targetFiles.insertedFiles.all { it.remoteId == null })
    }

    @Test
    fun `add keeps existing records`() = runTest {
        val bytes = backupBytes(seeded())
        val target = seeded()

        restoreBytes(bytes, target, clear = false)

        assertEquals(4, target.allPatients.first().size)
    }

    @Test
    fun `replace clears existing records first`() = runTest {
        val bytes = backupBytes(seeded())
        val (target, _) = newRepo()
        target.insert(Patient(name = "Carl", bedNumber = "1", status = "Active"))

        restoreBytes(bytes, target, clear = true)

        assertEquals(listOf("Ann", "Bob"), target.allPatients.first().map { it.name })
    }

    @Test
    fun `documents missing from the zip are skipped`() = runTest {
        val bytes = backupBytes(seeded())
        val stripped = ByteArrayOutputStream().also { out ->
            ZipOutputStream(out).use { zos ->
                ZipInputStream(ByteArrayInputStream(bytes)).use { zis ->
                    generateSequence { zis.nextEntry }.forEach { e ->
                        if (e.name.endsWith("scan.jpg")) return@forEach
                        zos.putNextEntry(ZipEntry(e.name)); zis.copyTo(zos); zos.closeEntry()
                    }
                }
            }
        }.toByteArray()
        val (target, _) = newRepo()

        assertEquals(BackupManager.RestoreResult.Success(2, 2), restoreBytes(stripped, target, clear = false))
    }

    @Test
    fun `a zip that is not a MedDocs backup is refused`() = runTest {
        val zip = ByteArrayOutputStream().also { out ->
            ZipOutputStream(out).use { it.putNextEntry(ZipEntry("photo.jpg")); it.write(1); it.closeEntry() }
        }.toByteArray()
        val (target, _) = newRepo()

        val result = restoreBytes(zip, target, clear = true)

        assertTrue(result is BackupManager.RestoreResult.Error)
        assertEquals("This isn't a MedDocs backup file", (result as BackupManager.RestoreResult.Error).message)
    }

    @Test
    fun `backups from a newer format are refused before touching data`() = runTest {
        val meta = android.util.Base64.encodeToString(
            """{"version":3,"appVersion":"9","createdAt":1,"patientCount":0,"fileCount":0}""".toByteArray(),
            android.util.Base64.DEFAULT
        )
        val zip = ByteArrayOutputStream().also { out ->
            ZipOutputStream(out).use { it.putNextEntry(ZipEntry("backup_metadata.json")); it.write(meta.toByteArray()); it.closeEntry() }
        }.toByteArray()
        val target = seeded()

        val result = restoreBytes(zip, target, clear = true)

        assertTrue((result as BackupManager.RestoreResult.Error).message.contains("newer version"))
        assertEquals(2, target.allPatients.first().size)
    }

    @Test
    fun `zip slip entries are refused`() {
        val evil = ByteArrayOutputStream().also { out ->
            ZipOutputStream(out).use { it.putNextEntry(ZipEntry("../../evil.txt")); it.write(1); it.closeEntry() }
        }.toByteArray()
        val dest = File(context.cacheDir, "slip/inner")
        try {
            manager.extractZip(ByteArrayInputStream(evil), dest)
            fail("zip slip was not refused")
        } catch (e: IllegalArgumentException) {
            assertEquals("Invalid backup file", e.message)
        }
        assertFalse(File(context.cacheDir, "evil.txt").exists())
    }

    @Test
    fun `sibling-prefix zip slip is refused`() {
        val evil = ByteArrayOutputStream().also { out ->
            ZipOutputStream(out).use { it.putNextEntry(ZipEntry("../inner2/x.txt")); it.write(1); it.closeEntry() }
        }.toByteArray()
        try {
            manager.extractZip(ByteArrayInputStream(evil), File(context.cacheDir, "inner"))
            fail("zip slip was not refused")
        } catch (_: IllegalArgumentException) {
        }
    }

    @Test
    fun `nested folders extract`() {
        val zip = ByteArrayOutputStream().also { out ->
            ZipOutputStream(out).use { zos ->
                zos.putNextEntry(ZipEntry("files/")); zos.closeEntry()
                zos.putNextEntry(ZipEntry("files/a.txt")); zos.write("hi".toByteArray()); zos.closeEntry()
            }
        }.toByteArray()
        val dest = File(context.cacheDir, "nested")
        manager.extractZip(ByteArrayInputStream(zip), dest)
        assertEquals("hi", File(dest, "files/a.txt").readText())
    }

    @Test
    fun `export and restore through document URIs`() = runTest {
        val target = File(context.cacheDir, "MedDocs_test.zip")
        val uri = Uri.fromFile(target)

        val exported = manager.exportToUri(uri, seeded())
        assertEquals(BackupManager.BackupResult.Success(2, 3), exported)

        val meta = manager.readMetadata(uri)
        assertNotNull(meta)
        assertEquals(2, meta!!.patientCount)
        assertEquals(3, meta.fileCount)
        assertEquals(2, meta.version)

        val (fresh, _) = newRepo()
        assertEquals(BackupManager.RestoreResult.Success(2, 3), manager.restoreFromUri(uri, fresh, clearExisting = false))
        assertTrue(context.cacheDir.listFiles()!!.none { it.name.startsWith("restore_") })
    }

    @Test
    fun `metadata of a non-backup file is null`() {
        val f = File(context.cacheDir, "notzip.bin").apply { writeText("hello") }
        assertNull(manager.readMetadata(Uri.fromFile(f)))
    }

    @Test
    fun `restoring an unreadable file reports an error`() = runTest {
        val (fresh, _) = newRepo()
        val result = manager.restoreFromUri(Uri.fromFile(File(context.cacheDir, "nope.zip")), fresh, false)
        assertTrue(result is BackupManager.RestoreResult.Error)
    }

    @Test
    fun `suggested file name is dated`() {
        val date = Calendar.getInstance().apply { clear(); set(2026, 11, 3, 1, 50, 7) }.time
        assertEquals("MedDocs_Backup_20261203_015007.zip", BackupManager.suggestedFileName(date))
    }
}
