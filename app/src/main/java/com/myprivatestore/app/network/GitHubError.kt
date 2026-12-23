package com.myprivatestore.app.network

import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import javax.net.ssl.SSLException

/**
 * Every failure the store can surface to the user.
 *
 * SECURITY: messages are fixed, hand-written strings. They never embed exception messages,
 * request URLs, headers or response bodies, so a token can never leak through an error.
 * The original cause is deliberately NOT retained (no `cause` chaining) for the same reason.
 */
sealed class GitHubError(val userMessage: String) : Exception(userMessage) {

    /** Categories used to choose UI treatment. */
    enum class Kind { AUTH, ACCESS, NOT_FOUND, RATE_LIMIT, NETWORK, SERVER, CATALOG, RELEASE, SECURITY, STORAGE, OTHER }

    abstract val kind: Kind

    /** 401: the stored sign-in no longer works (expired, revoked or mistyped token). */
    class InvalidToken : GitHubError(
        "Your GitHub sign-in has expired or was revoked. Sign in again to see private apps."
    ) { override val kind = Kind.AUTH }

    class AccessDenied : GitHubError(
        "GitHub denied access to this repository. Make sure your account can read it (for a GitHub App sign-in, the app must be installed on the repository)."
    ) { override val kind = Kind.ACCESS }

    class RepositoryNotFound(signedIn: Boolean) : GitHubError(
        if (signedIn) "Repository not found, or your GitHub account cannot access it. Check the owner and repository name in the catalog."
        else "Repository not found. If it is a private repository, sign in with GitHub to access it."
    ) { override val kind = Kind.NOT_FOUND }

    class CatalogMissing(path: String) : GitHubError(
        "The catalog repository was found, but it has no \"$path\" file on its default branch."
    ) { override val kind = Kind.NOT_FOUND }

    class NoPublishedRelease : GitHubError(
        "This repository has no published release yet. Publish a GitHub Release with an APK asset."
    ) { override val kind = Kind.RELEASE }

    class NoApkAsset : GitHubError(
        "The published releases of this repository contain no usable APK asset."
    ) { override val kind = Kind.RELEASE }

    class ChecksumConflict : GitHubError(
        "The release metadata and GitHub's checksum for the APK disagree, so the release was ignored."
    ) { override val kind = Kind.SECURITY }

    class AssetNotFound : GitHubError(
        "The APK asset is no longer part of the release. Refresh the catalog and try again."
    ) { override val kind = Kind.NOT_FOUND }

    class AssetNotReady : GitHubError(
        "The release asset is still uploading or is in an unusable state. Try again later."
    ) { override val kind = Kind.NOT_FOUND }

    class FileNotFound : GitHubError("The requested file was not found in the repository.") {
        override val kind = Kind.NOT_FOUND
    }

    class RateLimited(val resetAtEpochSeconds: Long?, signedIn: Boolean) : GitHubError(rateLimitMessage(resetAtEpochSeconds, signedIn)) {
        override val kind = Kind.RATE_LIMIT
    }

    class ServerError(val code: Int) : GitHubError(
        "GitHub is having problems (HTTP $code). Try again in a few minutes."
    ) { override val kind = Kind.SERVER }

    class UnexpectedResponse(val code: Int) : GitHubError(
        "GitHub returned an unexpected response (HTTP $code)."
    ) { override val kind = Kind.OTHER }

    class NetworkUnavailable : GitHubError(
        "No network connection. Connect to the internet and try again."
    ) { override val kind = Kind.NETWORK }

    class Timeout : GitHubError("The connection to GitHub timed out. Check your connection and try again.") {
        override val kind = Kind.NETWORK
    }

    class TlsFailure : GitHubError(
        "A secure (TLS) connection to GitHub could not be established. Check the device date/time and network; a captive portal or intercepting proxy may be interfering."
    ) { override val kind = Kind.NETWORK }

    class NetworkFailure : GitHubError("A network error interrupted the request. Try again.") {
        override val kind = Kind.NETWORK
    }

    class MalformedCatalog(detail: String) : GitHubError("The store catalog is invalid: $detail") {
        override val kind = Kind.CATALOG
    }

    class UnsupportedSchema(val found: Int, val supported: Int) : GitHubError(
        "The catalog uses schemaVersion $found, but this version of Bolt Store supports schemaVersion $supported. Update Bolt Store or publish a compatible catalog."
    ) { override val kind = Kind.CATALOG }

    class BlockedRedirect : GitHubError(
        "The request was redirected to a host that is not an approved GitHub host, so it was blocked."
    ) { override val kind = Kind.SECURITY }

    class ResponseTooLarge : GitHubError("The response from GitHub was larger than allowed and was rejected.") {
        override val kind = Kind.SECURITY
    }

    class InsufficientStorage(neededBytes: Long) : GitHubError(
        "Not enough free storage to download this APK (about ${neededBytes / 1_000_000 + 1} MB needed). Free up space and retry."
    ) { override val kind = Kind.STORAGE }

    class NotConfigured : GitHubError("No catalog repository is configured. Set it in Settings > Catalog.") {
        override val kind = Kind.CATALOG
    }

    companion object {
        private val TIME_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")

        fun rateLimitMessage(resetAtEpochSeconds: Long?, signedIn: Boolean): String {
            val base = "GitHub API rate limit reached."
            val hint = if (signedIn) "" else " Signing in with GitHub raises the limit from 60 to 5,000 requests per hour."
            if (resetAtEpochSeconds == null) return "$base Wait a few minutes and try again.$hint"
            val time = TIME_FORMAT.format(Instant.ofEpochSecond(resetAtEpochSeconds).atZone(ZoneId.systemDefault()))
            return "$base Try again after $time.$hint"
        }

        /** Maps a transport-level exception to a safe error. The exception's message is discarded. */
        fun fromIOException(e: IOException): GitHubError = when (e) {
            is GitHubIOException -> e.error
            is UnknownHostException, is NoRouteToHostException -> NetworkUnavailable()
            is ConnectException -> NetworkUnavailable()
            is SocketTimeoutException -> Timeout()
            is SSLException -> TlsFailure()
            is InterruptedIOException -> Timeout()
            else -> NetworkFailure()
        }
    }
}

/** Lets a [GitHubError] travel through OkHttp interceptors, which may only throw IOExceptions. */
class GitHubIOException(val error: GitHubError) : IOException(error.userMessage)
