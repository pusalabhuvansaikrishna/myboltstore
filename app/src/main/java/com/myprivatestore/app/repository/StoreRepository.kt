package com.myprivatestore.app.repository

import com.myprivatestore.app.data.CachedCatalog
import com.myprivatestore.app.data.CachedReleases
import com.myprivatestore.app.data.CatalogParser
import com.myprivatestore.app.data.CatalogSource
import com.myprivatestore.app.data.ReleaseResolver
import com.myprivatestore.app.data.ReleaseSelection
import com.myprivatestore.app.data.StoreCache
import com.myprivatestore.app.model.CatalogApp
import com.myprivatestore.app.model.ReleaseDto
import com.myprivatestore.app.model.StoreApp
import com.myprivatestore.app.model.ValidatedCatalog
import com.myprivatestore.app.model.Visibility
import com.myprivatestore.app.network.Conditional
import com.myprivatestore.app.network.GitHubClient
import com.myprivatestore.app.network.GitHubError
import com.myprivatestore.app.security.GitHubToken
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import java.util.concurrent.atomic.AtomicReference

/** Supplies the token for requests and learns about rejected tokens (implemented by AuthManager). */
interface TokenProvider {
    val cacheScope: String
    suspend fun currentToken(): GitHubToken?
    suspend fun onUnauthorized(token: GitHubToken)
}

/** Catalog loading state shared by the Store, Details and Settings screens. */
sealed interface CatalogState {
    data object Idle : CatalogState
    data class Loading(val previous: Loaded?) : CatalogState
    data class Loaded(
        val catalog: ValidatedCatalog,
        /** Visible apps (hidden entries removed; private entries only when signed in). */
        val apps: List<StoreApp>,
        /** True when the catalog comes from the on-device cache and may not be current. */
        val fromCache: Boolean,
        val fetchedAtMillis: Long,
        /** Why a refresh failed while cached data is shown (offline, rate limit, auth, ...). */
        val refreshError: GitHubError?,
        /** Private entries not shown because nobody is signed in. Names are not revealed. */
        val hiddenPrivateCount: Int,
        /** Release information is still being fetched. */
        val refreshingReleases: Boolean = false,
    ) : CatalogState
    data class Failed(val error: GitHubError) : CatalogState
}

/**
 * Loads the catalog manifest and resolves the latest release + APK of every registered app.
 *
 * API economy: all requests are conditional (ETag), so unchanged data costs little or no quota;
 * release data younger than [freshMillis] is reused unless the user explicitly refreshes; a rate
 * limit stops further calls for that refresh and cached data is shown instead.
 */
