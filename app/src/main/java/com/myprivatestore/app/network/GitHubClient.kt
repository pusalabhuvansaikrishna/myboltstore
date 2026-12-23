package com.myprivatestore.app.network

import com.myprivatestore.app.data.CatalogParser
import com.myprivatestore.app.model.ReleaseDto
import com.myprivatestore.app.model.RepoRef
import com.myprivatestore.app.model.RepositoryDto
import com.myprivatestore.app.model.UserDto
import com.myprivatestore.app.security.GitHubToken
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.ListSerializer
import okhttp3.Call
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okio.Buffer
import okio.BufferedSource
import java.io.IOException

/** Result of a conditional (ETag) request. */
sealed interface Conditional<out T> {
    class Content<T>(val value: T, val etag: String?) : Conditional<T>
    data object NotModified : Conditional<Nothing>
}

/** Thrown when a ranged download cannot be resumed; the caller restarts from byte 0. */
class RangeNotSatisfiableException : RuntimeException("Range not satisfiable")

/**
 * Minimal GitHub REST client (read-only endpoints + asset download).
 *
 * SECURITY:
 *  - Tokens are optional: public repositories are read anonymously. When present, a token is only
 *    ever placed in the `Authorization` header, never in a URL or query.
 *  - The API client refuses (via [CredentialHostGuard]) to send Authorization to any origin
 *    other than [apiBase] (`https://api.github.com` in production).
 *  - Redirects are never followed automatically. Same-origin API redirects (e.g. renamed repos)
 *    are followed with credentials; the asset-storage redirect is validated by [redirectPolicy]
 *    and fetched by a separate client that carries no credentials.
 *  - Response sizes are bounded and bodies are always closed.
 */
