package com.example.meddocsapp

import android.content.Context
import android.net.Uri
import android.util.Base64
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * Manual backup files: export everything to a .zip wherever the user chooses (any storage
 * app on the phone: Files, Drive, OneDrive, a USB stick...) and restore from one.
 *
 * File format (version 2, unchanged so older backups still restore):
 *  - backup_metadata.json  Base64(JSON BackupMetadata)
 *  - patients.json         Base64(JSON List<Patient>)
 *  - files_metadata.json   Base64(JSON List<{file, backupFileName}>)
 *  - files/<name>          document contents
 */
class BackupManager(private val context: Context) {

    companion object {
        private const val TAG = "BackupManager"
        private const val METADATA_FILE = "backup_metadata.json"
        private const val PATIENTS_FILE = "patients.json"
        private const val FILES_METADATA_FILE = "files_metadata.json"
        private const val FILES_DIR = "files"
        private const val BACKUP_VERSION = 2

        /** Suggested name for a new backup file. */
        fun suggestedFileName(now: Date = Date()): String =
            "MedDocs_Backup_${SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(now)}.zip"
    }

    private val gson = Gson()

    data class BackupMetadata(
        val version: Int,
        val appVersion: String,
        val createdAt: Long,
        val patientCount: Int,
        val fileCount: Int,
        val deviceName: String = android.os.Build.MODEL
    )

    sealed class BackupResult {
        data class Success(val patientCount: Int, val fileCount: Int) : BackupResult()
        data class Error(val message: String, val exception: Exception? = null) : BackupResult()
    }

    sealed class RestoreResult {
        data class Success(val patientCount: Int, val fileCount: Int) : RestoreResult()
        data class Error(val message: String, val exception: Exception? = null) : RestoreResult()
    }

    // ==================== Export ====================

    /** Write a full backup to a document the user picked (ACTION_CREATE_DOCUMENT). */
    suspend fun exportToUri(uri: Uri, repository: PatientRepository): BackupResult = withContext(Dispatchers.IO) {
        try {
            val out = context.contentResolver.openOutputStream(uri, "wt")
                ?: return@withContext BackupResult.Error("Couldn't open the chosen location")
            out.use { writeBackup(it, repository) }
        } catch (e: Exception) {
            AppLogger.e(TAG, "Export failed", e)
            BackupResult.Error("Backup failed: ${e.message}", e)
        }
    }

    /** Write a backup zip to [output]. Visible for tests. */
    internal suspend fun writeBackup(output: OutputStream, repository: PatientRepository): BackupResult {
        val patients = repository.allPatients.first()
        val allFiles = patients.flatMap { repository.getFilesForPatient(it.id).first() }

        val mapping = mutableMapOf<Long, String>()
        ZipOutputStream(output).use { zos ->
            for (pf in allFiles) {
                val source = Uri.parse(pf.uri).path?.let(::File)
                if (source == null || !source.isFile) continue
                val entryName = "${pf.id}_${pf.fileName}".replace('/', '_')
                zos.putNextEntry(ZipEntry("$FILES_DIR/$entryName"))
                source.inputStream().use { it.copyTo(zos) }
                zos.closeEntry()
                mapping[pf.id] = entryName
            }

            val metadata = BackupMetadata(
                version = BACKUP_VERSION,
                appVersion = BuildConfig.VERSION_NAME,
                createdAt = System.currentTimeMillis(),
                patientCount = patients.size,
                fileCount = mapping.size
            )
            zos.putEncoded(METADATA_FILE, gson.toJson(metadata))
            zos.putEncoded(PATIENTS_FILE, gson.toJson(patients))
            zos.putEncoded(
                FILES_METADATA_FILE,
                gson.toJson(allFiles.map { mapOf("file" to it, "backupFileName" to (mapping[it.id] ?: "")) })
            )
        }
        AppLogger.i(TAG, "Backup written: ${patients.size} patients, ${mapping.size} files")
        return BackupResult.Success(patients.size, mapping.size)
    }

    private fun ZipOutputStream.putEncoded(name: String, json: String) {
        putNextEntry(ZipEntry(name))
        write(Base64.encodeToString(json.toByteArray(), Base64.DEFAULT).toByteArray())
        closeEntry()
    }

    // ==================== Restore ====================

    /** Restore from a backup document the user picked (ACTION_OPEN_DOCUMENT). */
    suspend fun restoreFromUri(
        uri: Uri,
        repository: PatientRepository,
        clearExisting: Boolean
    ): RestoreResult = withContext(Dispatchers.IO) {
        val extractDir = File(context.cacheDir, "restore_${System.currentTimeMillis()}")
        try {
            val input = context.contentResolver.openInputStream(uri)
                ?: return@withContext RestoreResult.Error("Couldn't open the backup file")
            input.use { extractZip(it, extractDir) }
            restoreFromExtractedDir(extractDir, repository, clearExisting)
        } catch (e: Exception) {
            AppLogger.e(TAG, "Restore failed", e)
            RestoreResult.Error("Restore failed: ${e.message}", e)
        } finally {
            extractDir.deleteRecursively()
        }
    }

