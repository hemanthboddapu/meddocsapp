package com.example.meddocsapp.storage

import java.io.File
import java.io.IOException

/**
 * A storage account the *user* owns (bring-your-own-storage).
 *
 * MedDocs never runs a server: every provider writes into the user's own account.
 * The phone keeps the working copy; the provider holds:
 *  - one blob per attached document, and
 *  - a single manifest (JSON) describing patients and which blob belongs to which file.
 *
 * Google Drive is the first implementation. OneDrive, Dropbox, etc. can be added
 * by implementing this interface; nothing else in the sync engine needs to change.
 */
interface CloudStorageProvider {
    /** Stable identifier persisted in settings, e.g. "google_drive". */
    val id: String

    /** Name shown to the user, e.g. "Google Drive". */
    val displayName: String

    /** The signed-in account (usually an email address), if the provider can tell. */
    suspend fun accountLabel(): String?

    /** Upload a document and return the provider's ID for it. */
    suspend fun uploadFile(local: File, name: String, mimeType: String): String

    /** Download a document. @throws CloudNotFoundException if it no longer exists. */
    suspend fun downloadFile(remoteId: String, dest: File)

    /** IDs of every document blob MedDocs has stored (excluding trashed ones). */
    suspend fun listFileIds(): Set<String>

    /** Move a blob to the provider's trash (recoverable by the user). Missing blobs are ignored. */
    suspend fun trashFile(remoteId: String)

    /** The manifest JSON, or null if this account has no MedDocs data yet. */
    suspend fun readManifest(): String?

    /** Create or replace the manifest. */
    suspend fun writeManifest(json: String)
}

/** Supplies OAuth access tokens to a provider. */
interface TokenProvider {
    /** A valid access token. @throws CloudAuthException if the user must sign in again. */
    suspend fun token(): String

    /** Tell the token source a token was rejected so the next [token] call fetches a fresh one. */
    suspend fun invalidate(token: String)
}

/** The user has to re-authorise access (revoked, expired consent, signed out). */
class CloudAuthException(message: String, cause: Throwable? = null) : IOException(message, cause)

/** The requested blob no longer exists in the user's storage. */
class CloudNotFoundException(message: String) : IOException(message)

/** The user's storage is full. */
class CloudQuotaException(message: String) : IOException(message)

/** Any other non-retryable error reported by the provider. */
class CloudProviderException(val httpCode: Int, message: String) : IOException(message)

/**
 * The cloud already holds MedDocs data written by a different install.
 * Syncing now would overwrite it, so the user must choose: restore, merge, or overwrite.
 */
class CloudConflictException(val remote: SyncManifest) : Exception("Cloud storage holds data from another device")

/** Restore was requested but the account has no MedDocs data. */
class NoCloudDataException : Exception("No MedDocs data found in this storage")
