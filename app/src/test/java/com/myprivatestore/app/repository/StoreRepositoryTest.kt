package com.myprivatestore.app.repository

import com.myprivatestore.app.TestFixtures
import com.myprivatestore.app.TestFixtures.FakeTokens
import com.myprivatestore.app.TestFixtures.appJson
import com.myprivatestore.app.TestFixtures.catalogJson
import com.myprivatestore.app.TestFixtures.releaseJson
import com.myprivatestore.app.data.CatalogSource
import com.myprivatestore.app.data.StoreCache
import com.myprivatestore.app.network.GitHubClient
import com.myprivatestore.app.network.GitHubError
import com.myprivatestore.app.network.HttpClients
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

class StoreRepositoryTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var server: MockWebServer
    private var online = true
    private var now = 1_000_000L
    private val tokens = FakeTokens()
    private var source: CatalogSource? = TestFixtures.catalogSource
    private lateinit var repository: StoreRepository

    /** path -> response factory; requests are recorded. */
    private val routes = ConcurrentHashMap<String, (RecordedRequest) -> MockResponse>()
    private val requests = CopyOnWriteArrayList<RecordedRequest>()

    private val catalogPath = "/repos/octo-org/bolt-store/contents/catalog.json"
    private fun releasesPath(repo: String) = "/repos/octo-org/$repo/releases?per_page=${GitHubClient.RELEASES_PER_PAGE}"

    @Before
    fun setUp() {
        server = MockWebServer().apply {
            dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    requests += request
                    return routes[request.path]?.invoke(request) ?: MockResponse().setResponseCode(404).setBody("""{"message":"Not Found"}""")
                }
            }
            start()
        }
        val base = server.url("/")
        val http = HttpClients.createApiClient(base)
        val client = GitHubClient(http, HttpClients.createDownloadClient(http), base)
        repository = StoreRepository(
            client, StoreCache(tmp.newFolder("cache")), tokens, { source }, { online },
            supportedAbis = listOf("arm64-v8a"), clock = { now },
        )
    }

    @After
    fun tearDown() = server.shutdown()

    private fun ok(body: String, etag: String? = null) = MockResponse().setBody(body).apply { etag?.let { addHeader("ETag", it) } }

    private fun loaded(state: CatalogState) = state as CatalogState.Loaded

    @Test
    fun `loads catalog and latest releases, then revalidates with ETags`() = runBlocking<Unit> {
        routes[catalogPath] = { r -> if (r.getHeader("If-None-Match") == "\"c1\"") MockResponse().setResponseCode(304) else ok(catalogJson(appJson()), "\"c1\"") }
        routes[releasesPath("geox")] = { r -> if (r.getHeader("If-None-Match") == "\"r1\"") MockResponse().setResponseCode(304) else ok("[${releaseJson()}]", "\"r1\"") }

        val first = loaded(repository.refresh())
        val app = first.apps.single()
        assertEquals("v1.1.0", app.release!!.tag)
        assertFalse(first.fromCache)
        assertNull(first.refreshError)

        requests.clear()
        val second = loaded(repository.refresh(force = true))
        assertEquals("v1.1.0", second.apps.single().release!!.tag)
        assertEquals(2, requests.size)
        assertTrue(requests.all { it.getHeader("If-None-Match") != null })
    }

    @Test
    fun `fresh release data is reused without a request unless forced`() = runBlocking<Unit> {
        routes[catalogPath] = { ok(catalogJson(appJson())) }
        routes[releasesPath("geox")] = { ok("[${releaseJson()}]") }
        repository.refresh()
        requests.clear()
        now += 60_000
        repository.refresh(force = false)
        assertEquals(listOf(catalogPath), requests.map { it.path })
    }

    @Test
    fun `offline shows cached catalog and releases`() = runBlocking<Unit> {
        routes[catalogPath] = { ok(catalogJson(appJson())) }
        routes[releasesPath("geox")] = { ok("[${releaseJson()}]") }
        repository.refresh()
        repository.reset()

        online = false
        val state = loaded(repository.refresh())
        assertTrue(state.fromCache)
        assertTrue(state.refreshError is GitHubError.NetworkUnavailable)
        assertEquals("v1.1.0", state.apps.single().release!!.tag)
    }

    @Test
    fun `nothing cached and offline fails`() = runBlocking<Unit> {
        online = false
        val state = repository.refresh() as CatalogState.Failed
        assertTrue(state.error is GitHubError.NetworkUnavailable)
    }

    @Test
    fun `missing configuration fails clearly`() = runBlocking<Unit> {
        source = null
        assertTrue((repository.refresh() as CatalogState.Failed).error is GitHubError.NotConfigured)
    }

    @Test
    fun `private apps are hidden and not requested when signed out`() = runBlocking<Unit> {
        routes[catalogPath] = {
            ok(catalogJson(appJson(), appJson(id = "callrec", repo = "callrec", visibility = "private"), appJson(id = "gone", repo = "gone", visibility = "hidden")))
        }
        routes[releasesPath("geox")] = { ok("[${releaseJson()}]") }
        routes[releasesPath("callrec")] = { ok("[${releaseJson()}]") }

        val anon = loaded(repository.refresh())
        assertEquals(listOf("geox"), anon.apps.map { it.id })
        assertEquals(1, anon.hiddenPrivateCount)
        assertTrue(requests.none { it.path == releasesPath("callrec") })

        tokens.token = TestFixtures.token
        val signedIn = loaded(repository.refresh())
        assertEquals(setOf("geox", "callrec"), signedIn.apps.map { it.id }.toSet())
        assertEquals(0, signedIn.hiddenPrivateCount)
    }

    @Test
    fun `data fetched while signed in is not visible to anonymous use`() = runBlocking<Unit> {
        tokens.token = TestFixtures.token
        routes[catalogPath] = { ok(catalogJson(appJson())) }
        routes[releasesPath("geox")] = { ok("[${releaseJson()}]") }
        repository.refresh()

        tokens.token = null
        online = false
        assertTrue(repository.refresh() is CatalogState.Failed)
    }

    @Test
    fun `one unavailable repository does not break the others`() = runBlocking<Unit> {
        routes[catalogPath] = { ok(catalogJson(appJson(), appJson(id = "norel", repo = "norel"), appJson(id = "missing", repo = "missing"))) }
        routes[releasesPath("geox")] = { ok("[${releaseJson()}]") }
        routes[releasesPath("norel")] = { ok("[]") }
        val state = loaded(repository.refresh())
        val byId = state.apps.associateBy { it.id }
        assertNotNull(byId.getValue("geox").release)
        assertTrue(byId.getValue("norel").releaseError is GitHubError.NoPublishedRelease)
        assertTrue(byId.getValue("missing").releaseError is GitHubError.RepositoryNotFound)
        assertNull(state.refreshError)
    }

    @Test
    fun `rejected token is reported and stops further calls`() = runBlocking<Unit> {
        tokens.token = TestFixtures.token
        routes[catalogPath] = { MockResponse().setResponseCode(401) }
        val state = repository.refresh() as CatalogState.Failed
        assertTrue(state.error is GitHubError.InvalidToken)
        assertEquals(listOf(TestFixtures.token), tokens.rejected)
    }

    @Test
    fun `rate limit stops release requests and keeps going with what is known`() = runBlocking<Unit> {
        routes[catalogPath] = { ok(catalogJson(*(1..8).map { appJson(id = "a$it", repo = "a$it") }.toTypedArray())) }
        (1..8).forEach { i ->
            routes[releasesPath("a$i")] = { MockResponse().setResponseCode(403).addHeader("X-RateLimit-Remaining", "0") }
        }
        val state = loaded(repository.refresh())
        assertTrue(state.refreshError is GitHubError.RateLimited)
        assertTrue("stopped early", requests.count { it.path!!.contains("/releases") } < 8)
        assertTrue(state.apps.all { it.releaseError is GitHubError.RateLimited })
    }

    @Test
    fun `refreshApp re-reads one repository`() = runBlocking<Unit> {
        routes[catalogPath] = { ok(catalogJson(appJson())) }
        routes[releasesPath("geox")] = { ok("[${releaseJson(tag = "v1.1.0")}]") }
        repository.refresh()
        routes[releasesPath("geox")] = { ok("[${releaseJson(id = 2, tag = "v1.2.0")}]") }
        assertEquals("v1.2.0", repository.refreshApp("geox")!!.release!!.tag)
        assertEquals("v1.2.0", repository.findApp("geox")!!.release!!.tag)
    }
}
