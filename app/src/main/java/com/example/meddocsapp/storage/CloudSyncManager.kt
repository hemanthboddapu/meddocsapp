package com.example.meddocsapp.storage

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import com.example.meddocsapp.AppLogger
import com.example.meddocsapp.BuildConfig
import com.example.meddocsapp.PatientFileDao
import com.example.meddocsapp.storage.drive.GoogleDriveAuth
import com.example.meddocsapp.storage.drive.GoogleDriveProvider
import com.example.meddocsapp.storage.drive.PrefsDriveIdCache
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.IOException
import java.util.UUID

/** What the UI shows about cloud storage. */
data class CloudSyncState(
    val providerId: String? = null,
    val providerName: String? = null,
    val account: String? = null,
    val lastSyncAt: Long = 0L,
    val running: Boolean = false,
    val progress: String? = null,
    val error: String? = null,
    val needsReauth: Boolean = false,
    /** Another install's data is in the storage; the user must choose what to do. */
    val conflict: SyncManifest? = null,
    val wifiOnly: Boolean = false
) {
    val connected: Boolean get() = providerId != null
}

/**
 * App-wide owner of the bring-your-own-storage connection: remembers which provider the
 * user picked, runs syncs/restores one at a time, and publishes [state] for the UI.
 */
class CloudSyncManager(
    private val context: Context,
    private val dataSource: SyncDataSource,
    private val fileDao: PatientFileDao,
    private val scheduler: SyncScheduler,
    /** Builds the provider for a stored provider ID. Replaceable in tests. */
    private val providerFactory: ((String) -> CloudStorageProvider?)? = null
) {
    private val prefs: SharedPreferences =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val idCache = PrefsDriveIdCache(prefs)
    private val mutex = Mutex()

    val driveAuth by lazy { GoogleDriveAuth(context) }

    private val _state = MutableStateFlow(loadState())
    val state: StateFlow<CloudSyncState> = _state.asStateFlow()

    /** Random per-install ID written into the manifest. */
    val installId: String
        get() = prefs.getString(KEY_INSTALL_ID, null) ?: UUID.randomUUID().toString().also {
            prefs.edit().putString(KEY_INSTALL_ID, it).apply()
        }

    var onboardingDone: Boolean
        get() = prefs.getBoolean(KEY_ONBOARDED, false)
        set(value) = prefs.edit().putBoolean(KEY_ONBOARDED, value).apply()

    private fun loadState() = CloudSyncState(
        providerId = prefs.getString(KEY_PROVIDER, null),
        providerName = prefs.getString(KEY_PROVIDER, null)?.let { providerName(it) },
        account = prefs.getString(KEY_ACCOUNT, null),
        lastSyncAt = prefs.getLong(KEY_LAST_SYNC, 0L),
        error = prefs.getString(KEY_LAST_ERROR, null),
        needsReauth = prefs.getBoolean(KEY_NEEDS_REAUTH, false),
        wifiOnly = prefs.getBoolean(KEY_WIFI_ONLY, false)
    )

    private fun providerName(id: String) = when (id) {
        GoogleDriveProvider.ID -> "Google Drive"
        else -> id
    }

    private fun providerFor(id: String): CloudStorageProvider? = providerFactory?.invoke(id) ?: when (id) {
        GoogleDriveProvider.ID -> GoogleDriveProvider(driveAuth, idCache)
        else -> null
    }

    private fun provider(): CloudStorageProvider? = prefs.getString(KEY_PROVIDER, null)?.let(::providerFor)

    private fun engine(provider: CloudStorageProvider) = CloudSyncEngine(
        provider = provider,
        data = dataSource,
        filesDir = context.filesDir,
        installId = installId,
        appVersion = BuildConfig.VERSION_NAME,
        deviceName = "${Build.MANUFACTURER} ${Build.MODEL}".trim()
    )

    // ------------------------------------------------------------ connection

    /**
     * Called after the user granted Google Drive access.
     * Returns the manifest already in their Drive, if any, so the UI can offer a restore.
     */
    suspend fun onGoogleDriveConnected(): SyncManifest? {
        prefs.edit()
            .putString(KEY_PROVIDER, GoogleDriveProvider.ID)
            .putBoolean(KEY_NEEDS_REAUTH, false)
            .remove(KEY_LAST_ERROR)
            .apply()
        val provider = providerFor(GoogleDriveProvider.ID) ?: return null
        val account = try { provider.accountLabel() } catch (e: Exception) { null }
        prefs.edit().putString(KEY_ACCOUNT, account).apply()
        _state.value = loadState()
        scheduler.schedulePeriodic(wifiOnly = _state.value.wifiOnly)

        val remote = try { engine(provider).peekManifest() } catch (e: Exception) {
            AppLogger.e(TAG, "Could not read Drive manifest", e)
            null
        }
        if (remote != null && remote.installId != installId) {
            _state.update { it.copy(conflict = remote) }
        } else {
            requestSync(immediate = true)
        }
        return remote
    }

    /** Stop syncing. Data already in the user's storage stays there (it is theirs). */
    suspend fun disconnect() {
        if (prefs.getString(KEY_PROVIDER, null) == GoogleDriveProvider.ID && providerFactory == null) driveAuth.revoke()
        scheduler.cancelAll()
        idCache.clear()
        fileDao.clearAllRemoteIds()
        prefs.edit()
            .remove(KEY_PROVIDER).remove(KEY_ACCOUNT).remove(KEY_LAST_SYNC)
            .remove(KEY_LAST_ERROR).remove(KEY_NEEDS_REAUTH)
            .apply()
        _state.value = loadState()
    }

    fun setWifiOnly(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_WIFI_ONLY, enabled).apply()
        _state.update { it.copy(wifiOnly = enabled) }
        if (_state.value.connected) scheduler.schedulePeriodic(wifiOnly = enabled)
    }

    /** Ask for a background sync (debounced). No-op when no storage is connected. */
    fun requestSync(immediate: Boolean = false) {
        val s = _state.value
        if (!s.connected || s.needsReauth || s.conflict != null) return
        scheduler.requestSync(wifiOnly = s.wifiOnly, immediate = immediate)
    }

    // ------------------------------------------------------------ operations

    sealed class Outcome {
        data class Synced(val report: CloudSyncEngine.SyncReport) : Outcome()
        data class Restored(val report: CloudSyncEngine.RestoreReport) : Outcome()
        object NotConnected : Outcome()
        object NeedsReauth : Outcome()
        data class Conflict(val remote: SyncManifest) : Outcome()
        /** Temporary problem (offline, Drive busy) - worth retrying. */
        data class Transient(val message: String) : Outcome()
        data class Failed(val message: String) : Outcome()
    }

    /** Sync now. [force] overwrites another install's data (only after the user agreed). */
    suspend fun syncNow(force: Boolean = false): Outcome = run("Syncing") { engine ->
        val report = engine.sync(force) { step, done, total -> progress(step, done, total) }
        Outcome.Synced(report)
    }

    /** Restore from the connected storage. */
    suspend fun restore(replaceLocal: Boolean): Outcome = run("Restoring") { engine ->
        val report = engine.restore(replaceLocal) { step, done, total -> progress(step, done, total) }
        Outcome.Restored(report)
    }

    private fun progress(step: String, done: Int, total: Int) {
        val text = if (total > 1) "$step ($done of $total)" else step
        _state.update { it.copy(progress = text) }
    }

    private suspend fun run(label: String, block: suspend (CloudSyncEngine) -> Outcome): Outcome {
        val provider = provider() ?: return Outcome.NotConnected
        return mutex.withLock {
            try {
                runLocked(provider, label, block)
            } finally {
                if (_state.value.running) _state.update { it.copy(running = false, progress = null) }
            }
        }
    }

    private suspend fun runLocked(
        provider: CloudStorageProvider,
        label: String,
        block: suspend (CloudSyncEngine) -> Outcome
    ): Outcome {
            _state.update { it.copy(running = true, progress = label, error = null) }
            val outcome = try {
                block(engine(provider)).also {
                    prefs.edit()
                        .putLong(KEY_LAST_SYNC, System.currentTimeMillis())
                        .remove(KEY_LAST_ERROR)
                        .putBoolean(KEY_NEEDS_REAUTH, false)
                        .apply()
                    _state.update { s -> s.copy(conflict = null) }
                }
            } catch (e: CloudConflictException) {
                _state.update { it.copy(conflict = e.remote) }
                Outcome.Conflict(e.remote)
            } catch (e: CloudAuthException) {
                AppLogger.w(TAG, "Cloud auth needed: ${e.message}")
                prefs.edit().putBoolean(KEY_NEEDS_REAUTH, true).putString(KEY_LAST_ERROR, e.message).apply()
                Outcome.NeedsReauth
            } catch (e: CloudQuotaException) {
                prefs.edit().putString(KEY_LAST_ERROR, e.message).apply()
                Outcome.Failed(e.message ?: "Storage full")
            } catch (e: NoCloudDataException) {
                Outcome.Failed(e.message ?: "No data found")
            } catch (e: CloudProviderException) {
                AppLogger.e(TAG, "Provider error", e)
                prefs.edit().putString(KEY_LAST_ERROR, e.message).apply()
                Outcome.Failed(e.message ?: "Storage error")
            } catch (e: IllegalArgumentException) {
                prefs.edit().putString(KEY_LAST_ERROR, e.message).apply()
                Outcome.Failed(e.message ?: "Unreadable data")
            } catch (e: IOException) {
                AppLogger.w(TAG, "Transient sync failure: ${e.message}")
                val msg = "Couldn't reach ${provider.displayName}. Will retry."
                prefs.edit().putString(KEY_LAST_ERROR, msg).apply()
                Outcome.Transient(msg)
            }
            val conflict = _state.value.conflict
            _state.value = loadState().copy(conflict = conflict)
            return outcome
    }

    companion object {
        private const val TAG = "CloudSync"
        const val PREFS = "meddocs_cloud_storage"
        private const val KEY_PROVIDER = "provider"
        private const val KEY_ACCOUNT = "account"
        private const val KEY_LAST_SYNC = "last_sync"
        private const val KEY_LAST_ERROR = "last_error"
        private const val KEY_NEEDS_REAUTH = "needs_reauth"
        private const val KEY_WIFI_ONLY = "wifi_only"
        private const val KEY_INSTALL_ID = "install_id"
        private const val KEY_ONBOARDED = "onboarding_done"
    }
}
