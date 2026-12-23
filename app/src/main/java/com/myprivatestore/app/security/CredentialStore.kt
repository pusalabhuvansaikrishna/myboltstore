package com.myprivatestore.app.security

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import com.myprivatestore.app.data.CatalogParser
import kotlinx.serialization.Serializable

/** Result of reading the stored session at startup. */
sealed interface CredentialLoadResult {
    data class Present(val session: AuthSession) : CredentialLoadResult
    data object Absent : CredentialLoadResult

    /** A session existed but could not be decrypted (device migration, key invalidated, tampering). */
    data object Invalidated : CredentialLoadResult
}

/**
 * Stores the GitHub session (access token, optional refresh token, expiry and login) as a single
 * AES-GCM envelope encrypted with a non-exportable Android Keystore key. The file is excluded
 * from backups and device transfers (res/xml/backup_rules.xml, data_extraction_rules.xml).
 *
 * Plaintext tokens only ever exist in memory.
 */
class CredentialStore(
    context: Context,
    private val cipher: TokenCipher,
) {
    @Serializable
    private class Envelope(
        val token: String,
        val refreshToken: String? = null,
        val expiresAtMillis: Long? = null,
        val refreshExpiresAtMillis: Long? = null,
        val login: String,
        val userId: Long,
        val method: String,
    )

    private val prefs: SharedPreferences = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val legacyPrefs = listOf(
        context.getSharedPreferences(LEGACY_REPO_PREFS, Context.MODE_PRIVATE),
        context.getSharedPreferences(LEGACY_SECRET_PREFS, Context.MODE_PRIVATE),
    )

    @Synchronized
    fun load(): CredentialLoadResult {
        // Bolt Store 1.0 stored a repository PAT for the old single-repo catalog; it is not reused.
        legacyPrefs.forEach { p -> if (p.all.isNotEmpty()) p.edit(commit = true) { clear() } }
        val stored = prefs.getString(KEY_SESSION, null) ?: return CredentialLoadResult.Absent
        return try {
            val plain = cipher.decrypt(stored).toString(Charsets.UTF_8)
            val e = CatalogParser.json.decodeFromString(Envelope.serializer(), plain)
            if (e.token.isEmpty()) throw IllegalStateException()
            CredentialLoadResult.Present(
                AuthSession(
                    token = GitHubToken(e.token),
                    refreshToken = e.refreshToken?.let(::GitHubToken),
                    expiresAtMillis = e.expiresAtMillis,
                    refreshExpiresAtMillis = e.refreshExpiresAtMillis,
                    login = e.login,
                    userId = e.userId,
                    method = runCatching { AuthMethod.valueOf(e.method) }.getOrDefault(AuthMethod.DEVICE_FLOW),
                )
            )
        } catch (_: Exception) {
            // Keystore invalidation (e.g. restored to another device) or corrupted data: remove the
            // unusable credential and ask the user to sign in again.
            clear()
            CredentialLoadResult.Invalidated
        }
    }

    @Synchronized
    fun save(session: AuthSession) {
        val e = Envelope(
            token = session.token.reveal(),
            refreshToken = session.refreshToken?.reveal(),
            expiresAtMillis = session.expiresAtMillis,
            refreshExpiresAtMillis = session.refreshExpiresAtMillis,
            login = session.login,
            userId = session.userId,
            method = session.method.name,
        )
        val envelope = cipher.encrypt(CatalogParser.json.encodeToString(Envelope.serializer(), e).toByteArray(Charsets.UTF_8))
        prefs.edit(commit = true) { putString(KEY_SESSION, envelope) }
    }

    /** Removes the ciphertext and destroys the Keystore key. */
    @Synchronized
    fun clear() {
        prefs.edit(commit = true) { clear() }
        cipher.deleteKey()
    }

    companion object {
        const val PREFS = "mps_session"
        private const val KEY_SESSION = "session_envelope"
        private const val LEGACY_REPO_PREFS = "mps_repository"
        private const val LEGACY_SECRET_PREFS = "mps_secret"
    }
}
