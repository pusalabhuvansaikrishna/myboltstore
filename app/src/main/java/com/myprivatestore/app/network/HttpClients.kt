package com.myprivatestore.app.network

import com.myprivatestore.app.security.Redactor
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Response
import java.util.concurrent.TimeUnit

/** Builds the two HTTP clients. Neither follows redirects automatically. */
object HttpClients {

    val GITHUB_API_BASE: HttpUrl = "https://api.github.com/".toHttpUrl()

    /** github.com, used only for the OAuth device flow endpoints (no Authorization header ever). */
    val GITHUB_WEB_BASE: HttpUrl = "https://github.com/".toHttpUrl()

    /**
     * Client for authenticated GitHub REST API calls. [CredentialHostGuard] makes it impossible
     * for this client to send an Authorization header anywhere except [apiBase].
     */
    fun createApiClient(apiBase: HttpUrl = GITHUB_API_BASE, logger: ((String) -> Unit)? = null): OkHttpClient =
        OkHttpClient.Builder()
            .followRedirects(false)
            .followSslRedirects(false)
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .callTimeout(90, TimeUnit.SECONDS)
            .addInterceptor(CredentialHostGuard(apiBase))
            .apply { if (logger != null) addNetworkInterceptor(RedactingLogInterceptor(logger)) }
            .build()

    /**
     * Client for following GitHub's redirect to its asset storage host. It must never carry
     * credentials; [NoCredentialsInterceptor] enforces that. No call timeout, because APKs can be
     * large, but the read timeout still detects stalled transfers.
     */
    fun createDownloadClient(base: OkHttpClient, logger: ((String) -> Unit)? = null): OkHttpClient =
        base.newBuilder()
            .apply { interceptors().clear(); networkInterceptors().clear() }
            .callTimeout(0, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .addInterceptor(NoCredentialsInterceptor())
            .apply { if (logger != null) addNetworkInterceptor(RedactingLogInterceptor(logger)) }
            .build()

    /**
     * Client for github.com device-flow calls and public icon downloads. Like the download client
     * it can never carry an Authorization header; unlike it, calls are bounded in time.
     */
    fun createWebClient(base: OkHttpClient, logger: ((String) -> Unit)? = null): OkHttpClient =
        createDownloadClient(base, logger).newBuilder()
            .callTimeout(30, TimeUnit.SECONDS)
            .build()
}

/** Blocks any request carrying Authorization unless it targets exactly the approved API origin over HTTPS-or-test-origin. */
class CredentialHostGuard(private val allowedOrigin: HttpUrl) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        if (request.header("Authorization") != null && !sameOrigin(request.url, allowedOrigin)) {
            throw GitHubIOException(GitHubError.BlockedRedirect())
        }
        return chain.proceed(request)
    }

    companion object {
        fun sameOrigin(a: HttpUrl, b: HttpUrl): Boolean =
            a.scheme == b.scheme && a.host.equals(b.host, ignoreCase = true) && a.port == b.port
    }
}

/** Fails closed if a credential header ever reaches the unauthenticated download client. */
class NoCredentialsInterceptor : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        if (request.header("Authorization") != null || request.header("Cookie") != null) {
            throw GitHubIOException(GitHubError.BlockedRedirect())
        }
        return chain.proceed(request)
    }
}

/**
 * Debug-only header logger. Sensitive headers are replaced with [Redactor.MASK]; bodies are never
 * logged. Release builds do not install this interceptor at all.
 */
class RedactingLogInterceptor(private val log: (String) -> Unit) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val sb = StringBuilder("--> ${request.method} ${request.url.host}${request.url.encodedPath}\n")
        request.headers.forEach { (name, value) ->
            val shown = if (name.lowercase() in Redactor.SENSITIVE_HEADERS) Redactor.MASK else value
            sb.append("    ").append(name).append(": ").append(shown).append('\n')
        }
        log(Redactor.redact(sb.toString()))
        val startNs = System.nanoTime()
        val response = chain.proceed(request)
        val tookMs = (System.nanoTime() - startNs) / 1_000_000
        val rb = StringBuilder("<-- ${response.code} ${request.url.host} (${tookMs}ms)\n")
        response.headers.forEach { (name, value) ->
            val lower = name.lowercase()
            if (lower.startsWith("x-ratelimit") || lower == "etag" || lower == "content-length" || lower == "content-type") {
                rb.append("    ").append(name).append(": ").append(value).append('\n')
            }
        }
        log(Redactor.redact(rb.toString()))
        return response
    }
}
