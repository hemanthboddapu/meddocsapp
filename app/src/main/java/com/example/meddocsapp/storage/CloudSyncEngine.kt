package com.example.meddocsapp.storage

import com.example.meddocsapp.Patient
import com.example.meddocsapp.PatientFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import java.io.File
import java.net.URI
import kotlin.coroutines.coroutineContext

/**
 * Mirrors the phone's records into the user's own storage, and restores from it.
 *
 * Model: local-first, single writer.
 *  - Each document is uploaded once; its cloud ID is stored in [PatientFile.remoteId].
 *  - After uploads, the manifest (all patients + file index) is rewritten.
 *  - Blobs that nothing references any more (not live, not in the recycle bin) go to the
 *    provider's trash, where the user can still recover them.
 *  - A manifest written by another install is never overwritten silently:
 *    [sync] throws [CloudConflictException] unless `force` is set.
 *
 * Pure Kotlin (no Android APIs) so it is fully unit-testable.
 */
class CloudSyncEngine(
    private val provider: CloudStorageProvider,
    private val data: SyncDataSource,
    private val filesDir: File,
    private val installId: String,
    private val appVersion: String,
    private val deviceName: String,
    private val clock: () -> Long = System::currentTimeMillis
) {

    data class SyncReport(
        val uploaded: Int,
        val failed: Int,
        val missingLocally: Int,
        val trashed: Int,
        val patients: Int,
        val files: Int
    )

    data class RestoreReport(
        val patientsRestored: Int,
        val patientsSkipped: Int,
        val filesRestored: Int,
        val filesMissing: Int
    )

    /** Progress callback: (step description, done, total). */
    fun interface Progress {
        fun update(step: String, done: Int, total: Int)
    }

    /** The manifest currently in the user's storage, or null if there is none. */
    suspend fun peekManifest(): SyncManifest? = provider.readManifest()?.let { SyncManifest.fromJson(it) }

    /**
     * Upload new documents, rewrite the manifest and trash orphaned blobs.
     *
     * @param force overwrite a manifest written by another install (after the user agreed).
     * @throws CloudConflictException if the storage holds another install's data and [force] is false.
     * @throws CloudAuthException if the user has to sign in again.
     */
    suspend fun sync(force: Boolean = false, progress: Progress = Progress { _, _, _ -> }): SyncReport {
        val remote = peekManifest()
        if (remote != null && remote.installId != installId && !force) {
            throw CloudConflictException(remote)
        }

        // 1. Upload documents that have no cloud copy yet.
        val pending = data.files().filter { it.remoteId == null }
        var uploaded = 0
        var failed = 0
        var missing = 0
        pending.forEachIndexed { index, file ->
            coroutineContext.ensureActive()
            progress.update("Uploading documents", index, pending.size)
            val local = localFile(file.uri)
            if (local == null || !local.isFile) {
                missing++
                return@forEachIndexed
            }
            try {
                val remoteId = provider.uploadFile(local, blobName(file), file.mimeType)
                data.setRemoteId(file.id, remoteId)
                uploaded++
            } catch (e: CancellationException) {
                throw e
            } catch (e: CloudAuthException) {
                throw e
            } catch (e: CloudQuotaException) {
                throw e
            } catch (e: Exception) {
                failed++
            }
        }
        if (pending.isNotEmpty()) progress.update("Uploading documents", pending.size, pending.size)

        // 2. Rewrite the manifest from the current local state.
        progress.update("Saving index", 0, 1)
        val patients = data.patients()
        val files = data.files()
        val manifest = SyncManifest(
            installId = installId,
            appVersion = appVersion,
            deviceName = deviceName,
            updatedAt = clock(),
            patients = patients,
            files = files
        )
        provider.writeManifest(manifest.toJson())

        // 3. Trash blobs nothing refers to. Only when we continued a manifest we can trust
        //    (ours, or one the user chose to overwrite) - never on a blind first write.
        var trashed = 0
        if (remote != null) {
            val keep = (files + data.binnedFiles()).mapNotNull { it.remoteId }.toSet()
            val orphans = provider.listFileIds() - keep
            orphans.forEach { id ->
                coroutineContext.ensureActive()
                try {
                    provider.trashFile(id)
                    trashed++
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // Try again next sync.
                }
            }
        }

        return SyncReport(uploaded, failed, missing, trashed, patients.size, files.size)
    }

    /**
     * Bring the records in the user's storage onto this phone.
     *
     * @param replaceLocal delete this phone's records first. When false, the two sets are
     *   merged; patients that already exist here (same name, bed and creation time) are not duplicated.
     * @throws NoCloudDataException if the storage has no MedDocs data.
     */
    suspend fun restore(replaceLocal: Boolean, progress: Progress = Progress { _, _, _ -> }): RestoreReport {
        val manifest = peekManifest() ?: throw NoCloudDataException()

        if (replaceLocal) {
            val localFiles = data.files()
            data.deleteAllPatients()
            localFiles.forEach { localFile(it.uri)?.delete() }
        }

        val existing = data.patients()
        val existingRemoteIds = data.files().mapNotNull { it.remoteId }.toMutableSet()
        val idMap = HashMap<Long, Long>()
        var patientsRestored = 0
        var patientsSkipped = 0
        manifest.patients.forEach { p ->
            val match = existing.firstOrNull { it.sameRecordAs(p) }
            if (match != null) {
                idMap[p.id] = match.id
                patientsSkipped++
            } else {
                idMap[p.id] = data.insertPatient(p.copy(id = 0))
                patientsRestored++
            }
        }

        filesDir.mkdirs()
        var restored = 0
        var missing = 0
        manifest.files.forEachIndexed { index, f ->
            coroutineContext.ensureActive()
            progress.update("Downloading documents", index, manifest.files.size)
            val newPatientId = idMap[f.patientId]
            val remoteId = f.remoteId
            if (newPatientId == null || remoteId == null) {
                missing++
                return@forEachIndexed
            }
            if (remoteId in existingRemoteIds) return@forEachIndexed // already on this phone

            val dest = File(filesDir, "${clock()}_${index}_${safeName(f.fileName)}")
            try {
                provider.downloadFile(remoteId, dest)
                data.insertFile(
                    f.copy(
                        id = 0,
                        patientId = newPatientId,
                        uri = fileUri(dest),
                        size = dest.length()
                    )
                )
                existingRemoteIds += remoteId
                restored++
            } catch (e: CancellationException) {
                dest.delete()
                throw e
            } catch (e: CloudAuthException) {
                dest.delete()
                throw e
            } catch (e: Exception) {
                dest.delete()
                missing++
            }
        }
        progress.update("Downloading documents", manifest.files.size, manifest.files.size)

        // Take ownership of the cloud copy so future syncs continue from here.
        sync(force = true, progress = progress)

        return RestoreReport(patientsRestored, patientsSkipped, restored, missing)
    }

    private fun Patient.sameRecordAs(other: Patient) =
        name == other.name && bedNumber == other.bedNumber && createdAt == other.createdAt

    companion object {
        /** Name the blob gets in the user's storage: readable, and unique per file row. */
        fun blobName(file: PatientFile) = "${file.patientId}-${file.id}-${safeName(file.fileName)}"

        /** Make a file name safe for local disk and cloud storage. */
        fun safeName(name: String): String {
            val cleaned = name.replace(Regex("[^A-Za-z0-9._-]"), "_").trim('_', '.')
            return cleaned.ifEmpty { "file" }.take(120)
        }

        /** file:// URI string matching what Android's Uri.fromFile produces for safe names. */
        fun fileUri(file: File) = "file://" + file.absolutePath

        /** Resolve a stored file URI (file://... or a bare path) to a File, or null. */
        fun localFile(uri: String?): File? {
            if (uri.isNullOrBlank()) return null
            return try {
                when {
                    uri.startsWith("file:") -> File(URI(uri).path)
                    uri.startsWith("/") -> File(uri)
                    else -> null
                }
            } catch (_: Exception) {
                File(uri.removePrefix("file://"))
            }
        }
    }
}
