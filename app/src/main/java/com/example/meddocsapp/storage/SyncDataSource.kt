package com.example.meddocsapp.storage

import com.example.meddocsapp.Patient
import com.example.meddocsapp.PatientBinPayload
import com.example.meddocsapp.PatientDao
import com.example.meddocsapp.PatientFile
import com.example.meddocsapp.PatientFileDao
import com.example.meddocsapp.RecycleBinDao
import com.google.gson.Gson

/** The local data the sync engine reads and writes. Kept small so it is easy to fake in tests. */
interface SyncDataSource {
    suspend fun patients(): List<Patient>
    suspend fun files(): List<PatientFile>
    /** Files held by recycle-bin items; their cloud blobs must not be trashed yet. */
    suspend fun binnedFiles(): List<PatientFile>
    suspend fun setRemoteId(fileId: Long, remoteId: String?)
    suspend fun insertPatient(patient: Patient): Long
    suspend fun insertFile(file: PatientFile): Long
    /** Delete every patient (file rows cascade). Physical files are the caller's job. */
    suspend fun deleteAllPatients()
}

class RoomSyncDataSource(
    private val patientDao: PatientDao,
    private val fileDao: PatientFileDao,
    private val binDao: RecycleBinDao,
    private val gson: Gson = Gson()
) : SyncDataSource {
    override suspend fun patients() = patientDao.getAllOnce()
    override suspend fun files() = fileDao.getAllOnce()

    override suspend fun binnedFiles(): List<PatientFile> = binDao.getAllOnce().flatMap { item ->
        try {
            when (item.itemType) {
                "file" -> listOf(gson.fromJson(item.itemData, PatientFile::class.java))
                "patient" -> PatientBinPayload.decode(item.itemData, gson).files
                else -> emptyList()
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    override suspend fun setRemoteId(fileId: Long, remoteId: String?) = fileDao.setRemoteId(fileId, remoteId)
    override suspend fun insertPatient(patient: Patient) = patientDao.insert(patient)
    override suspend fun insertFile(file: PatientFile) = fileDao.insert(file)
    override suspend fun deleteAllPatients() {
        patientDao.getAllOnce().forEach { patientDao.delete(it) }
    }
}
