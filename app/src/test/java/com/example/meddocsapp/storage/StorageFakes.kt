package com.example.meddocsapp.storage

import com.example.meddocsapp.Patient
import com.example.meddocsapp.PatientFile
import java.io.File
import java.io.IOException

/** In-memory "user's cloud storage" with switches for failure injection. */
class FakeCloudProvider : CloudStorageProvider {
    override val id = "fake"
    override val displayName = "Fake Cloud"

    val blobs = linkedMapOf<String, ByteArray>()
    val blobNames = linkedMapOf<String, String>()
    val trashed = mutableListOf<String>()
    var manifest: String? = null
    var manifestWrites = 0
    var account: String? = "user@example.test"
    private var nextId = 1

    /** Throw this from uploadFile for files whose name contains the key. */
    val uploadFailures = mutableMapOf<String, Exception>()
    /** Throw this from downloadFile for these remote IDs. */
    val downloadFailures = mutableMapOf<String, Exception>()
    var trashFailure: Exception? = null
    var readManifestFailure: Exception? = null
    var listFailure: Exception? = null
    val uploadCalls = mutableListOf<String>()

    fun putBlob(content: String, name: String = "blob"): String {
        val id = "r${nextId++}"
        blobs[id] = content.toByteArray()
        blobNames[id] = name
        return id
    }

    override suspend fun accountLabel() = account

    override suspend fun uploadFile(local: File, name: String, mimeType: String): String {
        uploadCalls += name
        uploadFailures.entries.firstOrNull { name.contains(it.key) }?.let { throw it.value }
        val id = "r${nextId++}"
        blobs[id] = local.readBytes()
        blobNames[id] = name
        return id
    }

    override suspend fun downloadFile(remoteId: String, dest: File) {
        downloadFailures[remoteId]?.let { throw it }
        val bytes = blobs[remoteId] ?: throw CloudNotFoundException("missing $remoteId")
        dest.parentFile?.mkdirs()
        dest.writeBytes(bytes)
    }

    override suspend fun listFileIds(): Set<String> {
        listFailure?.let { throw it }
        return blobs.keys.toSet()
    }

    override suspend fun trashFile(remoteId: String) {
        trashFailure?.let { throw it }
        if (blobs.remove(remoteId) != null) trashed += remoteId
    }

    override suspend fun readManifest(): String? {
        readManifestFailure?.let { throw it }
        return manifest
    }

    override suspend fun writeManifest(json: String) {
        manifest = json
        manifestWrites++
    }

    fun manifestObj() = SyncManifest.fromJson(manifest!!)
}

/** In-memory local database for the sync engine. Deleting a patient cascades to files. */
class FakeSyncDataSource : SyncDataSource {
    val patientList = mutableListOf<Patient>()
    val fileList = mutableListOf<PatientFile>()
    val binned = mutableListOf<PatientFile>()

    override suspend fun patients() = patientList.toList()
    override suspend fun files() = fileList.toList()
    override suspend fun binnedFiles() = binned.toList()

    override suspend fun setRemoteId(fileId: Long, remoteId: String?) {
        val i = fileList.indexOfFirst { it.id == fileId }
        if (i >= 0) fileList[i] = fileList[i].copy(remoteId = remoteId)
    }

    override suspend fun insertPatient(patient: Patient): Long {
        val id = (patientList.maxOfOrNull { it.id } ?: 0) + 1
        patientList += patient.copy(id = id)
        return id
    }

    override suspend fun insertFile(file: PatientFile): Long {
        val id = (fileList.maxOfOrNull { it.id } ?: 0) + 1
        fileList += file.copy(id = id)
        return id
    }

    override suspend fun deleteAllPatients() {
        patientList.clear()
        fileList.clear()
    }

    fun addPatient(name: String, bed: String = "1", createdAt: Long = 1000L): Patient {
        val p = Patient(id = (patientList.maxOfOrNull { it.id } ?: 0) + 1, name = name, bedNumber = bed, status = "Active", createdAt = createdAt)
        patientList += p
        return p
    }

    fun addFile(patient: Patient, local: File?, name: String = "doc.jpg", remoteId: String? = null): PatientFile {
        val f = PatientFile(
            id = (fileList.maxOfOrNull { it.id } ?: 0) + 1,
            patientId = patient.id,
            uri = local?.let { CloudSyncEngine.fileUri(it) } ?: "file:///nonexistent/$name",
            mimeType = "image/jpeg",
            fileName = name,
            size = local?.length() ?: 0,
            createdAt = 5000L,
            remoteId = remoteId
        )
        fileList += f
        return f
    }
}

class TransientException : IOException("network down")
