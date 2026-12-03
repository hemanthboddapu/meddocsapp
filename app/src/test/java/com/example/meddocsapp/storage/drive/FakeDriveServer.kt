package com.example.meddocsapp.storage.drive

import com.example.meddocsapp.storage.TokenProvider
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.RecordedRequest

/**
 * A small stand-in for the Drive v3 REST API, enough to exercise [GoogleDriveProvider]:
 * metadata search by appProperties/parents, folder creation, resumable and media uploads,
 * downloads, trashing, paging and bearer-token checks.
 */
class FakeDriveServer : Dispatcher() {

    data class Item(
        val id: String,
        var name: String,
        val mimeType: String,
        val parents: List<String>,
        val appProperties: Map<String, String>,
        var content: ByteArray = ByteArray(0),
        var trashed: Boolean = false,
        val createdSeq: Int
    ) {
        val isFolder get() = mimeType == FOLDER
    }

    companion object {
        const val FOLDER = "application/vnd.google-apps.folder"
    }

    private val gson = Gson()
    val items = linkedMapOf<String, Item>()
    private val sessions = HashMap<String, Map<String, Any?>>()
    private var seq = 0

    /** Only this bearer token is accepted. */
    @Volatile var validToken = "token-1"
    var email: String? = "doctor@example.test"
    var pageSize = 2

    /** Responses returned (in order) before normal handling. */
    val injected = ArrayDeque<MockResponse>()
    val log = mutableListOf<String>()

    fun folders(tag: String) = items.values.filter { it.isFolder && it.appProperties["meddocs"] == tag && !it.trashed }
    fun blobs() = items.values.filter { it.appProperties["meddocs"] == "blob" }
    fun manifests() = items.values.filter { it.appProperties["meddocs"] == "manifest" && !it.trashed }

    fun seedFolder(name: String, tag: String, parent: String? = null): Item = add(name, FOLDER, listOfNotNull(parent), mapOf("meddocs" to tag))

    fun add(name: String, mime: String, parents: List<String>, props: Map<String, String>, content: ByteArray = ByteArray(0)): Item {
        val id = "id${++seq}"
        return Item(id, name, mime, parents, props, content, createdSeq = seq).also { items[id] = it }
    }

    override fun dispatch(request: RecordedRequest): MockResponse = synchronized(this) {
        val url = request.requestUrl!!
        val path = url.encodedPath
        log += "${request.method} $path"
        injected.removeFirstOrNull()?.let { return it }

        if (request.getHeader("Authorization") != "Bearer $validToken") {
            return error(401, "Invalid Credentials", "authError")
        }

        return when {
            request.method == "GET" && path == "/drive/v3/about" ->
                json(mapOf("user" to mapOf("emailAddress" to email, "displayName" to "Dr Test")))

            request.method == "GET" && path == "/drive/v3/files" -> list(url.queryParameter("q").orEmpty(), url.queryParameter("pageToken"))

            request.method == "POST" && path == "/drive/v3/files" -> {
                val meta = parseMap(request.body.readUtf8())
                val parents = (meta["parents"] as? List<*>)?.map { it.toString() }.orEmpty()
                if (parents.any { items[it]?.trashed != false }) return error(404, "File not found: parent", "notFound")
                val item = add(meta["name"].toString(), meta["mimeType"]?.toString() ?: "application/octet-stream", parents, props(meta))
                json(mapOf("id" to item.id))
            }

            request.method == "POST" && path == "/upload/drive/v3/files" && url.queryParameter("uploadType") == "resumable" -> {
                val meta = parseMap(request.body.readUtf8())
                val parents = (meta["parents"] as? List<*>)?.map { it.toString() }.orEmpty()
                if (parents.any { items[it]?.trashed != false }) return error(404, "File not found: parent", "notFound")
                val session = "s${++seq}"
                sessions[session] = meta + ("_mime" to request.getHeader("X-Upload-Content-Type"))
                val location = url.newBuilder().encodedPath("/upload/session/$session").query(null).build()
                MockResponse().setResponseCode(200).setHeader("Location", location.toString())
            }

            request.method == "PUT" && path.startsWith("/upload/session/") -> {
                val meta = sessions.remove(path.substringAfterLast('/')) ?: return error(404, "No session", "notFound")
                val parents = (meta["parents"] as? List<*>)?.map { it.toString() }.orEmpty()
                val item = add(
                    meta["name"].toString(),
                    meta["mimeType"]?.toString() ?: meta["_mime"]?.toString() ?: "application/octet-stream",
                    parents, props(meta), request.body.readByteArray()
                )
                json(mapOf("id" to item.id))
            }

            request.method == "PATCH" && path.startsWith("/upload/drive/v3/files/") -> {
                val item = items[path.substringAfterLast('/')]?.takeIf { !it.trashed } ?: return error(404, "File not found", "notFound")
                item.content = request.body.readByteArray()
                json(mapOf("id" to item.id))
            }

            request.method == "PATCH" && path.startsWith("/drive/v3/files/") -> {
                val item = items[path.substringAfterLast('/')] ?: return error(404, "File not found", "notFound")
                if (parseMap(request.body.readUtf8())["trashed"] == true) item.trashed = true
                json(mapOf("id" to item.id))
            }

            request.method == "GET" && path.startsWith("/drive/v3/files/") && url.queryParameter("alt") == "media" -> {
                val item = items[path.substringAfterLast('/')]?.takeIf { !it.trashed } ?: return error(404, "File not found", "notFound")
                MockResponse().setResponseCode(200).setBody(okio.Buffer().write(item.content))
            }

            else -> error(400, "Unexpected ${request.method} $path", "badRequest")
        }
    }

