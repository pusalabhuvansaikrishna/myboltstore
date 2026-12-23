package com.myprivatestore.app.security

import com.myprivatestore.app.TestFixtures.FAKE_TOKEN
import com.myprivatestore.app.util.Formatters
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class InputValidationTest {

    @Test
    fun owners() {
        listOf("octocat", "my-org", "a", "A1-b2").forEach { assertNull(it, InputValidation.ownerError(it)) }
        listOf("", " ", "-lead", "trail-", "dou--ble", "has space", "a".repeat(40), "under_score").forEach {
            assertNotNull(it, InputValidation.ownerError(it))
        }
    }

    @Test
    fun repositories() {
        listOf("my-private-android-store", "repo.name", "repo_1").forEach { assertNull(it, InputValidation.repoError(it)) }
        listOf("", ".", "..", "has space", "repo.git", "a/b", "x".repeat(101)).forEach { assertNotNull(it, InputValidation.repoError(it)) }
    }

    @Test
    fun tokens() {
        assertNull(InputValidation.tokenError(FAKE_TOKEN))
        assertNotNull(InputValidation.tokenError(""))
        assertNotNull(InputValidation.tokenError("github_pat_ with space"))
        assertNotNull(InputValidation.tokenError("short"))
        assertNotNull(InputValidation.tokenError("github_pat_abc\$def0000000000000000"))
        assertNotNull(InputValidation.tokenAdvice("ghp_0000000000000000000000000000"))
        assertNull(InputValidation.tokenAdvice(FAKE_TOKEN))
    }

    @Test
    fun `validation messages never echo the token`() {
        val bad = "github_pat_SECRETVALUE!!!!!!!!!!!!!!!!!!"
        assertFalse(InputValidation.tokenError(bad)!!.contains("SECRETVALUE"))
    }

    @Test
    fun `token wrapper never prints its value`() {
        val token = GitHubToken(FAKE_TOKEN)
        assertFalse(token.toString().contains(FAKE_TOKEN))
        val session = AuthSession(token, GitHubToken("ghr_refreshTESTONLY000000000000"), null, null, "octocat", 1, AuthMethod.DEVICE_FLOW)
        assertFalse(session.toString().contains(FAKE_TOKEN))
        assertFalse(session.toString().contains("ghr_"))
        assertEquals("u1", session.scope)
    }

    @Test
    fun formatters() {
        assertEquals("999 B", Formatters.bytes(999))
        assertEquals("1.0 kB", Formatters.bytes(1000))
        assertEquals("12.3 MB", Formatters.bytes(12_345_678))
        assertEquals("150 MB", Formatters.bytes(150_000_000))
        assertEquals("1.5 GB", Formatters.bytes(1_500_000_000))
        assertEquals("Android 8.0 (API 26)", Formatters.androidVersion(26))
        assertEquals("API 99", Formatters.androidVersion(99))
    }
}
