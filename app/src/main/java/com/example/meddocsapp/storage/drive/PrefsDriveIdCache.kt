package com.example.meddocsapp.storage.drive

import android.content.SharedPreferences

/** [DriveIdCache] backed by SharedPreferences, so folder IDs survive restarts. */
class PrefsDriveIdCache(private val prefs: SharedPreferences) : DriveIdCache {
    override fun get(key: String): String? = prefs.getString(PREFIX + key, null)
    override fun set(key: String, value: String?) {
        prefs.edit().apply { if (value == null) remove(PREFIX + key) else putString(PREFIX + key, value) }.apply()
    }

    fun clear() {
        prefs.edit().apply { prefs.all.keys.filter { it.startsWith(PREFIX) }.forEach { remove(it) } }.apply()
    }

    private companion object { const val PREFIX = "drive_id_" }
}