class StoreRepository(
    private val client: GitHubClient,
    private val cache: StoreCache,
    private val tokens: TokenProvider,
    private val source: () -> CatalogSource?,
    private val isOnline: () -> Boolean,
    private val supportedAbis: List<String>,
    private val learnedPackages: () -> Map<String, String> = { emptyMap() },
    private val clock: () -> Long = System::currentTimeMillis,
    private val freshMillis: Long = DEFAULT_FRESH_MILLIS,
) {
    private val _state = MutableStateFlow<CatalogState>(CatalogState.Idle)
    val state: StateFlow<CatalogState> = _state.asStateFlow()
    private val mutex = Mutex()

    /** Identity (cache scope + catalog source) of the data currently in [state]. */
    @Volatile
    private var loadedKey: String? = null

    val currentApps: List<StoreApp>
        get() = when (val s = _state.value) {
            is CatalogState.Loaded -> s.apps
            is CatalogState.Loading -> s.previous?.apps.orEmpty()
            else -> emptyList()
        }

    fun findApp(appId: String): StoreApp? = currentApps.firstOrNull { it.id == appId }

    /**
     * Loads the catalog and releases. Cached data is shown immediately (labelled as cached), then
     * revalidated. [force] = user-requested refresh: release data is revalidated even if fresh.
     */
    suspend fun refresh(force: Boolean = true): CatalogState = mutex.withLock {
        val src = source() ?: return@withLock CatalogState.Failed(GitHubError.NotConfigured()).also {
            loadedKey = null
            _state.value = it
        }
        val token = tokens.currentToken()
        val scope = tokens.cacheScope
        val key = "$scope|${src.key}"

        val cached = cache.readCatalog(scope, src.key)
        val cachedCatalog = cached?.let { runCatching { CatalogParser.parse(it.content) }.getOrNull() }
        val previous = (_state.value as? CatalogState.Loaded)?.takeIf { loadedKey == key }
            ?: cachedCatalog?.let { buildLoaded(it, scope, token != null, true, cached.fetchedAtMillis, null, releasesLoading = true) }
        loadedKey = key
        _state.value = CatalogState.Loading(previous)

        // ---------------------------------------------------------------- catalog
        var catalogFromCache = false
        var catalogError: GitHubError? = null
        val now = clock()
        var fetchedAt = now
        val catalog: ValidatedCatalog = try {
            if (!isOnline()) throw GitHubError.NetworkUnavailable()
            val etag = cached?.etag?.takeIf { cachedCatalog != null }
            when (val fetch = authed(token) { client.fetchCatalogFile(src.repo, src.path, it, etag) }) {
                Conditional.NotModified -> {
                    cache.writeCatalog(scope, cached!!.copy(fetchedAtMillis = now))
                    cachedCatalog!!
                }
                is Conditional.Content -> {
                    val text = fetch.value.toString(Charsets.UTF_8)
                    CatalogParser.parse(text).also {
                        cache.writeCatalog(scope, CachedCatalog(src.key, fetch.etag, now, text))
                    }
                }
            }
        } catch (e: GitHubError) {
            if (cachedCatalog == null) {
                return@withLock CatalogState.Failed(e).also { _state.value = it }
            }
            catalogFromCache = true
            catalogError = e
            fetchedAt = cached.fetchedAtMillis
            cachedCatalog
        }

        val signedIn = token != null
        val interim = buildLoaded(catalog, scope, signedIn, catalogFromCache, fetchedAt, catalogError, releasesLoading = true)
        _state.value = CatalogState.Loading(interim)

        // ---------------------------------------------------------------- releases
        // Skip the network when the catalog request already showed it is pointless.
        val skipNetwork = catalogError?.kind in setOf(GitHubError.Kind.NETWORK, GitHubError.Kind.RATE_LIMIT, GitHubError.Kind.AUTH)
        val stop = AtomicReference<GitHubError?>(catalogError?.takeIf { skipNetwork })
        val visible = visibleEntries(catalog, signedIn)
        val semaphore = Semaphore(MAX_PARALLEL)
        val apps = coroutineScope {
            visible.map { entry ->
                async { semaphore.withPermit { resolve(entry, scope, token, force, stop) } }
            }.awaitAll()
        }
        val result = interim.copy(
            apps = apps,
            refreshError = catalogError ?: stop.get(),
            refreshingReleases = false,
        )
        _state.value = result
        result
    }

    /**
     * Re-reads the latest release of one app (used right before a download, so the newest asset
     * is used). Returns the updated app, or null if it is no longer in the catalog.
     */
    suspend fun refreshApp(appId: String): StoreApp? {
        val app = findApp(appId) ?: return null
        val token = tokens.currentToken()
        val updated = resolve(app.entry, tokens.cacheScope, token, force = true, stop = AtomicReference(null))
        _state.update { s ->
            fun patch(l: CatalogState.Loaded) = l.copy(apps = l.apps.map { if (it.id == appId) updated else it })
            when (s) {
                is CatalogState.Loaded -> patch(s)
                is CatalogState.Loading -> s.copy(previous = s.previous?.let(::patch))
                else -> s
            }
        }
        return updated
    }

    /** Re-applies learned package names (after a verified download revealed one). */
    fun applyLearnedPackages() {
        val learned = learnedPackages()
        _state.update { s ->
            if (s is CatalogState.Loaded) s.copy(apps = s.apps.map { it.copy(learnedPackageName = learned[learnKey(it.entry)]) }) else s
        }
    }

    /** Fetches and validates a catalog source without saving anything (Settings > Catalog > Test). */
    suspend fun testSource(candidate: CatalogSource): ValidatedCatalog {
        if (!isOnline()) throw GitHubError.NetworkUnavailable()
        val token = tokens.currentToken()
        val fetch = authed(token) { client.fetchCatalogFile(candidate.repo, candidate.path, it, null) } as? Conditional.Content
            ?: throw GitHubError.UnexpectedResponse(304)
        return CatalogParser.parse(fetch.value)
    }

    fun clearCache() = cache.clearAll()

    fun clearScope(scope: String) = cache.clearScope(scope)

    fun reset() {
        loadedKey = null
        _state.value = CatalogState.Idle
    }

    fun cacheSizeBytes(): Long = cache.sizeBytes()

    // ------------------------------------------------------------------ internals

    private fun visibleEntries(catalog: ValidatedCatalog, signedIn: Boolean): List<CatalogApp> =
        catalog.apps.filter { it.visibility == Visibility.PUBLIC || (signedIn && it.visibility == Visibility.PRIVATE) }

    /** Builds a Loaded state using only cached release data (no network). */
    private fun buildLoaded(
        catalog: ValidatedCatalog,
        scope: String,
        signedIn: Boolean,
        fromCache: Boolean,
        fetchedAt: Long,
        error: GitHubError?,
        releasesLoading: Boolean,
    ): CatalogState.Loaded {
        val learned = learnedPackages()
        val apps = visibleEntries(catalog, signedIn).map { entry ->
            val cached = cache.readReleases(scope, entry.repository.key)
            val base = if (cached != null) fromReleases(entry, cached.releases, fromCache = true) else StoreApp(entry, null, null)
            base.copy(releaseLoading = releasesLoading && cached == null, learnedPackageName = learned[learnKey(entry)])
        }
        return CatalogState.Loaded(
            catalog = catalog,
            apps = apps,
            fromCache = fromCache,
            fetchedAtMillis = fetchedAt,
            refreshError = error,
            hiddenPrivateCount = if (signedIn) 0 else catalog.apps.count { it.visibility == Visibility.PRIVATE },
            refreshingReleases = releasesLoading,
        )
    }

    private suspend fun resolve(
        entry: CatalogApp,
        scope: String,
        token: GitHubToken?,
        force: Boolean,
        stop: AtomicReference<GitHubError?>,
    ): StoreApp {
        val learned = learnedPackages()[learnKey(entry)]
        val cached = cache.readReleases(scope, entry.repository.key)
        val now = clock()
        if (cached != null && (stop.get() != null || (!force && now - cached.fetchedAtMillis < freshMillis))) {
            return fromReleases(entry, cached.releases, fromCache = stop.get() != null, error = stop.get())
                .copy(learnedPackageName = learned)
        }
        stop.get()?.let { return StoreApp(entry, null, it, learnedPackageName = learned) }
        return try {
            if (!isOnline()) throw GitHubError.NetworkUnavailable()
            val releases = when (val fetch = authed(token) { client.fetchReleases(entry.repository, it, cached?.etag) }) {
                Conditional.NotModified -> cached!!.releases.also { cache.writeReleases(scope, cached.copy(fetchedAtMillis = now)) }
                is Conditional.Content -> fetch.value.also { cache.writeReleases(scope, CachedReleases(entry.repository.key, fetch.etag, now, it)) }
            }
            fromReleases(entry, releases, fromCache = false).copy(learnedPackageName = learned)
        } catch (e: GitHubError) {
            if (e.kind == GitHubError.Kind.RATE_LIMIT || e.kind == GitHubError.Kind.NETWORK || e.kind == GitHubError.Kind.AUTH) {
                stop.compareAndSet(null, e)
            }
            val base = if (cached != null) fromReleases(entry, cached.releases, fromCache = true, error = e) else StoreApp(entry, null, e)
            base.copy(learnedPackageName = learned)
        }
    }

    private fun fromReleases(entry: CatalogApp, releases: List<ReleaseDto>, fromCache: Boolean, error: GitHubError? = null): StoreApp =
        when (val sel = ReleaseResolver.select(releases, entry, supportedAbis)) {
            is ReleaseSelection.Found -> StoreApp(entry, sel.release, error, releaseFromCache = fromCache)
            is ReleaseSelection.Unavailable -> StoreApp(entry, null, error ?: sel.error, releaseFromCache = fromCache)
        }

    /** Runs [block] and reports a 401 for a real token to the token provider. */
    private suspend fun <T> authed(token: GitHubToken?, block: suspend (GitHubToken?) -> T): T = try {
        block(token)
    } catch (e: GitHubError.InvalidToken) {
        if (token != null) tokens.onUnauthorized(token)
        throw e
    }

    companion object {
        const val DEFAULT_FRESH_MILLIS = 15 * 60 * 1000L
        private const val MAX_PARALLEL = 4

        /** Key under which a learned package name is remembered for a catalog entry. */
        fun learnKey(entry: CatalogApp): String = "${entry.repository.key}#${entry.id}"
    }
}
