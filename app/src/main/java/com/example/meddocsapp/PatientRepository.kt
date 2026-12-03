package com.example.meddocsapp

import android.content.Context
import android.net.Uri
import com.google.gson.Gson
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import java.io.File

/**
 * Repository for patient data operations.
 *
 * Single source of truth for patient data, coordinating between the UI layer
 * and the DAOs. Every mutation calls [onDataChanged] so the cloud sync
 * (bring-your-own-storage) can schedule an upload.
 */
open class PatientRepository(
    private val patientDao: PatientDao,
    private val patientFileDao: PatientFileDao,
    private val appContext: Context,
    private val recycleBinDao: RecycleBinDao? = null,
    private val onDataChanged: () -> Unit = {}
) {
    companion object {
        private const val TAG = "PatientRepository"
        const val DEFAULT_RETENTION_DAYS = 7
        private const val DAY_MS = 24 * 60 * 60 * 1000L
    }

    private val gson = Gson()

    /** Flow of all patients, sorted with active patients first */
    open val allPatients: Flow<List<Patient>> = patientDao.getAllPatients()

    /** Flow of total file count across all patients */
    open val fileCount: Flow<Int> = patientDao.getFileCount()

    /** Flow of files not yet uploaded to the user's cloud storage */
    open val unsyncedFileCount: Flow<Int> by lazy { patientFileDao.getUnsyncedCount() }

    /** Flow of active patients only */
    open val activePatients: Flow<List<Patient>> = patientDao.getActivePatients()

    /** Flow of discharged patients only */
    open val dischargedPatients: Flow<List<Patient>> = patientDao.getDischargedPatients()

    /** Flow of recycle bin items */
    open val recycleBinItems: Flow<List<RecycleBinItem>>? = recycleBinDao?.getAllItems()

    /** Flow of recycle bin item count */
    open val recycleBinCount: Flow<Int> = recycleBinDao?.getItemCount() ?: flowOf(0)

    /** Insert a new patient record and return its new ID */
    open suspend fun insert(patient: Patient): Long {
        AppLogger.d(TAG, "Inserting patient")
        val id = patientDao.insert(patient)
        onDataChanged()
        return id
    }

    /** Update an existing patient record */
    open suspend fun update(patient: Patient) {
        AppLogger.d(TAG, "Updating patient: ${patient.id}")
        patientDao.update(patient)
        onDataChanged()
    }

    /** Get all files for a specific patient */
    open fun getFilesForPatient(patientId: Long): Flow<List<PatientFile>> =
        patientFileDao.getFilesForPatient(patientId)

    /** Get only image files for a specific patient */
    open fun getImageFilesForPatient(patientId: Long): Flow<List<PatientFile>> =
        patientFileDao.getImageFilesForPatient(patientId)

    /** Insert a new patient file */
    open suspend fun insertFile(patientFile: PatientFile): Long {
        AppLogger.d(TAG, "Inserting file for patient: ${patientFile.patientId}")
        val id = patientFileDao.insert(patientFile)
        onDataChanged()
        return id
    }

    /** Update an existing patient file (e.g. rename) */
    open suspend fun updateFile(patientFile: PatientFile) {
        AppLogger.d(TAG, "Updating file: ${patientFile.id}")
        patientFileDao.update(patientFile)
        onDataChanged()
    }

    /** Search patients by name, bed number, or patient ID number */
    open fun searchPatients(query: String): Flow<List<Patient>> =
        patientDao.searchPatients(query)

    /** Delete a patient and all associated file rows (cascade) */
    open suspend fun delete(patient: Patient) {
        AppLogger.d(TAG, "Deleting patient: ${patient.id}")
        patientDao.delete(patient)
        onDataChanged()
    }

    /** Mark a patient as discharged with optional discharge date */
    open suspend fun dischargePatient(patient: Patient, dischargeDate: Long? = null) {
        val updatedPatient = patient.copy(
            status = "Discharged",
            dischargeDate = dischargeDate ?: System.currentTimeMillis()
        )
        AppLogger.d(TAG, "Discharging patient: ${patient.id}")
        patientDao.update(updatedPatient)
        onDataChanged()
    }

    // ==================== Recycle Bin Operations ====================

    /**
     * Move a patient (and their attached files) to the recycle bin.
     * The files' rows are removed with the patient, but their content stays on disk
     * and in cloud storage until the bin item expires or is emptied.
     */
    open suspend fun movePatientToRecycleBin(patient: Patient, retentionDays: Int = DEFAULT_RETENTION_DAYS) {
        if (recycleBinDao == null) {
            delete(patient)
            return
        }
        val files = patientFileDao.getFilesForPatientOnce(patient.id)
        val recycleBinItem = RecycleBinItem(
            itemType = "patient",
            originalId = patient.id,
            itemData = PatientBinPayload(patient, files).encode(gson),
            patientName = patient.name,
            expiresAt = System.currentTimeMillis() + retentionDays * DAY_MS
        )
        recycleBinDao.insert(recycleBinItem)
        patientDao.delete(patient)
        AppLogger.d(TAG, "Moved patient to recycle bin with ${files.size} files")
        onDataChanged()
    }

    /** Move a file to the recycle bin instead of deleting it permanently */
    open suspend fun moveFileToRecycleBin(patientFile: PatientFile, retentionDays: Int = DEFAULT_RETENTION_DAYS) {
        if (recycleBinDao == null) {
            delete(patientFile)
            return
        }
        val recycleBinItem = RecycleBinItem(
            itemType = "file",
            originalId = patientFile.id,
            itemData = gson.toJson(patientFile),
            fileName = patientFile.fileName,
            expiresAt = System.currentTimeMillis() + retentionDays * DAY_MS
        )
        recycleBinDao.insert(recycleBinItem)
        patientFileDao.delete(patientFile)
        AppLogger.d(TAG, "Moved file to recycle bin")
        onDataChanged()
    }

    /** Restore a patient, and the files deleted with them, from the recycle bin */
    open suspend fun restorePatient(recycleBinItem: RecycleBinItem) {
        if (recycleBinItem.itemType != "patient" || recycleBinDao == null) return

        val payload = PatientBinPayload.decode(recycleBinItem.itemData, gson)
        val newPatientId = patientDao.insert(payload.patient.copy(id = 0))
        payload.files.forEach { file ->
            patientFileDao.insert(file.copy(id = 0, patientId = newPatientId))
        }
        recycleBinDao.delete(recycleBinItem)
        AppLogger.d(TAG, "Restored patient from recycle bin with ${payload.files.size} files")
        onDataChanged()
    }

    /**
     * Restore a file from the recycle bin.
     * @return false if the file's patient no longer exists (restore the patient first).
     */
    open suspend fun restoreFile(recycleBinItem: RecycleBinItem): Boolean {
        if (recycleBinItem.itemType != "file" || recycleBinDao == null) return false

        val patientFile = gson.fromJson(recycleBinItem.itemData, PatientFile::class.java)
        val patientExists = patientDao.getAllOnce().any { it.id == patientFile.patientId }
        if (!patientExists) {
            AppLogger.w(TAG, "Cannot restore file: its patient is not present")
            return false
        }
        patientFileDao.insert(patientFile.copy(id = 0))
        recycleBinDao.delete(recycleBinItem)
        AppLogger.d(TAG, "Restored file from recycle bin")
        onDataChanged()
        return true
    }

    /** Local files referenced by a bin item (one for a file, all attachments for a patient) */
    private fun filesOf(item: RecycleBinItem): List<PatientFile> = try {
        when (item.itemType) {
            "file" -> listOf(gson.fromJson(item.itemData, PatientFile::class.java))
            "patient" -> PatientBinPayload.decode(item.itemData, gson).files
            else -> emptyList()
        }
    } catch (e: Exception) {
        AppLogger.e(TAG, "Unreadable recycle bin item ${item.id}", e)
        emptyList()
    }

    /** Delete a physical file on disk if it exists. */
    private fun deletePhysicalFile(fileUriString: String?) {
        if (fileUriString.isNullOrBlank()) return
        try {
            val path = Uri.parse(fileUriString).path
            if (!path.isNullOrBlank()) {
                val file = File(path)
                if (file.exists()) file.delete()
            }
        } catch (e: Exception) {
            AppLogger.e(TAG, "Failed to delete physical file", e)
        }
    }

    /** Permanently delete an item from the recycle bin, including file content */
    open suspend fun permanentlyDelete(recycleBinItem: RecycleBinItem) {
        filesOf(recycleBinItem).forEach { deletePhysicalFile(it.uri) }
        recycleBinDao?.delete(recycleBinItem)
        AppLogger.d(TAG, "Permanently deleted from recycle bin: ${recycleBinItem.id}")
        onDataChanged()
    }

    /** Clear all items from the recycle bin */
    open suspend fun clearRecycleBin() {
        recycleBinDao?.getAllOnce()?.forEach { item ->
            filesOf(item).forEach { deletePhysicalFile(it.uri) }
        }
        recycleBinDao?.deleteAll()
        AppLogger.d(TAG, "Cleared recycle bin")
        onDataChanged()
    }

    /** Delete a single file permanently, bypassing the recycle bin */
    open suspend fun delete(patientFile: PatientFile) {
        patientFileDao.delete(patientFile)
        deletePhysicalFile(patientFile.uri)
        AppLogger.d(TAG, "Deleted file permanently")
        onDataChanged()
    }

    /** Permanently remove recycle bin items whose retention period has passed */
    open suspend fun cleanupExpiredRecycleBinItems() {
        val dao = recycleBinDao ?: return
        val now = System.currentTimeMillis()
        val expired = dao.getExpiredItems(now)
        if (expired.isEmpty()) return
        expired.forEach { item -> filesOf(item).forEach { deletePhysicalFile(it.uri) } }
        dao.deleteExpiredItems(now)
        AppLogger.d(TAG, "Cleaned up ${expired.size} expired recycle bin items")
        onDataChanged()
    }
}
