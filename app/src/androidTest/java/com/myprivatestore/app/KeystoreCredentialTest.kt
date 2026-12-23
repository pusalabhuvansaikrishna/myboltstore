package com.myprivatestore.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.myprivatestore.app.security.CredentialLoadResult
import com.myprivatestore.app.security.CredentialStore
import com.myprivatestore.app.security.GitHubToken
import com.myprivatestore.app.security.KeystoreTokenCipher
import com.myprivatestore.app.security.AuthMethod
import com.myprivatestore.app.security.AuthSession
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import java.security.GeneralSecurityException

/** Runs on a device: exercises the real AndroidKeyStore. Uses a FAKE token and a test-only key alias. */
@RunWith(AndroidJUnit4::class)
class KeystoreCredentialTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val cipher = KeystoreTokenCipher("myprivatestore_test_key")
    private val fakeToken = "github_pat_TESTONLY_NotARealToken_0000000000"
    private val fakeRefresh = "ghr_TESTONLY_NotARealRefreshToken_000000"

    private fun session() = AuthSession(
        token = GitHubToken(fakeToken), refreshToken = GitHubToken(fakeRefresh), expiresAtMillis = 1_000L,
        refreshExpiresAtMillis = 2_000L, login = "octo", userId = 42, method = AuthMethod.DEVICE_FLOW,
    )

    @After
    fun cleanup() {
        cipher.deleteKey()
        context.getSharedPreferences(CredentialStore.PREFS, Context.MODE_PRIVATE).edit().clear().commit()
    }

    @Test
    fun encryptDecryptRoundTripAndCiphertextDoesNotContainToken() {
        val envelope = cipher.encrypt(fakeToken.toByteArray())
        assertFalse(envelope.contains(fakeToken))
        assertArrayEquals(fakeToken.toByteArray(), cipher.decrypt(envelope))
        // Randomised IV: encrypting twice yields different ciphertexts.
        assertTrue(envelope != cipher.encrypt(fakeToken.toByteArray()))
    }

    @Test
    fun tamperedCiphertextIsRejected() {
        val envelope = cipher.encrypt(fakeToken.toByteArray())
        val parts = envelope.split(':')
        val data = java.util.Base64.getDecoder().decode(parts[2]).also { it[0] = (it[0].toInt() xor 1).toByte() }
        val tampered = parts[0] + ":" + parts[1] + ":" + java.util.Base64.getEncoder().encodeToString(data)
        try {
            cipher.decrypt(tampered)
            fail("Tampered data must not decrypt")
        } catch (_: GeneralSecurityException) {
        }
    }

    @Test
    fun deletedKeyMakesCredentialInvalidAndItIsCleared() {
        val store = CredentialStore(context, cipher)
        store.save(session())
        val loaded = (store.load() as CredentialLoadResult.Present).session
        assertEquals(fakeToken, loaded.token.reveal())
        assertEquals(fakeRefresh, loaded.refreshToken?.reveal())
        assertEquals("octo", loaded.login)
        assertEquals(42L, loaded.userId)
        assertEquals(1_000L, loaded.expiresAtMillis)

        // Simulate keystore invalidation (e.g. restore on a new device).
        cipher.deleteKey()
        assertEquals(CredentialLoadResult.Invalidated, store.load())
        assertEquals(CredentialLoadResult.Absent, store.load())
    }

    @Test
    fun tokenIsNotStoredInPlaintextPreferences() {
        CredentialStore(context, cipher).save(session())
        val all = context.getSharedPreferences(CredentialStore.PREFS, Context.MODE_PRIVATE).all.values.joinToString()
        assertFalse("Plaintext token found", all.contains(fakeToken))
        assertFalse("Plaintext refresh token found", all.contains(fakeRefresh))
        assertFalse("Login stored in plaintext", all.contains("octo"))
    }
}
