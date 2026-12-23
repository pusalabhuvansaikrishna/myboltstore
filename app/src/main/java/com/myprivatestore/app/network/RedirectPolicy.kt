package com.myprivatestore.app.network

import okhttp3.HttpUrl

/** Decides whether an asset-download redirect target may be fetched (always without credentials). */
fun interface RedirectPolicy {
    fun isAllowedDownloadTarget(url: HttpUrl): Boolean
}

/**
 * GitHub answers `GET /repos/{o}/{r}/releases/assets/{id}` (Accept: application/octet-stream)
 * with a redirect to a short-lived signed URL on its asset storage. Only these HTTPS hosts are
 * accepted; anything else is blocked. The file's integrity is independently verified with the
 * catalog SHA-256, so this allowlist mainly prevents the app being steered to arbitrary hosts.
 */
object GitHubRedirectPolicy : RedirectPolicy {
    val ALLOWED_HOSTS = setOf(
        "objects.githubusercontent.com",
        "release-assets.githubusercontent.com",
        "github-releases.githubusercontent.com",
        "github-production-release-asset-2e65be.s3.amazonaws.com",
    )

    override fun isAllowedDownloadTarget(url: HttpUrl): Boolean =
        url.isHttps &&
            url.port == 443 &&
            url.username.isEmpty() &&
            url.password.isEmpty() &&
            url.host.lowercase() in ALLOWED_HOSTS
}

/**
 * Hosts from which catalog `iconUrl`s may be loaded (always without credentials). Restricting
 * icons to GitHub's own content hosts keeps the catalog from making the app contact arbitrary
 * servers.
 */
object GitHubIconPolicy : RedirectPolicy {
    val ALLOWED_HOSTS = setOf(
        "raw.githubusercontent.com",
        "github.com",
        "avatars.githubusercontent.com",
        "user-images.githubusercontent.com",
        "objects.githubusercontent.com",
        "release-assets.githubusercontent.com",
    )

    override fun isAllowedDownloadTarget(url: HttpUrl): Boolean =
        url.isHttps &&
            url.port == 443 &&
            url.username.isEmpty() &&
            url.password.isEmpty() &&
            url.host.lowercase() in ALLOWED_HOSTS
}
