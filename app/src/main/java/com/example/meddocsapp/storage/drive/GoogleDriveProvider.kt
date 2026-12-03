package com.example.meddocsapp.storage.drive

import com.example.meddocsapp.storage.CloudAuthException
import com.example.meddocsapp.storage.CloudNotFoundException
import com.example.meddocsapp.storage.CloudProviderException
import com.example.meddocsapp.storage.CloudQuotaException
import com.example.meddocsapp.storage.CloudStorageProvider
import com.example.meddocsapp.storage.TokenProvider
import com.google.gson.Gson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

/** JSON shapes used with the Drive v3 REST API. */
object DriveModels {
    data class DriveFile(val id: String? = null, val name: String? = null)
    data class FileList(val files: List<DriveFile>? = null, val nextPageToken: String? = null)
    data class About(val user: User? = null)
    data class User(val emailAddress: String? = null, val displayName: String? = null)
    data class ErrorBody(val error: ErrorInfo? = null)
    data class ErrorInfo(val code: Int = 0, val message: String? = null, val errors: List<ErrorItem>? = null)
    data class ErrorItem(val reason: String? = null)
}

/** Remembers Drive folder/file IDs between runs so we do not search Drive every sync. */
interface DriveIdCache {
    operator fun get(key: String): String?
    operator fun set(key: String, value: String?)
}

class InMemoryDriveIdCache : DriveIdCache {
    private val map = HashMap<String, String>()
    override fun get(key: String) = map[key]
    override fun set(key: String, value: String?) {
        if (value == null) map.remove(key) else map[key] = value
    }
}

/**
 * Google Drive implementation of bring-your-own-storage.
 *
 * Layout in the user's Drive (visible, so they can see and own their data):
 *
 *     MedDocs/
 *       meddocs-data.json      <- manifest
 *       Documents/             <- one file per attached document
 *
 * Uses only the `drive.file` scope: MedDocs can see the files it created and nothing else
 * in the user's Drive. Items are found through private `appProperties` tags, so renaming or
 * moving the folder does not break sync.
 */
