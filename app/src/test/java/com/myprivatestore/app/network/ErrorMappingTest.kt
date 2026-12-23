package com.myprivatestore.app.network

import com.myprivatestore.app.TestFixtures.FAKE_TOKEN
import com.myprivatestore.app.security.Redactor
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLHandshakeException

class ErrorMappingTest {

    private fun map(code: Int, endpoint: Endpoint = Endpoint.CATALOG, headers: Map<String, String> = emptyMap(), signedIn: Boolean = true) =
        ErrorMapping.fromHttp(code, endpoint, signedIn) { name -> headers.entries.firstOrNull { it.key.equals(name, true) }?.value }

    @Test
    fun `401 means invalid or expired token`() {
        assertTrue(map(401) is GitHubError.InvalidToken)
    }

    @Test
    fun `403 without rate limit means no access, with actionable advice`() {
        val error = map(403, headers = mapOf("X-RateLimit-Remaining" to "4999"))
        assertTrue(error is GitHubError.AccessDenied)
        assertTrue(error.userMessage.contains("can read it"))
    }

    @Test
    fun `403 with exhausted quota means rate limited and keeps reset time`() {
        val error = map(403, headers = mapOf("X-RateLimit-Remaining" to "0", "X-RateLimit-Reset" to "1900000000"))
        assertTrue(error is GitHubError.RateLimited)
        assertEquals(1900000000L, (error as GitHubError.RateLimited).resetAtEpochSeconds)
    }

    @Test
    fun `secondary rate limit via retry-after and 429`() {
        assertTrue(map(403, headers = mapOf("Retry-After" to "60")) is GitHubError.RateLimited)
        val e = map(429) as GitHubError.RateLimited
        assertNull(e.resetAtEpochSeconds)
        assertTrue(e.userMessage.contains("rate limit"))
    }

    @Test
    fun `404 depends on endpoint`() {
        assertTrue(map(404, Endpoint.CATALOG) is GitHubError.CatalogMissing)
        assertTrue(map(404, Endpoint.REPOSITORY) is GitHubError.RepositoryNotFound)
        assertTrue(map(404, Endpoint.RELEASES) is GitHubError.RepositoryNotFound)
        assertTrue(map(404, Endpoint.ASSET) is GitHubError.AssetNotFound)
        assertTrue(map(404, Endpoint.FILE) is GitHubError.FileNotFound)
    }

    @Test
    fun `signed-out 404 and rate limit messages suggest signing in`() {
        assertTrue(map(404, Endpoint.RELEASES, signedIn = false).userMessage.contains("sign in"))
        assertTrue(map(429, signedIn = false).userMessage.contains("Signing in"))
        assertFalse(map(429, signedIn = true).userMessage.contains("Signing in"))
    }

    @Test
    fun `5xx are server errors, others unexpected`() {
        assertEquals(502, (map(502) as GitHubError.ServerError).code)
        assertTrue(map(418) is GitHubError.UnexpectedResponse)
    }

    @Test
    fun `transport exceptions map to safe categories`() {
        assertTrue(GitHubError.fromIOException(UnknownHostException("api.github.com")) is GitHubError.NetworkUnavailable)
        assertTrue(GitHubError.fromIOException(ConnectException()) is GitHubError.NetworkUnavailable)
        assertTrue(GitHubError.fromIOException(SocketTimeoutException()) is GitHubError.Timeout)
        assertTrue(GitHubError.fromIOException(SSLHandshakeException("bad cert")) is GitHubError.TlsFailure)
        assertTrue(GitHubError.fromIOException(IOException("boom")) is GitHubError.NetworkFailure)
        assertTrue(GitHubError.fromIOException(GitHubIOException(GitHubError.BlockedRedirect())) is GitHubError.BlockedRedirect)
    }

    @Test
    fun `error messages never contain the token even if the cause did`() {
        val leaky = IOException("Authorization: Bearer $FAKE_TOKEN failed")
        val mapped = GitHubError.fromIOException(leaky)
        assertFalse(mapped.userMessage.contains(FAKE_TOKEN))
        assertFalse(mapped.message!!.contains(FAKE_TOKEN))
        assertNull("cause must not be retained", mapped.cause)
        assertFalse(mapped.toString().contains(FAKE_TOKEN))
    }

    @Test
    fun `every error type has a token-free, non-empty message`() {
        val all = listOf(
            GitHubError.InvalidToken(), GitHubError.AccessDenied(), GitHubError.RepositoryNotFound(true), GitHubError.RepositoryNotFound(false),
            GitHubError.CatalogMissing("catalog.json"), GitHubError.NoPublishedRelease(), GitHubError.NoApkAsset(), GitHubError.ChecksumConflict(),
            GitHubError.AssetNotFound(), GitHubError.AssetNotReady(), GitHubError.FileNotFound(), GitHubError.InsufficientStorage(10_000_000),
            GitHubError.RateLimited(null, false), GitHubError.RateLimited(1900000000, true), GitHubError.ServerError(500),
            GitHubError.UnexpectedResponse(418), GitHubError.NetworkUnavailable(), GitHubError.Timeout(), GitHubError.TlsFailure(),
            GitHubError.NetworkFailure(), GitHubError.MalformedCatalog("x"), GitHubError.UnsupportedSchema(2, 1),
            GitHubError.BlockedRedirect(), GitHubError.ResponseTooLarge(), GitHubError.NotConfigured(),
        )
        all.forEach {
            assertTrue(it.userMessage.isNotBlank())
            assertFalse(it.userMessage.contains("github_pat_"))
            assertFalse(it.userMessage.contains("Bearer"))
        }
    }

    @Test
    fun `redactor removes known secrets and token-shaped strings`() {
        val text = "token=$FAKE_TOKEN Authorization: Bearer abcdefghijklmnop ghp_ABCDEFGHIJKLMNOPQRSTUVWXYZ012345"
        val out = Redactor.redact(text, FAKE_TOKEN)
        assertFalse(out.contains(FAKE_TOKEN))
        assertFalse(out.contains("abcdefghijklmnop"))
        assertFalse(out.contains("ghp_ABCDEFGHIJ"))
        assertTrue(out.contains(Redactor.MASK))
        assertEquals("nothing secret here", Redactor.redact("nothing secret here"))
    }

    @Test
    fun `redirect policy only allows GitHub asset hosts over https`() {
        fun allowed(url: String) = GitHubRedirectPolicy.isAllowedDownloadTarget(url.toHttpUrl())
        assertTrue(allowed("https://objects.githubusercontent.com/github-production-release-asset/1"))
        assertTrue(allowed("https://release-assets.githubusercontent.com/x"))
        assertFalse(allowed("http://objects.githubusercontent.com/x"))
        assertFalse(allowed("https://objects.githubusercontent.com:8443/x"))
        assertFalse(allowed("https://evil.example.com/x"))
        assertFalse(allowed("https://objects.githubusercontent.com.evil.example/x"))
        assertFalse(allowed("https://raw.githubusercontent.com/x"))
    }

    @Test
    fun `icon policy only allows GitHub content hosts over https`() {
        fun allowed(url: String) = GitHubIconPolicy.isAllowedDownloadTarget(url.toHttpUrl())
        assertTrue(allowed("https://raw.githubusercontent.com/o/r/main/icon.png"))
        assertTrue(allowed("https://github.com/o/r/raw/main/icon.png"))
        assertFalse(allowed("http://raw.githubusercontent.com/x.png"))
        assertFalse(allowed("https://example.com/x.png"))
        assertFalse(allowed("https://raw.githubusercontent.com.evil.example/x.png"))
    }
}
