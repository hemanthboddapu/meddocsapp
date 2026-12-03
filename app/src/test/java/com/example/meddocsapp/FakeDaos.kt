package com.example.meddocsapp

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map

/**
 * In-memory DAO fakes that mirror the Room queries closely enough for JVM tests:
 * ordering, cascading deletes and auto-generated IDs.
 */
class FakePatientDao : PatientDao {
    val insertedPatients = mutableListOf<Patient>()
    private val patientsFlow = MutableStateFlow<List<Patient>>(emptyList())

    /** Set by the file fake so patient deletes cascade like the foreign key does. */
    var fileDao: FakePatientFileDao? = null

    fun emitPatients() {
        patientsFlow.value = insertedPatients.toList()
    }

    private fun sorted(list: List<Patient>) =
        list.sortedWith(compareBy<Patient> { if (it.status == "Active") 0 else 1 }.thenBy { it.name })

    override suspend fun insert(patient: Patient): Long {
        val newPatient = if (patient.id == 0L) {
            patient.copy(id = (insertedPatients.maxOfOrNull { it.id } ?: 0) + 1)
        } else patient
        insertedPatients.add(newPatient)
        emitPatients()
        return newPatient.id
    }

    override suspend fun update(patient: Patient) {
        val index = insertedPatients.indexOfFirst { it.id == patient.id }
        if (index >= 0) {
            insertedPatients[index] = patient
            emitPatients()
        }
    }

    override fun getAllPatients(): Flow<List<Patient>> = patientsFlow.map { sorted(it) }

    override fun getActivePatients(): Flow<List<Patient>> =
        patientsFlow.map { p -> p.filter { it.status == "Active" }.sortedBy { it.name } }

    override fun getDischargedPatients(): Flow<List<Patient>> =
        patientsFlow.map { p -> p.filter { it.status == "Discharged" }.sortedBy { it.name } }

    override fun searchPatients(query: String): Flow<List<Patient>> = patientsFlow.map { patients ->
        sorted(patients.filter {
            it.name.contains(query, ignoreCase = true) ||
                it.bedNumber.contains(query, ignoreCase = true) ||
                it.patientIdNumber.contains(query, ignoreCase = true) ||
                it.tags.orEmpty().contains(query, ignoreCase = true) ||
                it.problem.orEmpty().contains(query, ignoreCase = true)
        })
    }

    override suspend fun delete(patient: Patient) {
        insertedPatients.removeIf { it.id == patient.id }
        fileDao?.removeForPatient(patient.id)
        emitPatients()
    }

    override fun getFileCount(): Flow<Int> =
        fileDao?.flow?.map { it.size } ?: MutableStateFlow(0)

    override fun getActivePatientCount(): Flow<Int> = patientsFlow.map { p -> p.count { it.status == "Active" } }

    override suspend fun getAllOnce(): List<Patient> = insertedPatients.toList()

    override fun getDischargedPatientCount(): Flow<Int> =
        patientsFlow.map { p -> p.count { it.status == "Discharged" } }
}

class FakePatientFileDao : PatientFileDao {
    val insertedFiles = mutableListOf<PatientFile>()
    internal val flow = MutableStateFlow<List<PatientFile>>(emptyList())

    fun emitFiles() {
        flow.value = insertedFiles.toList()
    }

    internal fun removeForPatient(patientId: Long) {
        insertedFiles.removeIf { it.patientId == patientId }
        emitFiles()
    }

    override suspend fun insert(patientFile: PatientFile): Long {
        val newFile = if (patientFile.id == 0L) {
            patientFile.copy(id = (insertedFiles.maxOfOrNull { it.id } ?: 0) + 1)
        } else patientFile
        insertedFiles.add(newFile)
        emitFiles()
        return newFile.id
    }

    override suspend fun update(patientFile: PatientFile) {
        val index = insertedFiles.indexOfFirst { it.id == patientFile.id }
        if (index >= 0) {
            insertedFiles[index] = patientFile
            emitFiles()
        }
    }

    override fun getFilesForPatient(patientId: Long): Flow<List<PatientFile>> =
        flow.map { files -> files.filter { it.patientId == patientId }.sortedByDescending { it.createdAt } }

    override fun getImageFilesForPatient(patientId: Long): Flow<List<PatientFile>> =
        flow.map { files ->
            files.filter { it.patientId == patientId && it.mimeType.startsWith("image/") }
                .sortedByDescending { it.createdAt }
        }

    override suspend fun getAllOnce(): List<PatientFile> = insertedFiles.toList()

    override suspend fun getFilesForPatientOnce(patientId: Long): List<PatientFile> =
        insertedFiles.filter { it.patientId == patientId }

    override fun getUnsyncedCount(): Flow<Int> = flow.map { f -> f.count { it.remoteId == null } }

    override suspend fun setRemoteId(fileId: Long, remoteId: String?) {
        val index = insertedFiles.indexOfFirst { it.id == fileId }
        if (index >= 0) {
            insertedFiles[index] = insertedFiles[index].copy(remoteId = remoteId)
            emitFiles()
        }
    }

    override suspend fun clearAllRemoteIds() {
        insertedFiles.replaceAll { it.copy(remoteId = null) }
        emitFiles()
    }

    override suspend fun delete(patientFile: PatientFile) {
        insertedFiles.removeIf { it.id == patientFile.id }
        emitFiles()
    }
}

class FakeRecycleBinDao : RecycleBinDao {
    val items = mutableListOf<RecycleBinItem>()
    private val flow = MutableStateFlow<List<RecycleBinItem>>(emptyList())

    private fun emit() {
        flow.value = items.sortedByDescending { it.deletedAt }
    }

    override suspend fun insert(item: RecycleBinItem) {
        items.add(if (item.id == 0L) item.copy(id = (items.maxOfOrNull { it.id } ?: 0) + 1) else item)
        emit()
    }

    override suspend fun delete(item: RecycleBinItem) {
        items.removeIf { it.id == item.id }
        emit()
    }

    override fun getAllItems(): Flow<List<RecycleBinItem>> = flow

    override suspend fun getExpiredItems(currentTime: Long) = items.filter { it.expiresAt < currentTime }

    override suspend fun deleteExpiredItems(currentTime: Long) {
        items.removeIf { it.expiresAt < currentTime }
        emit()
    }

    override suspend fun deleteAll() {
        items.clear()
        emit()
    }

    override fun getItemCount(): Flow<Int> = flow.map { it.size }

    override suspend fun getItemByOriginalId(originalId: Long, itemType: String) =
        items.firstOrNull { it.originalId == originalId && it.itemType == itemType }

    override suspend fun getAllOnce(): List<RecycleBinItem> = items.sortedByDescending { it.deletedAt }
}

/** Wire the two fakes so deleting a patient cascades to their files. */
fun linkedDaos(): Pair<FakePatientDao, FakePatientFileDao> {
    val files = FakePatientFileDao()
    val patients = FakePatientDao().also { it.fileDao = files }
    return patients to files
}
