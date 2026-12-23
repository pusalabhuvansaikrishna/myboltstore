package com.myprivatestore.app.auth

import com.myprivatestore.app.BuildConfig
import com.myprivatestore.app.model.DeviceCodeDto
import com.myprivatestore.app.model.TokenResponseDto
import com.myprivatestore.app.network.DevicePoll
import com.myprivatestore.app.network.GitHubAuthClient
import com.myprivatestore.app.network.GitHubClient
import com.myprivatestore.app.network.GitHubError
import com.myprivatestore.app.repository.TokenProvider
import com.myprivatestore.app.security.AuthMethod
import com.myprivatestore.app.security.AuthSession
import com.myprivatestore.app.security.CredentialLoadResult
import com.myprivatestore.app.security.CredentialStore
import com.myprivatestore.app.security.GitHubToken
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Public, non-secret view of the signed-in account. */
data class Account(val login: String, val userId: Long, val method: AuthMethod) {
    val scope: String get() = "u$userId"
}

/**
 * Owns the GitHub session.
 *
 *  - Sign in with GitHub uses the OAuth **device flow** with the public client ID from
 *    `BuildConfig.GITHUB_CLIENT_ID` (no client secret exists anywhere in the app).
 *  - A fine-grained personal access token can be entered instead (never built into the app).
 *  - Expiring GitHub App tokens are refreshed shortly before expiry; when that is impossible, or
 *    GitHub answers 401, the session is ended and [notice] explains that sign-in is needed again.
 *    Public apps keep working anonymously in the meantime.
 */
class AuthManager(
    private val store: CredentialStore,
    private val authClient: GitHubAuthClient,
    private val api: GitHubClient,
    private val clientId: String = BuildConfig.GITHUB_CLIENT_ID,
    private val scope: String = BuildConfig.GITHUB_SCOPE,
    private val clock: () -> Long = System::currentTimeMillis,
) : TokenProvider {
    private val _account = MutableStateFlow<Account?>(null)
    val account: StateFlow<Account?> = _account.asStateFlow()

    /** One-shot explanation shown on the sign-in/store screens (e.g. "session expired"). */
    private val _notice = MutableStateFlow<String?>(null)
    val notice: StateFlow<String?> = _notice.asStateFlow()

    /** Called after the session ends so callers can drop that account's caches/downloads. */
    var onSessionEnded: (suspend (Account) -> Unit)? = null

    @Volatile
    private var session: AuthSession? = null
    private val mutex = Mutex()
    @Volatile
    private var loaded = false

    val deviceFlowAvailable: Boolean get() = clientId.isNotBlank()

    /** Cache scope for the current caller: the account scope or "anon". */
    override val cacheScope: String get() = session?.scope ?: ANON_SCOPE

    suspend fun load() = mutex.withLock {
        if (loaded) return@withLock
        when (val r = withContext(Dispatchers.IO) { store.load() }) {
            is CredentialLoadResult.Present -> setSession(r.session)
            CredentialLoadResult.Absent -> Unit
            CredentialLoadResult.Invalidated ->
                _notice.value = "Your saved GitHub sign-in could not be decrypted on this device (for example after a restore) and was removed. Sign in again."
        }
        loaded = true
    }

    /**
     * The token to use for the next request, refreshed if it is about to expire.
     * Returns null when signed out (requests are then made anonymously).
     */
    override suspend fun currentToken(): GitHubToken? {
        val s = session ?: return null
        if (!s.isExpired(clock(), REFRESH_SKEW_MILLIS)) return s.token
        return mutex.withLock {
            val current = session ?: return@withLock null
            if (current !== s) return@withLock current.token // refreshed concurrently
            if (current.canRefresh(clock()) && deviceFlowAvailable) {
                val refreshed = try {
                    authClient.refresh(clientId, current.refreshToken!!.reveal())
                } catch (_: GitHubError) {
                    // Offline: keep using the old token until it really expires.
                    return@withLock if (!current.isExpired(clock())) current.token else null
                }
                if (refreshed != null) {
                    val next = sessionFrom(refreshed, current.login, current.userId, AuthMethod.DEVICE_FLOW)
                    withContext(Dispatchers.IO) { store.save(next) }
                    setSession(next)
                    return@withLock next.token
                }
            }
            if (!current.isExpired(clock())) return@withLock current.token
            endSession(current, EXPIRED_NOTICE)
            null
        }
    }

    /**
     * Reports that GitHub rejected [token] with 401. Ends the session if it is still the current
     * one, so later requests run anonymously and the UI asks the user to sign in again.
     */
    override suspend fun onUnauthorized(token: GitHubToken): Unit = mutex.withLock {
        val current = session ?: return@withLock
        if (current.token == token) endSession(current, EXPIRED_NOTICE)
    }

    // ------------------------------------------------------------------ device flow

    suspend fun startDeviceFlow(): DeviceCodeDto {
        check(deviceFlowAvailable) { "No GitHub client ID configured" }
        return authClient.requestDeviceCode(clientId, scope)
    }

    suspend fun pollDeviceFlow(deviceCode: String): DevicePoll = authClient.pollToken(clientId, deviceCode)

    /** Completes sign-in with an authorized device-flow token: identifies the user and stores the session. */
    suspend fun completeDeviceFlow(token: TokenResponseDto): Account {
        val access = GitHubToken(token.accessToken!!)
        val user = api.fetchUser(access)
        return save(sessionFrom(token, user.login, user.id, AuthMethod.DEVICE_FLOW))
    }

    /** Signs in with a personal access token after verifying it with `GET /user`. */
    suspend fun signInWithToken(token: GitHubToken): Account {
        val user = api.fetchUser(token)
        return save(AuthSession(token, null, null, null, user.login, user.id, AuthMethod.PERSONAL_ACCESS_TOKEN))
    }

    private suspend fun save(next: AuthSession): Account = mutex.withLock {
        val previous = session
        withContext(Dispatchers.IO) { store.save(next) }
        setSession(next)
        _notice.value = null
        if (previous != null && previous.userId != next.userId) onSessionEnded?.invoke(accountOf(previous))
        accountOf(next)
    }

    suspend fun signOut() = mutex.withLock {
        session?.let { endSession(it, null) }
    }

    fun clearNotice() {
        _notice.value = null
    }

    private suspend fun endSession(s: AuthSession, notice: String?) {
        withContext(Dispatchers.IO) { store.clear() }
        session = null
        _account.value = null
        _notice.value = notice
        onSessionEnded?.invoke(accountOf(s))
    }

    private fun setSession(s: AuthSession) {
        session = s
        _account.value = accountOf(s)
    }

    private fun accountOf(s: AuthSession) = Account(s.login, s.userId, s.method)

    private fun sessionFrom(t: TokenResponseDto, login: String, userId: Long, method: AuthMethod): AuthSession {
        val now = clock()
        return AuthSession(
            token = GitHubToken(t.accessToken!!),
            refreshToken = t.refreshToken?.takeIf { it.isNotEmpty() }?.let(::GitHubToken),
            expiresAtMillis = t.expiresIn?.takeIf { it > 0 }?.let { now + it * 1000 },
            refreshExpiresAtMillis = t.refreshTokenExpiresIn?.takeIf { it > 0 }?.let { now + it * 1000 },
            login = login,
            userId = userId,
            method = method,
        )
    }

    companion object {
        const val ANON_SCOPE = "anon"
        private const val REFRESH_SKEW_MILLIS = 5 * 60 * 1000L
        const val EXPIRED_NOTICE = "Your GitHub session has expired or was revoked. Sign in again to see private apps. Public apps remain available."
    }
}
