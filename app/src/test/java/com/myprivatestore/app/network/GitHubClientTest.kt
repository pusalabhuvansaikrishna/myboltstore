package com.myprivatestore.app.network

import com.myprivatestore.app.TestFixtures
import com.myprivatestore.app.TestFixtures.FAKE_TOKEN
import com.myprivatestore.app.download.Sha256
import com.myprivatestore.app.download.StreamingFileWriter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class GitHubClientTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var api: MockWebServer
    private lateinit var storage: MockWebServer
    private lateinit var client: GitHubClient
    private val logs = mutableListOf<String>()
    private val token = TestFixtures.token
    private val repo = TestFixtures.repo
    private val src = TestFixtures.catalogSource

    @Before
    fun setUp() {
        api = MockWebServer().apply { start() }
        storage = MockWebServer().apply { start() }
        val apiBase = api.url("/")
        val apiHttp = HttpClients.createApiClient(apiBase) { synchronized(logs) { logs += it } }
        val downloadHttp = HttpClients.createDownloadClient(apiHttp) { synchronized(logs) { logs += it } }
        // In tests the "asset storage" is a second local server; production allows only GitHub hosts.
        val policy = RedirectPolicy { it.host == storage.hostName && it.port == storage.port }
        client = GitHubClient(apiHttp, downloadHttp, apiBase, policy)
    }

    @After
    fun tearDown() {
        api.shutdown()
        storage.shutdown()
    }

    private fun json(body: String, code: Int = 200) = MockResponse().setResponseCode(code).setBody(body)
        .addHeader("Content-Type", "application/json").addHeader("X-RateLimit-Remaining", "4999")

    @Test
    fun `catalog request uses the documented endpoint and headers, token only in Authorization`() = runBlocking<Unit> {
        api.enqueue(json(TestFixtures.catalogJson(TestFixtures.appJson())).addHeader("ETag", "\"v1\""))
        val result = client.fetchCatalogFile(src.repo, src.path, token) as Conditional.Content
        assertEquals("\"v1\"", result.etag)

        val request = api.takeRequest()
        assertEquals("/repos/octo-org/bolt-store/contents/catalog.json", request.path)
        assertEquals("Bearer $FAKE_TOKEN", request.getHeader("Authorization"))
        assertEquals(GitHubClient.ACCEPT_RAW, request.getHeader("Accept"))
        assertEquals(GitHubClient.API_VERSION, request.getHeader("X-GitHub-Api-Version"))
        assertEquals("BoltStore", request.getHeader("User-Agent"))
        assertNull(request.getHeader("If-None-Match"))
        assertFalse("token must never be in the URL", request.requestUrl.toString().contains(FAKE_TOKEN))
        assertEquals(4999L, client.lastRateLimitRemaining)
    }

    @Test
    fun `anonymous requests carry no Authorization header`() = runBlocking<Unit> {
        api.enqueue(json(TestFixtures.catalogJson()))
        client.fetchCatalogFile(src.repo, src.path, null)
        assertNull(api.takeRequest().getHeader("Authorization"))
    }

    @Test
    fun `conditional request returns NotModified on 304`() = runBlocking<Unit> {
        api.enqueue(MockResponse().setResponseCode(304))
        assertEquals(Conditional.NotModified, client.fetchCatalogFile(src.repo, src.path, token, etag = "\"v1\""))
        assertEquals("\"v1\"", api.takeRequest().getHeader("If-None-Match"))
    }

    @Test
    fun `404 on catalog with visible repository means catalog missing`() = runBlocking<Unit> {
        api.enqueue(json("""{"message":"Not Found"}""", 404))
        api.enqueue(json("""{"full_name":"octo-org/bolt-store","private":true}"""))
        expect<GitHubError.CatalogMissing> { client.fetchCatalogFile(src.repo, src.path, token) }
        api.takeRequest()
        assertEquals("/repos/octo-org/bolt-store", api.takeRequest().path)
    }

    @Test
    fun `404 on catalog and repository means repository not found or no access`() = runBlocking<Unit> {
        api.enqueue(json("""{"message":"Not Found"}""", 404))
        api.enqueue(json("""{"message":"Not Found"}""", 404))
        expect<GitHubError.RepositoryNotFound> { client.fetchCatalogFile(src.repo, src.path, token) }
    }

    @Test
    fun `401, 403 and rate limit responses are mapped`() = runBlocking<Unit> {
        api.enqueue(json("""{"message":"Bad credentials"}""", 401))
        expect<GitHubError.InvalidToken> { client.fetchReleases(repo, token) }
        api.enqueue(json("""{"message":"Resource not accessible"}""", 403))
        expect<GitHubError.AccessDenied> { client.fetchReleases(repo, token) }
        api.enqueue(MockResponse().setResponseCode(403).addHeader("X-RateLimit-Remaining", "0").addHeader("X-RateLimit-Reset", "1900000000"))
        val e = expect<GitHubError.RateLimited> { client.fetchReleases(repo, token) }
        assertEquals(1900000000L, e.resetAtEpochSeconds)
        api.enqueue(MockResponse().setResponseCode(503))
        expect<GitHubError.ServerError> { client.fetchReleases(repo, token) }
        api.enqueue(json("""{"message":"Not Found"}""", 404))
        expect<GitHubError.RepositoryNotFound> { client.fetchReleases(repo, null) }
    }

    @Test
    fun `network failure is mapped without leaking details`() = runBlocking<Unit> {
        api.shutdown()
        val e = expect<GitHubError> { client.fetchReleases(repo, token) }
        assertEquals(GitHubError.Kind.NETWORK, e.kind)
        assertFalse(e.userMessage.contains(FAKE_TOKEN))
    }

    @Test
    fun `oversized response is rejected`() = runBlocking<Unit> {
        api.enqueue(MockResponse().setBody(Buffer().write(ByteArray(2 * 1024 * 1024 + 10))))
        expect<GitHubError.ResponseTooLarge> { client.fetchCatalogFile(src.repo, src.path, token) }
    }

    @Test
    fun `releases list is requested and parsed`() = runBlocking<Unit> {
        api.enqueue(json("[" + TestFixtures.releaseJson() + "]").addHeader("ETag", "\"r1\""))
        val result = client.fetchReleases(repo, token) as Conditional.Content
        assertEquals(7L, result.value.single().assets.single().id)
        assertEquals("sha256:${TestFixtures.SHA_A}", result.value.single().assets.single().digest)
        assertEquals("\"r1\"", result.etag)
        val request = api.takeRequest()
        assertEquals("/repos/octo-org/geox/releases?per_page=${GitHubClient.RELEASES_PER_PAGE}", request.path)
        assertEquals(GitHubClient.ACCEPT_JSON, request.getHeader("Accept"))
    }

    @Test
    fun `user endpoint identifies the account`() = runBlocking<Unit> {
        api.enqueue(json("""{"login":"octocat","id":42}"""))
        val user = client.fetchUser(token)
        assertEquals("octocat", user.login)
        assertEquals("/user", api.takeRequest().path)
    }

    @Test
    fun `asset download follows the storage redirect WITHOUT credentials`() = runBlocking<Unit> {
        val payload = ByteArray(300_000) { (it % 7).toByte() }
        api.enqueue(MockResponse().setResponseCode(302).addHeader("Location", storage.url("/signed/asset?sig=abc")))
        storage.enqueue(MockResponse().setBody(Buffer().write(payload)))

        val target = tmp.newFile("a.apk.part")
        val result = client.downloadAsset(repo, 7, token) { source, _, _ -> StreamingFileWriter.write(source, target, 1_000_000) }
        assertArrayEquals(Sha256.of(payload), result.sha256)

        val first = api.takeRequest()
        assertEquals("/repos/octo-org/geox/releases/assets/7", first.path)
        assertEquals("application/octet-stream", first.getHeader("Accept"))
        assertEquals("Bearer $FAKE_TOKEN", first.getHeader("Authorization"))

        val second = storage.takeRequest()
        assertEquals("/signed/asset?sig=abc", second.path)
        assertNull("Authorization must not be forwarded to the storage host", second.getHeader("Authorization"))
    }

    @Test
    fun `ranged download resumes with 206 and reports a full response otherwise`() = runBlocking<Unit> {
        api.enqueue(MockResponse().setResponseCode(302).addHeader("Location", storage.url("/a")))
        storage.enqueue(MockResponse().setResponseCode(206).setBody("rest"))
        val partial = client.downloadAsset(repo, 7, null, rangeStart = 10) { _, _, p -> p }
        assertTrue(partial)
        assertEquals("bytes=10-", storage.takeRequest().getHeader("Range"))
        assertNull(api.takeRequest().getHeader("Authorization"))

        api.enqueue(MockResponse().setResponseCode(302).addHeader("Location", storage.url("/a")))
        storage.enqueue(MockResponse().setBody("whole"))
        assertFalse(client.downloadAsset(repo, 7, null, rangeStart = 10) { _, _, p -> p })

        api.enqueue(MockResponse().setResponseCode(302).addHeader("Location", storage.url("/a")))
        storage.enqueue(MockResponse().setResponseCode(416))
        try {
            client.downloadAsset(repo, 7, null, rangeStart = 10) { _, _, p -> p }
            fail("Expected RangeNotSatisfiableException")
        } catch (_: RangeNotSatisfiableException) {
        }
    }

    @Test
    fun `redirect to an unapproved host is blocked`() = runBlocking<Unit> {
        api.enqueue(MockResponse().setResponseCode(302).addHeader("Location", "https://evil.example.com/steal"))
        expect<GitHubError.BlockedRedirect> { client.downloadAsset(repo, 7, token) { _, _, _ -> } }
    }

    @Test
    fun `redirect loops are bounded`() = runBlocking<Unit> {
        repeat(5) { api.enqueue(MockResponse().setResponseCode(302).addHeader("Location", api.url("/again"))) }
        expect<GitHubError.BlockedRedirect> { client.fetchReleases(repo, token) }
    }

    @Test
    fun `public icons are only fetched from allowlisted hosts`() = runBlocking<Unit> {
        expect<GitHubError.BlockedRedirect> { client.fetchPublicFile(storage.url("/icon.png"), 1000) }
        assertEquals(0, storage.requestCount)
    }

    @Test
    fun `api client refuses to send credentials to another host`() {
        storage.enqueue(MockResponse().setBody("should not be reached"))
        val apiHttp = HttpClients.createApiClient(api.url("/"))
        val request = Request.Builder().url(storage.url("/x")).header("Authorization", "Bearer $FAKE_TOKEN").build()
        try {
            apiHttp.newCall(request).execute().close()
            fail("Expected the credential guard to block the request")
        } catch (e: GitHubIOException) {
            assertTrue(e.error is GitHubError.BlockedRedirect)
        }
        assertEquals(0, storage.requestCount)
    }

    @Test
    fun `debug log redacts Authorization`() = runBlocking<Unit> {
        api.enqueue(json(TestFixtures.catalogJson()))
        client.fetchCatalogFile(src.repo, src.path, token)
        val all = synchronized(logs) { logs.joinToString("\n") }
        assertTrue(all.contains("Authorization: [REDACTED]"))
        assertFalse(all.contains(FAKE_TOKEN))
    }

    @Test
    fun `download can be cancelled while streaming`() = runBlocking<Unit> {
        api.enqueue(MockResponse().setResponseCode(302).addHeader("Location", storage.url("/slow")))
        storage.enqueue(MockResponse().setBody(Buffer().write(ByteArray(5_000_000))).throttleBody(64 * 1024, 200, TimeUnit.MILLISECONDS))
        val started = CountDownLatch(1)
        val target = tmp.newFile("slow.part")
        val job = async(Dispatchers.Default) {
            client.downloadAsset(repo, 9, token) { source, _, _ ->
                StreamingFileWriter.write(source, target, 10_000_000) { if (it > 0) started.countDown() }
            }
        }
        assertTrue(started.await(10, TimeUnit.SECONDS))
        job.cancel()
        try {
            withTimeout(5_000) { job.await() }
            fail("Expected cancellation")
        } catch (_: CancellationException) {
            // expected: the in-flight call was cancelled promptly
        }
        assertTrue(job.isCancelled)
    }

    private suspend inline fun <reified T : GitHubError> expect(crossinline block: suspend () -> Unit): T {
        try {
            block()
        } catch (e: GitHubError) {
            if (e is T) return e
            fail("Expected ${T::class.simpleName} but got ${e::class.simpleName}")
        }
        fail("Expected ${T::class.simpleName} but nothing was thrown")
        throw IllegalStateException()
    }
}
