package com.myprivatestore.app.security

/**
 * Wrapper that keeps a token out of accidental string conversions (logs, string templates,
 * data class `toString()`, crash reports). Call [reveal] only where the raw value is needed:
 * building the Authorization header and encrypting it for storage.
 */
class GitHubToken(private val value: String) {
    fun reveal(): String = value

    val isFineGrained: Boolean get() = value.startsWith("github_pat_")
    val isClassic: Boolean get() = value.startsWith("ghp_")

    override fun toString(): String = "GitHubToken(****)"
    override fun equals(other: Any?): Boolean = other is GitHubToken && other.value == value
    override fun hashCode(): Int = value.hashCode()
}

/** How the user signed in. */
enum class AuthMethod { DEVICE_FLOW, PERSONAL_ACCESS_TOKEN }

/**
 * A signed-in GitHub session. Not a data class, so tokens never appear in `toString()`.
 * Expiry fields are set for GitHub App user tokens (8 h access / 6 months refresh).
 */
class AuthSession(
    val token: GitHubToken,
    val refreshToken: GitHubToken?,
    val expiresAtMillis: Long?,
    val refreshExpiresAtMillis: Long?,
    val login: String,
    val userId: Long,
    val method: AuthMethod,
) {
    /** Cache scope for data fetched with this session (see StoreCache). */
    val scope: String get() = "u$userId"

    fun isExpired(now: Long, skewMillis: Long = 0): Boolean = expiresAtMillis != null && now + skewMillis >= expiresAtMillis
    fun canRefresh(now: Long): Boolean = refreshToken != null && (refreshExpiresAtMillis == null || now < refreshExpiresAtMillis)

    override fun toString(): String = "AuthSession(login=$login, method=$method)"
}