    /** Read just the metadata of a backup document, to show before restoring. */
    fun readMetadata(uri: Uri): BackupMetadata? = try {
        context.contentResolver.openInputStream(uri)?.use { input ->
            ZipInputStream(input).use { zis ->
                generateSequence { zis.nextEntry }
                    .firstOrNull { it.name == METADATA_FILE }
                    ?.let { gson.fromJson(decode(zis.readBytes().decodeToString()), BackupMetadata::class.java) }
            }
        }
    } catch (e: Exception) {
        AppLogger.e(TAG, "Failed to read backup metadata", e)
        null
    }

    /**
     * Extract a zip, refusing entries that would escape [destDir] ("zip slip").
     * Visible for tests.
     */
    internal fun extractZip(input: InputStream, destDir: File) {
        destDir.mkdirs()
        val root = destDir.canonicalFile
        ZipInputStream(input).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                val out = File(destDir, entry.name).canonicalFile
                require(out.path.startsWith(root.path + File.separator)) { "Invalid backup file" }
                if (entry.isDirectory) {
                    out.mkdirs()
                } else {
                    out.parentFile?.mkdirs()
                    FileOutputStream(out).use { zis.copyTo(it) }
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }
    }

    private fun decode(encoded: String) = String(Base64.decode(encoded, Base64.DEFAULT))

    internal suspend fun restoreFromExtractedDir(
        extractDir: File,
        repository: PatientRepository,
        clearExisting: Boolean
    ): RestoreResult {
        val metadataFile = File(extractDir, METADATA_FILE)
        if (!metadataFile.exists()) return RestoreResult.Error("This isn't a MedDocs backup file")
        val metadata = gson.fromJson(decode(metadataFile.readText()), BackupMetadata::class.java)
        if (metadata.version > BACKUP_VERSION) {
            return RestoreResult.Error("This backup was made by a newer version of MedDocs. Update the app first.")
        }

        val patientsFile = File(extractDir, PATIENTS_FILE)
        if (!patientsFile.exists()) return RestoreResult.Error("This backup is missing patient data")
        val patients: List<Patient> = gson.fromJson(
            decode(patientsFile.readText()),
            object : TypeToken<List<Patient>>() {}.type
        )

        val filesMetadataFile = File(extractDir, FILES_METADATA_FILE)
        val filesWithMapping: List<Map<String, Any>> = if (filesMetadataFile.exists()) {
            gson.fromJson(decode(filesMetadataFile.readText()), object : TypeToken<List<Map<String, Any>>>() {}.type)
        } else emptyList()

        if (clearExisting) {
            repository.allPatients.first().forEach { repository.delete(it) }
        }

        val idMap = mutableMapOf<Long, Long>()
        for (patient in patients) {
            idMap[patient.id] = repository.insert(patient.copy(id = 0))
        }

        val backupFilesDir = File(extractDir, FILES_DIR)
        var restoredFiles = 0
        for (entry in filesWithMapping) {
            try {
                @Suppress("UNCHECKED_CAST")
                val fileData = entry["file"] as? Map<String, Any> ?: continue
                val backupFileName = (entry["backupFileName"] as? String).orEmpty()
                if (backupFileName.isEmpty()) continue
                val oldPatientId = (fileData["patientId"] as? Double)?.toLong() ?: continue
                val newPatientId = idMap[oldPatientId] ?: continue
                val source = File(backupFilesDir, backupFileName)
                if (!source.isFile) continue

                val originalName = fileData["fileName"] as? String ?: "file"
                val dest = File(context.filesDir, "${System.currentTimeMillis()}_${restoredFiles}_${originalName.replace('/', '_')}")
                source.copyTo(dest, overwrite = true)
                repository.insertFile(
                    PatientFile(
                        patientId = newPatientId,
                        uri = Uri.fromFile(dest).toString(),
                        mimeType = fileData["mimeType"] as? String ?: "application/octet-stream",
                        fileName = originalName,
                        size = dest.length(),
                        createdAt = (fileData["createdAt"] as? Double)?.toLong() ?: System.currentTimeMillis()
                    )
                )
                restoredFiles++
            } catch (e: Exception) {
                AppLogger.e(TAG, "Failed to restore a file", e)
            }
        }

        AppLogger.i(TAG, "Restore completed: ${idMap.size} patients, $restoredFiles files")
        return RestoreResult.Success(idMap.size, restoredFiles)
    }
}
