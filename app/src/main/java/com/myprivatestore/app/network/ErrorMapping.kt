package com.myprivatestore.app.network

/** Which API call produced an HTTP error; used to disambiguate GitHub's 404 responses. */
enum class Endpoint { CATALOG, REPOSITORY, RELEASES, ASSET, FILE, USER }

/**
 * Pure mapping from an HTTP status + headers to a [GitHubError]. Unit-tested.
 *
 * Note: for private repositories GitHub returns 404 (not 403) when the caller cannot see the
 * repository, so a 404 on the catalog file is ambiguous. The client probes `/repos/{owner}/{repo}`
 * to tell "repository not visible" apart from "catalog file missing".
 */
object ErrorMapping {

    /** [header] must be case-insensitive (OkHttp's `Response.header` is). */
    fun fromHttp(
        code: Int,
        endpoint: Endpoint,
        signedIn: Boolean,
        catalogPath: String = "catalog.json",
        header: (String) -> String?,
    ): GitHubError {
        val remaining = header("x-ratelimit-remaining")?.trim()?.toLongOrNull()
        val reset = header("x-ratelimit-reset")?.trim()?.toLongOrNull()
        val retryAfter = header("retry-after")?.trim()?.toLongOrNull()
        return when {
            code == 401 -> GitHubError.InvalidToken()
            code == 429 -> GitHubError.RateLimited(reset ?: retryAfter?.let { nowSeconds() + it }, signedIn)
            code == 403 && (remaining == 0L || retryAfter != null) ->
                GitHubError.RateLimited(reset ?: retryAfter?.let { nowSeconds() + it }, signedIn)
            code == 403 -> GitHubError.AccessDenied()
            code == 404 -> when (endpoint) {
                Endpoint.CATALOG -> GitHubError.CatalogMissing(catalogPath)
                Endpoint.REPOSITORY, Endpoint.RELEASES -> GitHubError.RepositoryNotFound(signedIn)
                Endpoint.ASSET -> GitHubError.AssetNotFound()
                Endpoint.FILE, Endpoint.USER -> GitHubError.FileNotFound()
            }
            code in 500..599 -> GitHubError.ServerError(code)
            else -> GitHubError.UnexpectedResponse(code)
        }
    }

    private fun nowSeconds(): Long = System.currentTimeMillis() / 1000
}