class GoogleDriveProvider(
    private val tokens: TokenProvider,
    private val cache: DriveIdCache = InMemoryDriveIdCache(),
    private val http: OkHttpClient = defaultClient(),
    apiBase: String = "https://www.googleapis.com/"
) : CloudStorageProvider {

    override val id = ID
    override val displayName = "Google Drive"

    private val base: HttpUrl = apiBase.toHttpUrl()
    private val gson = Gson()

    companion object {
        const val ID = "google_drive"
        const val SCOPE_DRIVE_FILE = "https://www.googleapis.com/auth/drive.file"

        const val ROOT_FOLDER_NAME = "MedDocs"
        const val DOCS_FOLDER_NAME = "Documents"
        const val MANIFEST_NAME = "meddocs-data.json"

        private const val TAG_KEY = "meddocs"
        private const val TAG_ROOT = "root"
        private const val TAG_DOCS = "documents"
        private const val TAG_MANIFEST = "manifest"
        private const val TAG_BLOB = "blob"

        private const val FOLDER_MIME = "application/vnd.google-apps.folder"
        private val JSON = "application/json; charset=UTF-8".toMediaType()

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS)
            .writeTimeout(300, TimeUnit.SECONDS)
            .build()
    }

    // ---------------------------------------------------------------- public API

    override suspend fun accountLabel(): String? = io {
        val about = getJson(
            url("drive/v3/about") { addQueryParameter("fields", "user(emailAddress,displayName)") },
            DriveModels.About::class.java
        )
        about.user?.emailAddress ?: about.user?.displayName
    }

    override suspend fun uploadFile(local: File, name: String, mimeType: String): String = io {
        withFolderRetry { docsFolder ->
            uploadNew(
                metadata = mapOf(
                    "name" to name,
                    "parents" to listOf(docsFolder),
                    "appProperties" to mapOf(TAG_KEY to TAG_BLOB)
                ),
                body = local.asRequestBody(mimeType.toMediaTypeOrOctet()),
                mimeType = mimeType,
                length = local.length()
            )
        }
    }

    override suspend fun downloadFile(remoteId: String, dest: File) = io {
        val tmp = File(dest.parentFile, dest.name + ".part")
        execute(Request.Builder().url(url("drive/v3/files/$remoteId") { addQueryParameter("alt", "media") }).get()) { resp ->
            dest.parentFile?.mkdirs()
            tmp.outputStream().use { out -> resp.body!!.byteStream().copyTo(out) }
        }
        if (!tmp.renameTo(dest)) {
            tmp.copyTo(dest, overwrite = true)
            tmp.delete()
        }
    }

    override suspend fun listFileIds(): Set<String> = io {
        val folder = docsFolderId()
        val ids = HashSet<String>()
        var pageToken: String? = null
        do {
            val page = getJson(url("drive/v3/files") {
                addQueryParameter("q", "'$folder' in parents and trashed = false")
                addQueryParameter("fields", "nextPageToken,files(id)")
                addQueryParameter("pageSize", "1000")
                addQueryParameter("spaces", "drive")
                pageToken?.let { addQueryParameter("pageToken", it) }
            }, DriveModels.FileList::class.java)
            page.files.orEmpty().mapNotNullTo(ids) { it.id }
            pageToken = page.nextPageToken
        } while (pageToken != null)
        ids
    }

    override suspend fun trashFile(remoteId: String) = io {
        try {
            execute(
                Request.Builder().url(url("drive/v3/files/$remoteId"))
                    .patch(gson.toJson(mapOf("trashed" to true)).toRequestBody(JSON))
            ) { }
        } catch (_: CloudNotFoundException) {
            // Already gone.
        }
    }

    override suspend fun readManifest(): String? = io {
        val id = manifestId() ?: return@io null
        try {
            execute(Request.Builder().url(url("drive/v3/files/$id") { addQueryParameter("alt", "media") }).get()) {
                it.body!!.string()
            }
        } catch (_: CloudNotFoundException) {
            cache[KEY_MANIFEST] = null
            null
        }
    }

    override suspend fun writeManifest(json: String) = io {
        val bytes = json.toByteArray(Charsets.UTF_8)
        val existing = manifestId()
        if (existing != null) {
            try {
                execute(
                    Request.Builder()
                        .url(url("upload/drive/v3/files/$existing") {
                            addQueryParameter("uploadType", "media")
                            addQueryParameter("fields", "id")
                        })
                        .patch(bytes.toRequestBody(JSON))
                ) { }
                return@io
            } catch (_: CloudNotFoundException) {
                cache[KEY_MANIFEST] = null
            }
        }
        val newId = withFolderRetry(useRoot = true) { root ->
            uploadNew(
                metadata = mapOf(
                    "name" to MANIFEST_NAME,
                    "parents" to listOf(root),
                    "mimeType" to "application/json",
                    "appProperties" to mapOf(TAG_KEY to TAG_MANIFEST)
                ),
                body = bytes.toRequestBody(JSON),
                mimeType = "application/json",
                length = bytes.size.toLong()
            )
        }
        cache[KEY_MANIFEST] = newId
    }

    // ---------------------------------------------------------------- folders & lookup

    private val KEY_ROOT = "root_folder"
    private val KEY_DOCS = "docs_folder"
    private val KEY_MANIFEST = "manifest_file"

    private fun rootFolderId(): String = cache[KEY_ROOT] ?: run {
        val id = findTagged(TAG_ROOT, folder = true, parent = null)
            ?: createFolder(ROOT_FOLDER_NAME, TAG_ROOT, parent = null)
        cache[KEY_ROOT] = id
        id
    }

    private fun docsFolderId(): String = cache[KEY_DOCS] ?: run {
        val root = rootFolderId()
        val id = findTagged(TAG_DOCS, folder = true, parent = root)
            ?: createFolder(DOCS_FOLDER_NAME, TAG_DOCS, parent = root)
        cache[KEY_DOCS] = id
        id
    }

    private fun manifestId(): String? = cache[KEY_MANIFEST] ?: run {
        val id = findTagged(TAG_MANIFEST, folder = false, parent = null)
        if (id != null) cache[KEY_MANIFEST] = id
        id
    }

    /** Run [block] with a folder ID; if Drive says the folder is gone, forget it and retry once. */
    private fun <T> withFolderRetry(useRoot: Boolean = false, block: (String) -> T): T {
        fun folder() = if (useRoot) rootFolderId() else docsFolderId()
        return try {
            block(folder())
        } catch (e: CloudNotFoundException) {
            cache[KEY_ROOT] = null
            cache[KEY_DOCS] = null
            block(folder())
        }
    }

    private fun findTagged(tag: String, folder: Boolean, parent: String?): String? {
        val q = buildString {
            append("appProperties has { key='$TAG_KEY' and value='$tag' } and trashed = false")
            append(if (folder) " and mimeType = '$FOLDER_MIME'" else " and mimeType != '$FOLDER_MIME'")
            if (parent != null) append(" and '$parent' in parents")
        }
        val list = getJson(url("drive/v3/files") {
            addQueryParameter("q", q)
            addQueryParameter("fields", "files(id,name)")
            addQueryParameter("orderBy", "createdTime")
            addQueryParameter("spaces", "drive")
        }, DriveModels.FileList::class.java)
        return list.files?.firstOrNull()?.id
    }

    private fun createFolder(name: String, tag: String, parent: String?): String {
        val meta = buildMap<String, Any> {
            put("name", name)
            put("mimeType", FOLDER_MIME)
            put("appProperties", mapOf(TAG_KEY to tag))
            if (parent != null) put("parents", listOf(parent))
        }
        return execute(
            Request.Builder().url(url("drive/v3/files") { addQueryParameter("fields", "id") })
                .post(gson.toJson(meta).toRequestBody(JSON))
        ) { resp -> parse(resp, DriveModels.DriveFile::class.java).id }
            ?: throw IOException("Drive did not return a folder ID")
    }

    /** Resumable upload: works for large videos and survives slow connections. */
    private fun uploadNew(metadata: Map<String, Any>, body: RequestBody, mimeType: String, length: Long): String {
        val sessionUrl = execute(
            Request.Builder()
                .url(url("upload/drive/v3/files") {
                    addQueryParameter("uploadType", "resumable")
                    addQueryParameter("fields", "id")
                })
                .header("X-Upload-Content-Type", mimeType)
                .header("X-Upload-Content-Length", length.toString())
                .post(gson.toJson(metadata).toRequestBody(JSON))
        ) { resp -> resp.header("Location") } ?: throw IOException("Drive did not start an upload session")

        return execute(Request.Builder().url(sessionUrl).put(body)) { resp ->
            parse(resp, DriveModels.DriveFile::class.java).id
        } ?: throw IOException("Drive did not return a file ID")
    }

    // ---------------------------------------------------------------- HTTP plumbing

    private fun url(path: String, query: HttpUrl.Builder.() -> Unit = {}): HttpUrl =
        base.newBuilder().addPathSegments(path).apply(query).build()

    private fun <T> getJson(url: HttpUrl, type: Class<T>): T =
        execute(Request.Builder().url(url).get()) { parse(it, type) }

    private fun <T> parse(resp: Response, type: Class<T>): T =
        gson.fromJson(resp.body!!.charStream(), type) ?: throw IOException("Empty response from Drive")

    /**
     * Send a request with a bearer token. A 401 invalidates the token and retries once;
     * a second 401 means the user has to authorise again.
     */
    private fun <T> execute(builder: Request.Builder, onSuccess: (Response) -> T): T {
        var token = blockingToken()
        repeat(2) { attempt ->
            val response = http.newCall(builder.header("Authorization", "Bearer $token").build()).execute()
            response.use { resp ->
                if (resp.isSuccessful) return onSuccess(resp)
                val code = resp.code
                val bodyText = try { resp.body?.string().orEmpty() } catch (_: Exception) { "" }
                val error = try { gson.fromJson(bodyText, DriveModels.ErrorBody::class.java)?.error } catch (_: Exception) { null }
                val reasons = error?.errors.orEmpty().mapNotNull { it.reason }
                when {
                    code == 401 && attempt == 0 -> {
                        blockingInvalidate(token)
                        token = blockingToken()
                    }
                    code == 401 -> throw CloudAuthException("Google Drive access was revoked or expired")
                    code == 404 -> throw CloudNotFoundException(error?.message ?: "Not found in Google Drive")
                    code == 403 && reasons.any { it == "storageQuotaExceeded" || it == "quotaExceeded" } ->
                        throw CloudQuotaException("Your Google Drive is full")
                    code == 403 && reasons.any { it.contains("insufficient", ignoreCase = true) || it == "forbidden" } ->
                        throw CloudAuthException("MedDocs no longer has permission to use Google Drive")
                    code == 429 || code >= 500 || (code == 403 && reasons.any { it.contains("rateLimit", true) }) ->
                        throw IOException("Google Drive is busy (HTTP $code). Will retry.")
                    else -> throw CloudProviderException(code, error?.message ?: "Google Drive error (HTTP $code)")
                }
            }
        }
        throw CloudAuthException("Google Drive access was revoked or expired")
    }

    private fun blockingToken(): String = kotlinx.coroutines.runBlocking { tokens.token() }
    private fun blockingInvalidate(token: String) = kotlinx.coroutines.runBlocking { tokens.invalidate(token) }

    private fun String.toMediaTypeOrOctet() = try {
        toMediaType()
    } catch (_: IllegalArgumentException) {
        "application/octet-stream".toMediaType()
    }

    private suspend fun <T> io(block: () -> T): T = withContext(Dispatchers.IO) { block() }
}
