package com.example.meddocsapp

import android.app.Application
import androidx.work.WorkManager
import com.example.meddocsapp.storage.CloudSyncManager
import com.example.meddocsapp.storage.RoomSyncDataSource
import com.example.meddocsapp.storage.WorkManagerSyncScheduler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Application class: owns the database, repository, backup-file manager and the
 * bring-your-own-storage sync manager.
 */
class MedDocsApplication : Application() {

    companion object {
        private const val TAG = "MedDocsApplication"
    }

    private val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    val database by lazy { AppDatabase.getDatabase(this) }

    /** Syncs to the storage the user connected (Google Drive, ...). */
    val cloudSync by lazy {
        CloudSyncManager(
            context = this,
            dataSource = RoomSyncDataSource(database.patientDao(), database.patientFileDao(), database.recycleBinDao()),
            fileDao = database.patientFileDao(),
            scheduler = WorkManagerSyncScheduler(this)
        )
    }

    val repository by lazy {
        PatientRepository(
            database.patientDao(),
            database.patientFileDao(),
            this,
            database.recycleBinDao(),
            onDataChanged = { cloudSync.requestSync() }
        )
    }

    /** Manual backup files (export / import a .zip anywhere the user chooses). */
    val backupManager by lazy { BackupManager(this) }

    override fun onCreate() {
        super.onCreate()
        AppLogger.init(this)
        SystemBars.register(this)
        AppLogger.i(TAG, "Application started")

        // Retire the old on-device periodic zip backup job from earlier builds.
        WorkManager.getInstance(this).cancelUniqueWork("meddocs_backup_periodic")

        applicationScope.launch {
            try {
                repository.cleanupExpiredRecycleBinItems()
            } catch (e: Exception) {
                AppLogger.e(TAG, "Failed to cleanup expired recycle bin items", e)
            }
        }

        // Catch up on anything changed while the app was closed.
        cloudSync.requestSync()
    }
}