class GitHubClient(
    private val apiClient: OkHttpClient,
    private val downloadClient: OkHttpClient,
    private val apiBase: HttpUrl = HttpClients.GITHUB_API_BASE,
    private val redirectPolicy: RedirectPolicy = GitHubRedirectPolicy,
    private val iconPolicy: RedirectPolicy = GitHubIconPolicy,
) {
    @Volatile
    var lastRateLimitRemaining: Long? = null
        private set

    // ---------------------------------------------------------------- catalog / files

    /**
     * Raw content of the catalog file via the Contents API, with optional ETag.
     * A 404 is disambiguated into "repository not visible" vs "file missing".
     */
    suspend fun fetchCatalogFile(repo: RepoRef, path: String, token: GitHubToken?, etag: String? = null): Conditional<ByteArray> {
        require(CatalogParser.isValidRepoPath(path)) { "Invalid repository path" }
        val builder = repoUrl(repo).addPathSegment("contents")
        path.split('/').forEach { builder.addPathSegment(it) }
        return try {
            apiCall(token, builder.build(), ACCEPT_RAW, Endpoint.CATALOG, etag, catalogPath = path) { response ->
                if (response.code == 304) Conditional.NotModified
                else Conditional.Content(readLimited(response.body.source(), CatalogParser.MAX_CATALOG_BYTES), response.header("ETag"))
            }
        } catch (e: GitHubError.CatalogMissing) {
            // GitHub returns 404 both when the file is missing and when the repository is not
            // visible to this caller. A cheap probe tells the two cases apart.
            fetchRepository(repo, token)
            throw e
        }
    }

    /** `GET /repos/{owner}/{repo}`; throws [GitHubError.RepositoryNotFound] when not visible. */
    suspend fun fetchRepository(repo: RepoRef, token: GitHubToken?): RepositoryDto {
        val url = repoUrl(repo).build()
        return apiCall(token, url, ACCEPT_JSON, Endpoint.REPOSITORY) { decode(it, RepositoryDto.serializer(), MAX_JSON_BYTES) }
    }

    /** Raw content of a repository file (icons), limited to [maxBytes]. */
    suspend fun fetchRepoFile(repo: RepoRef, path: String, token: GitHubToken?, maxBytes: Long): ByteArray {
        require(CatalogParser.isValidRepoPath(path)) { "Invalid repository path" }
        val builder = repoUrl(repo).addPathSegment("contents")
        path.split('/').forEach { builder.addPathSegment(it) }
        return apiCall(token, builder.build(), ACCEPT_RAW, Endpoint.FILE) { readLimited(it.body.source(), maxBytes) }
    }

    // ---------------------------------------------------------------- releases / user

    /**
     * `GET /repos/{owner}/{repo}/releases?per_page=N` (newest first). Drafts are only returned to
     * callers with push access and are filtered out by ReleaseResolver anyway.
     */
    suspend fun fetchReleases(repo: RepoRef, token: GitHubToken?, etag: String? = null): Conditional<List<ReleaseDto>> {
        val url = repoUrl(repo).addPathSegment("releases").addQueryParameter("per_page", RELEASES_PER_PAGE.toString()).build()
        return apiCall(token, url, ACCEPT_JSON, Endpoint.RELEASES, etag) { response ->
            if (response.code == 304) Conditional.NotModified
            else Conditional.Content(decode(response, ListSerializer(ReleaseDto.serializer()), MAX_RELEASES_BYTES), response.header("ETag"))
        }
    }

    /** `GET /user` – identifies the signed-in account and validates the token. */
    suspend fun fetchUser(token: GitHubToken): UserDto {
        val url = apiBase.newBuilder().addPathSegment("user").build()
        return apiCall(token, url, ACCEPT_JSON, Endpoint.USER) { decode(it, UserDto.serializer(), MAX_JSON_BYTES) }
    }

    // ---------------------------------------------------------------- downloads

    /**
     * Downloads a release asset through `GET /repos/{o}/{r}/releases/assets/{id}` with
     * `Accept: application/octet-stream` (works for public repos anonymously and for private repos
     * with a token). When [rangeStart] > 0 a `Range` header asks to resume; [consumer] learns via
     * `partial` whether the server honoured it (206) or sent the whole file (200).
     * [consumer] runs on an IO thread and must not retain the source.
     */
    suspend fun <T> downloadAsset(
        repo: RepoRef,
        assetId: Long,
        token: GitHubToken?,
        rangeStart: Long = 0,
        consumer: (source: BufferedSource, contentLength: Long, partial: Boolean) -> T,
    ): T {
        var target: HttpUrl = repoUrl(repo).addPathSegment("releases").addPathSegment("assets")
            .addPathSegment(assetId.toString()).build()
        var onApi = true
        repeat(MAX_REDIRECTS + 1) {
            val request = (if (onApi) apiRequest(token, target, ACCEPT_BINARY, null) else plainRequest(target, ACCEPT_BINARY))
                .newBuilder().apply { if (rangeStart > 0) header("Range", "bytes=$rangeStart-") }.build()
            val client = if (onApi) apiClient else downloadClient
            val outcome: Hop<T> = runCall(client.newCall(request)) { response ->
                if (onApi) recordRateLimit(response)
                when {
                    response.isRedirect -> Hop.Redirect(resolveRedirect(response))
                    response.code == 416 -> throw RangeNotSatisfiableException()
                    response.isSuccessful -> Hop.Done(
                        consumer(response.body.source(), response.body.contentLength(), response.code == 206)
                    )
                    onApi -> throw ErrorMapping.fromHttp(response.code, Endpoint.ASSET, token != null, header = response::header)
                    response.code in 500..599 -> throw GitHubError.ServerError(response.code)
                    else -> throw GitHubError.UnexpectedResponse(response.code)
                }
            }
            when (outcome) {
                is Hop.Done -> return outcome.value
                is Hop.Redirect -> {
                    val next = outcome.url
                    onApi = when {
                        // Only an API hop may stay on the API origin (with credentials).
                        onApi && CredentialHostGuard.sameOrigin(next, apiBase) -> true
                        redirectPolicy.isAllowedDownloadTarget(next) -> false
                        else -> throw GitHubError.BlockedRedirect()
                    }
                    target = next
                }
            }
        }
        throw GitHubError.BlockedRedirect()
    }

    /** Fetches a public icon from an allowlisted GitHub content host, without credentials. */
    suspend fun fetchPublicFile(url: HttpUrl, maxBytes: Long): ByteArray {
        var target = url
        repeat(MAX_REDIRECTS + 1) {
            if (!iconPolicy.isAllowedDownloadTarget(target)) throw GitHubError.BlockedRedirect()
            val outcome: Hop<ByteArray> = runCall(downloadClient.newCall(plainRequest(target, "image/*"))) { response ->
                when {
                    response.isRedirect -> Hop.Redirect(resolveRedirect(response))
                    response.isSuccessful -> Hop.Done(readLimited(response.body.source(), maxBytes))
                    response.code == 404 -> throw GitHubError.FileNotFound()
                    else -> throw GitHubError.UnexpectedResponse(response.code)
                }
            }
            when (outcome) {
                is Hop.Done -> return outcome.value
                is Hop.Redirect -> target = outcome.url
            }
        }
        throw GitHubError.BlockedRedirect()
    }

    // ---------------------------------------------------------------- internals

    private sealed interface Hop<out T> {
        class Done<T>(val value: T) : Hop<T>
        class Redirect(val url: HttpUrl) : Hop<Nothing>
    }

    private fun repoUrl(repo: RepoRef): HttpUrl.Builder =
        apiBase.newBuilder()
            .addPathSegment("repos")
            .addPathSegment(repo.owner)
            .addPathSegment(repo.repo)

    private fun apiRequest(token: GitHubToken?, url: HttpUrl, accept: String, etag: String?): Request =
        Request.Builder()
            .url(url)
            .header("Accept", accept)
            .header("X-GitHub-Api-Version", API_VERSION)
            .header("User-Agent", USER_AGENT)
            .apply { if (token != null) header("Authorization", "Bearer " + token.reveal()) }
            .apply { if (etag != null) header("If-None-Match", etag) }
            .build()

    private fun plainRequest(url: HttpUrl, accept: String): Request =
        Request.Builder().url(url).header("Accept", accept).header("User-Agent", USER_AGENT).build()

    /** API GET that follows at most [MAX_REDIRECTS] same-origin redirects. */
    private suspend fun <T> apiCall(
        token: GitHubToken?,
        initialUrl: HttpUrl,
        accept: String,
        endpoint: Endpoint,
        etag: String? = null,
        catalogPath: String = "catalog.json",
        onSuccess: (Response) -> T,
    ): T {
        var url = initialUrl
        repeat(MAX_REDIRECTS + 1) {
            val outcome: Hop<T> = runCall(apiClient.newCall(apiRequest(token, url, accept, etag))) { response ->
                recordRateLimit(response)
                when {
                    response.code == 304 && etag != null -> Hop.Done(onSuccess(response))
                    response.isRedirect -> Hop.Redirect(resolveRedirect(response))
                    response.isSuccessful -> Hop.Done(onSuccess(response))
                    else -> throw ErrorMapping.fromHttp(response.code, endpoint, token != null, catalogPath, response::header)
                }
            }
            when (outcome) {
                is Hop.Done -> return outcome.value
                is Hop.Redirect -> {
                    if (!CredentialHostGuard.sameOrigin(outcome.url, apiBase)) throw GitHubError.BlockedRedirect()
                    url = outcome.url
                }
            }
        }
        throw GitHubError.BlockedRedirect()
    }

    private fun resolveRedirect(response: Response): HttpUrl {
        val location = response.header("Location") ?: throw GitHubError.UnexpectedResponse(response.code)
        return response.request.url.resolve(location) ?: throw GitHubError.BlockedRedirect()
    }

    private fun recordRateLimit(response: Response) {
        response.header("x-ratelimit-remaining")?.toLongOrNull()?.let { lastRateLimitRemaining = it }
    }

    private fun <T> decode(response: Response, serializer: KSerializer<T>, maxBytes: Long): T {
        val bytes = readLimited(response.body.source(), maxBytes)
        return try {
            CatalogParser.json.decodeFromString(serializer, bytes.toString(Charsets.UTF_8))
        } catch (_: SerializationException) {
            throw GitHubError.UnexpectedResponse(response.code)
        } catch (_: IllegalArgumentException) {
            throw GitHubError.UnexpectedResponse(response.code)
        }
    }

    /**
     * Executes [call] on the IO dispatcher. Coroutine cancellation cancels the OkHttp call, which
     * also interrupts a body that is being streamed inside [block]. The response is always closed.
     * Transport exceptions are converted to safe [GitHubError]s (their messages are discarded).
     */
    private suspend fun <T> runCall(call: Call, block: (Response) -> T): T = withContext(Dispatchers.IO) {
        coroutineScope {
            val watcher = launch(start = CoroutineStart.UNDISPATCHED) {
                try { awaitCancellation() } finally { call.cancel() }
            }
            try {
                call.execute().use { block(it) }
            } catch (e: IOException) {
                ensureActive()
                throw GitHubError.fromIOException(e)
            } finally {
                watcher.cancel()
            }
        }
    }

    companion object {
        /** GitHub REST API version this client was written against (still supported). */
        const val API_VERSION = "2022-11-28"
        const val USER_AGENT = "BoltStore"
        const val ACCEPT_JSON = "application/vnd.github+json"
        const val ACCEPT_RAW = "application/vnd.github.raw+json"
        const val ACCEPT_BINARY = "application/octet-stream"
        const val RELEASES_PER_PAGE = 15
        private const val MAX_REDIRECTS = 3
        private const val MAX_JSON_BYTES = 1L * 1024 * 1024
        private const val MAX_RELEASES_BYTES = 4L * 1024 * 1024

        /** Reads at most [max] bytes; throws [GitHubError.ResponseTooLarge] beyond that. */
        fun readLimited(source: BufferedSource, max: Long): ByteArray {
            val buffer = Buffer()
            var total = 0L
            while (true) {
                val read = source.read(buffer, 8192)
                if (read == -1L) break
                total += read
                if (total > max) throw GitHubError.ResponseTooLarge()
            }
            return buffer.readByteArray()
        }
    }
}