    private fun list(q: String, pageToken: String?): MockResponse {
        val tag = Regex("value='(\\w+)'").find(q)?.groupValues?.get(1)
        val parent = Regex("'([^']+)' in parents").find(q)?.groupValues?.get(1)
        val foldersOnly = q.contains("mimeType = '$FOLDER'")
        val filesOnly = q.contains("mimeType != '$FOLDER'")
        val matches = items.values
            .filter { !it.trashed }
            .filter { tag == null || it.appProperties["meddocs"] == tag }
            .filter { parent == null || parent in it.parents }
            .filter { !foldersOnly || it.isFolder }
            .filter { !filesOnly || !it.isFolder }
            .sortedBy { it.createdSeq }
        val start = pageToken?.toInt() ?: 0
        val page = matches.drop(start).take(pageSize)
        val next = if (start + pageSize < matches.size) (start + pageSize).toString() else null
        return json(mapOf("files" to page.map { mapOf("id" to it.id, "name" to it.name) }, "nextPageToken" to next))
    }

    private fun props(meta: Map<String, Any?>): Map<String, String> =
        (meta["appProperties"] as? Map<*, *>)?.entries?.associate { it.key.toString() to it.value.toString() }.orEmpty()

    private fun parseMap(body: String): Map<String, Any?> =
        gson.fromJson(body, object : TypeToken<Map<String, Any?>>() {}.type) ?: emptyMap()

    fun json(body: Any): MockResponse =
        MockResponse().setResponseCode(200).setHeader("Content-Type", "application/json").setBody(gson.toJson(body))

    fun error(code: Int, message: String, reason: String): MockResponse = MockResponse()
        .setResponseCode(code)
        .setHeader("Content-Type", "application/json")
        .setBody(gson.toJson(mapOf("error" to mapOf("code" to code, "message" to message, "errors" to listOf(mapOf("reason" to reason))))))
}

/** Token source that hands out "token-N" and moves to N+1 when a token is invalidated. */
class FakeTokens(var generation: Int = 1) : TokenProvider {
    val invalidated = mutableListOf<String>()
    var failWith: Exception? = null

    override suspend fun token(): String {
        failWith?.let { throw it }
        return "token-$generation"
    }

    override suspend fun invalidate(token: String) {
        invalidated += token
        generation++
    }
}
