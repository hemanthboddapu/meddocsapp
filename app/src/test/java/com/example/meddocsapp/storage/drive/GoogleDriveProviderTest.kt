package com.example.meddocsapp.storage.drive

import com.example.meddocsapp.storage.CloudAuthException
import com.example.meddocsapp.storage.CloudNotFoundException
import com.example.meddocsapp.storage.CloudProviderException
import com.example.meddocsapp.storage.CloudQuotaException
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class GoogleDriveProviderTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var server: MockWebServer
    private lateinit var drive: FakeDriveServer
    private lateinit var tokens: FakeTokens
    private lateinit var cache: InMemoryDriveIdCache
    private lateinit var provider: GoogleDriveProvider

    @Before
    fun setUp() {
        drive = FakeDriveServer()
        server = MockWebServer().apply { dispatcher = drive; start() }
        tokens = FakeTokens()
        cache = InMemoryDriveIdCache()
        provider = newProvider()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun newProvider() = GoogleDriveProvider(tokens, cache, GoogleDriveProvider.defaultClient(), server.url("/").toString())

    private fun file(name: String, content: String) = File(tmp.root, name).apply { writeText(content) }

    private fun expectThrows(block: suspend () -> Unit): Throwable {
        try {
            runBlocking { block() }
        } catch (t: Throwable) {
            return t
        }
        fail("Expected an exception")
        throw AssertionError()
    }

    // ------------------------------------------------------------ layout

    @Test
    fun `first upload creates a visible MedDocs folder with a Documents subfolder`() = runBlocking {
        val id = provider.uploadFile(file("a.jpg", "AAA"), "1-1-a.jpg", "image/jpeg")

        val root = drive.folders("root").single()
        val docs = drive.folders("documents").single()
        assertEquals(GoogleDriveProvider.ROOT_FOLDER_NAME, root.name)
        assertTrue(root.parents.isEmpty())
        assertEquals(GoogleDriveProvider.DOCS_FOLDER_NAME, docs.name)
        assertEquals(listOf(root.id), docs.parents)

        val blob = drive.items[id]!!
        assertEquals("1-1-a.jpg", blob.name)
        assertEquals(listOf(docs.id), blob.parents)
        assertEquals("blob", blob.appProperties["meddocs"])
        assertEquals("image/jpeg", blob.mimeType)
        assertEquals("AAA", String(blob.content))
    }

    @Test
    fun `later uploads reuse cached folders`() = runBlocking {
        provider.uploadFile(file("a", "1"), "a", "image/jpeg")
        val before = drive.log.size

        provider.uploadFile(file("b", "2"), "b", "image/jpeg")

        val after = drive.log.drop(before)
        assertEquals(2, after.size)
        assertEquals("POST /upload/drive/v3/files", after[0])
        assertTrue(after[1].startsWith("PUT /upload/session/"))
        assertEquals(1, drive.folders("root").size)
        assertEquals(1, drive.folders("documents").size)
    }

    @Test
    fun `existing folders are found by tag, even if renamed`() = runBlocking {
        val root = drive.seedFolder("My renamed records", "root")
        val docs = drive.seedFolder("Docs", "documents", root.id)

        val id = provider.uploadFile(file("a", "1"), "a", "image/jpeg")

        assertEquals(listOf(docs.id), drive.items[id]!!.parents)
        assertEquals(1, drive.folders("root").size)
        assertEquals(1, drive.folders("documents").size)
    }

    @Test
    fun `a fresh install with a warm Drive finds folders without creating duplicates`() = runBlocking {
        provider.uploadFile(file("a", "1"), "a", "image/jpeg")

        val other = GoogleDriveProvider(tokens, InMemoryDriveIdCache(), GoogleDriveProvider.defaultClient(), server.url("/").toString())
        other.uploadFile(file("b", "2"), "b", "image/jpeg")

        assertEquals(1, drive.folders("root").size)
        assertEquals(1, drive.folders("documents").size)
        assertEquals(2, drive.blobs().size)
    }

    @Test
    fun `upload recovers when the user deleted the folder`() = runBlocking {
        provider.uploadFile(file("a", "1"), "a", "image/jpeg")
        drive.folders("documents").single().trashed = true
        drive.folders("root").single().trashed = true

        val id = provider.uploadFile(file("b", "2"), "b", "image/jpeg")

        val newDocs = drive.folders("documents").single()
        assertEquals(listOf(newDocs.id), drive.items[id]!!.parents)
    }

    @Test
    fun `unknown mime types upload as binary`() = runBlocking {
        val id = provider.uploadFile(file("x", "1"), "x", "not a mime type")
        assertEquals("1", String(drive.items[id]!!.content))
    }

    @Test
    fun `uploads send the bearer token and resumable headers`() = runBlocking {
        provider.uploadFile(file("a", "12345"), "a", "image/png")
        var init: okhttp3.mockwebserver.RecordedRequest? = null
        repeat(server.requestCount) {
            val r = server.takeRequest()
            assertEquals("Bearer token-1", r.getHeader("Authorization"))
            if (r.requestUrl!!.queryParameter("uploadType") == "resumable") init = r
        }
        assertEquals("image/png", init!!.getHeader("X-Upload-Content-Type"))
        assertEquals("5", init!!.getHeader("X-Upload-Content-Length"))
    }

    @Test
    fun `searches stay inside files this app created`() = runBlocking {
        provider.uploadFile(file("a", "1"), "a", "image/jpeg")
        repeat(server.requestCount) {
            val r = server.takeRequest()
            r.requestUrl!!.queryParameter("q")?.let { q ->
                assertTrue(q, q.contains("trashed = false"))
                assertEquals("drive", r.requestUrl!!.queryParameter("spaces"))
            }
        }
    }

    // ------------------------------------------------------------ download / list / trash

    @Test
    fun `download writes the document and leaves no temp file`() = runBlocking {
        val id = provider.uploadFile(file("a", "hello"), "a", "text/plain")
        val dest = File(tmp.root, "out/sub/a.txt")

        provider.downloadFile(id, dest)

        assertEquals("hello", dest.readText())
        assertFalse(File(dest.parentFile, "a.txt.part").exists())
    }

    @Test
    fun `download overwrites an existing file`() = runBlocking {
        val id = provider.uploadFile(file("a", "new"), "a", "text/plain")
        val dest = file("existing", "old")
        provider.downloadFile(id, dest)
        assertEquals("new", dest.readText())
    }

    @Test
    fun `downloading a deleted document reports not found`() {
        val dest = File(tmp.root, "a")
        assertTrue(expectThrows { provider.downloadFile("nope", dest) } is CloudNotFoundException)
        assertFalse(dest.exists())
    }

    @Test
    fun `listFileIds follows pages and skips trashed blobs`() = runBlocking {
        val ids = (1..5).map { provider.uploadFile(file("f$it", "$it"), "f$it", "image/jpeg") }
        drive.items[ids[2]]!!.trashed = true

        val listed = provider.listFileIds()

        assertEquals(setOf(ids[0], ids[1], ids[3], ids[4]), listed)
        assertTrue(drive.log.count { it == "GET /drive/v3/files" } >= 2)
    }

    @Test
    fun `listFileIds only returns documents, not the manifest`() = runBlocking {
        provider.writeManifest("{}")
        val id = provider.uploadFile(file("a", "1"), "a", "image/jpeg")
        assertEquals(setOf(id), provider.listFileIds())
    }

    @Test
    fun `listFileIds on an empty Drive is empty`() = runBlocking {
        assertTrue(provider.listFileIds().isEmpty())
    }

    @Test
    fun `trashFile moves the blob to the trash`() = runBlocking {
        val id = provider.uploadFile(file("a", "1"), "a", "image/jpeg")
        provider.trashFile(id)
        assertTrue(drive.items[id]!!.trashed)
        assertTrue(provider.listFileIds().isEmpty())
    }

    @Test
    fun `trashing something already gone is not an error`() = runBlocking {
        provider.trashFile("missing")
    }

    // ------------------------------------------------------------ manifest

    @Test
    fun `no manifest reads as null`() = runBlocking {
        assertNull(provider.readManifest())
    }

    @Test
    fun `manifest is created in the MedDocs folder and read back`() = runBlocking {
        provider.writeManifest("""{"a":1}""")

        val m = drive.manifests().single()
        assertEquals(GoogleDriveProvider.MANIFEST_NAME, m.name)
        assertEquals(listOf(drive.folders("root").single().id), m.parents)
        assertEquals("""{"a":1}""", provider.readManifest())
    }

    @Test
    fun `writing the manifest again updates the same file`() = runBlocking {
        provider.writeManifest("one")
        provider.writeManifest("two")

        assertEquals(1, drive.manifests().size)
        assertEquals("two", provider.readManifest())
    }

    @Test
    fun `another install finds the existing manifest`() = runBlocking {
        provider.writeManifest("from phone A")
        val phoneB = GoogleDriveProvider(tokens, InMemoryDriveIdCache(), GoogleDriveProvider.defaultClient(), server.url("/").toString())

        assertEquals("from phone A", phoneB.readManifest())
        phoneB.writeManifest("from phone B")
        assertEquals(1, drive.manifests().size)
        assertEquals("from phone B", provider.readManifest())
    }

    @Test
    fun `manifest deleted by the user is recreated`() = runBlocking {
        provider.writeManifest("one")
        drive.manifests().single().trashed = true

        assertNull(provider.readManifest())
        provider.writeManifest("two")

        assertEquals("two", provider.readManifest())
        assertEquals(1, drive.manifests().size)
    }

    @Test
    fun `writing over a manifest deleted since the last read recreates it`() = runBlocking {
        provider.writeManifest("one")
        drive.manifests().single().trashed = true

        provider.writeManifest("two")

        assertEquals("two", String(drive.manifests().single().content))
    }

    @Test
    fun `manifest content survives non-ASCII text`() = runBlocking {
        provider.writeManifest("""{"name":"Zoë Müller – ราม"}""")
        assertEquals("""{"name":"Zoë Müller – ราม"}""", provider.readManifest())
    }

    // ------------------------------------------------------------ account & auth

    @Test
    fun `account label is the Google account email`() = runBlocking {
        assertEquals("doctor@example.test", provider.accountLabel())
    }

    @Test
    fun `account label falls back to display name`() = runBlocking {
        drive.email = null
        assertEquals("Dr Test", provider.accountLabel())
    }

    @Test
    fun `an expired token is refreshed once and the call retried`() = runBlocking {
        drive.validToken = "token-2"

        assertEquals("doctor@example.test", provider.accountLabel())
        assertEquals(listOf("token-1"), tokens.invalidated)
    }

    @Test
    fun `a token rejected twice means the user must sign in again`() {
        drive.validToken = "never"
        assertTrue(expectThrows { provider.accountLabel() } is CloudAuthException)
        assertEquals(1, tokens.invalidated.size)
    }

    @Test
    fun `token source failures surface as auth errors`() {
        tokens.failWith = CloudAuthException("consent needed")
        assertTrue(expectThrows { provider.listFileIds() } is CloudAuthException)
    }

    // ------------------------------------------------------------ error mapping

    @Test
    fun `full Drive maps to a quota error`() {
        drive.injected += drive.error(403, "The user's Drive storage quota has been exceeded.", "storageQuotaExceeded")
        assertTrue(expectThrows { provider.accountLabel() } is CloudQuotaException)
    }

    @Test
    fun `lost permission maps to an auth error`() {
        drive.injected += drive.error(403, "Insufficient Permission", "insufficientPermissions")
        assertTrue(expectThrows { provider.accountLabel() } is CloudAuthException)
    }

    @Test
    fun `rate limiting is a transient error`() {
        drive.injected += drive.error(403, "Rate Limit Exceeded", "userRateLimitExceeded")
        assertTransient(expectThrows { provider.accountLabel() })
    }

    @Test
    fun `too many requests is a transient error`() {
        drive.injected += drive.error(429, "Too many", "rateLimitExceeded")
        assertTransient(expectThrows { provider.accountLabel() })
    }

    @Test
    fun `server errors are transient`() {
        drive.injected += MockResponse().setResponseCode(503).setBody("<html>busy</html>")
        assertTransient(expectThrows { provider.accountLabel() })
    }

    @Test
    fun `other client errors are reported with the Drive message`() {
        drive.injected += drive.error(400, "Invalid field selection", "invalid")
        val e = expectThrows { provider.accountLabel() }
        assertTrue(e is CloudProviderException)
        assertEquals(400, (e as CloudProviderException).httpCode)
        assertEquals("Invalid field selection", e.message)
    }

    @Test
    fun `error bodies that are not JSON are still mapped`() {
        drive.injected += MockResponse().setResponseCode(418).setBody("teapot")
        val e = expectThrows { provider.accountLabel() }
        assertEquals(418, (e as CloudProviderException).httpCode)
    }

    @Test
    fun `an upload session without a Location header fails cleanly`() {
        // root lookup, root create, docs lookup, docs create, then a broken session start
        drive.validToken = "token-1"
        runBlocking { provider.uploadFile(file("warm", "1"), "warm", "image/jpeg") }
        drive.injected += MockResponse().setResponseCode(200)
        val e = expectThrows { provider.uploadFile(file("a", "1"), "a", "image/jpeg") }
        assertTrue(e is IOException)
        assertEquals("Drive did not start an upload session", e.message)
    }

    @Test
    fun `dropped connections are transient`() {
        drive.injected += MockResponse().setSocketPolicy(okhttp3.mockwebserver.SocketPolicy.DISCONNECT_AT_START)
        val e = expectThrows { provider.accountLabel() }
        assertTransient(e)
    }

    private fun assertTransient(e: Throwable) {
        assertTrue("expected IOException, got $e", e is IOException)
        assertFalse(e is CloudAuthException || e is CloudQuotaException || e is CloudNotFoundException || e is CloudProviderException)
    }
}
