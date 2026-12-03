package com.example.meddocsapp

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

/**
 * Data Access Object for PatientFile entity.
 * Provides database operations for patient file records.
 */
@Dao
interface PatientFileDao {

    /** Insert a new patient file record */
    @Insert
    suspend fun insert(patientFile: PatientFile): Long

    /** Update an existing patient file record */
    @Update
    suspend fun update(patientFile: PatientFile)

    /** Get all files for a specific patient */
    @Query("SELECT * FROM patient_files WHERE patientId = :patientId ORDER BY createdAt DESC")
    fun getFilesForPatient(patientId: Long): Flow<List<PatientFile>>

    /** Get only image files for a specific patient (mimeType starts with 'image/') */
    @Query("SELECT * FROM patient_files WHERE patientId = :patientId AND mimeType LIKE 'image/%' ORDER BY createdAt DESC")
    fun getImageFilesForPatient(patientId: Long): Flow<List<PatientFile>>

    /** One-shot snapshot of every file (for sync and backup) */
    @Query("SELECT * FROM patient_files")
    suspend fun getAllOnce(): List<PatientFile>

    /** One-shot snapshot of one patient's files */
    @Query("SELECT * FROM patient_files WHERE patientId = :patientId")
    suspend fun getFilesForPatientOnce(patientId: Long): List<PatientFile>

    /** Number of files that are not yet in the user's cloud storage */
    @Query("SELECT COUNT(*) FROM patient_files WHERE remoteId IS NULL")
    fun getUnsyncedCount(): Flow<Int>

    /** Record the cloud copy of a file */
    @Query("UPDATE patient_files SET remoteId = :remoteId WHERE id = :fileId")
    suspend fun setRemoteId(fileId: Long, remoteId: String?)

    /** Forget all cloud copies (used when the user disconnects their storage) */
    @Query("UPDATE patient_files SET remoteId = NULL")
    suspend fun clearAllRemoteIds()

    /** Delete a patient file record */
    @Delete
    suspend fun delete(patientFile: PatientFile)
}