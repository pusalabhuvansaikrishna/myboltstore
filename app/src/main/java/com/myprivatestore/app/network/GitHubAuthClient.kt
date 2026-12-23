package com.myprivatestore.app.network

import com.myprivatestore.app.data.CatalogParser
import com.myprivatestore.app.model.DeviceCodeDto
import com.myprivatestore.app.model.TokenResponseDto
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException

/** Outcome of one device-flow token poll. */
sealed interface DevicePoll {
    data object Pending : DevicePoll
    /** GitHub asked to poll more slowly; [interval] is the new interval in seconds. */
    data class SlowDown(val interval: Int) : DevicePoll
    data class Authorized(val token: TokenResponseDto) : DevicePoll
    data object Expired : DevicePoll
    data object Denied : DevicePoll
    data class Failed(val message: String) : DevicePoll
}

/**
 * GitHub OAuth **device authorization flow** (RFC 8628) for a GitHub App or OAuth App.
 *
 * Only the public client ID is used – no client secret exists in the APK. GitHub Apps that use
 * the device flow may also refresh expiring user tokens without a client secret.
 * See https://docs.github.com/en/apps/creating-github-apps/authenticating-with-a-github-app/generating-a-user-access-token-for-a-github-app#using-the-device-flow-to-generate-a-user-access-token
 *
 * These calls go to github.com (not api.github.com) through a client that can never carry an
 * Authorization header. Bodies are parsed with size limits and errors never echo server text.
 */
class GitHubAuthClient(
    private val http: OkHttpClient,
    private val webBase: HttpUrl = HttpClients.GITHUB_WEB_BASE,
) {

    suspend fun requestDeviceCode(clientId: String, scope: String): DeviceCodeDto {
        val form = FormBody.Builder().add("client_id", clientId).apply { if (scope.isNotBlank()) add("scope", scope) }.build()
        val text = post(listOf("login", "device", "code"), form)
        val dto = try {
            CatalogParser.json.decodeFromString(DeviceCodeDto.serializer(), text)
        } catch (_: SerializationException) {
            throw deviceFlowError(text)
        } catch (_: IllegalArgumentException) {
            throw deviceFlowError(text)
        }
        return dto
    }

    suspend fun pollToken(clientId: String, deviceCode: String): DevicePoll {
        val form = FormBody.Builder()
            .add("client_id", clientId)
            .add("device_code", deviceCode)
            .add("grant_type", "urn:ietf:params:oauth:grant-type:device_code")
            .build()
        val response = parseToken(post(listOf("login", "oauth", "access_token"), form))
        return interpretPoll(response)
    }

    /** Exchanges a refresh token (GitHub App expiring user tokens). Returns null when refused. */
    suspend fun refresh(clientId: String, refreshToken: String): TokenResponseDto? {
        val form = FormBody.Builder()
            .add("client_id", clientId)
            .add("grant_type", "refresh_token")
            .add("refresh_token", refreshToken)
            .build()
        val response = parseToken(post(listOf("login", "oauth", "access_token"), form))
        return response.takeIf { it.error == null && !it.accessToken.isNullOrEmpty() }
    }

    private fun parseToken(text: String): TokenResponseDto = try {
        CatalogParser.json.decodeFromString(TokenResponseDto.serializer(), text)
    } catch (_: SerializationException) {
        TokenResponseDto(error = "invalid_response")
    } catch (_: IllegalArgumentException) {
        TokenResponseDto(error = "invalid_response")
    }

    private suspend fun post(path: List<String>, form: FormBody): String = withContext(Dispatchers.IO) {
        val url = webBase.newBuilder().apply { path.forEach { addPathSegment(it) } }.build()
        val request = Request.Builder()
            .url(url)
            .post(form)
            .header("Accept", "application/json")
            .header("User-Agent", GitHubClient.USER_AGENT)
            .build()
        try {
            http.newCall(request).execute().use { response ->
                when {
                    response.code == 429 -> throw GitHubError.RateLimited(null, false)
                    response.code in 500..599 -> throw GitHubError.ServerError(response.code)
                    // GitHub answers device-flow errors with 200 + {"error": …}; 4xx bodies have the same shape.
                    else -> GitHubClient.readLimited(response.body.source(), MAX_BYTES).toString(Charsets.UTF_8)
                }
            }
        } catch (e: IOException) {
            throw GitHubError.fromIOException(e)
        }
    }

    companion object {
        private const val MAX_BYTES = 64L * 1024

        /** Pure interpretation of a token-endpoint response. Unit-tested. */
        fun interpretPoll(r: TokenResponseDto): DevicePoll = when {
            r.error == null && !r.accessToken.isNullOrEmpty() -> DevicePoll.Authorized(r)
            r.error == "authorization_pending" -> DevicePoll.Pending
            r.error == "slow_down" -> DevicePoll.SlowDown(r.interval ?: 10)
            r.error == "expired_token" || r.error == "token_expired" -> DevicePoll.Expired
            r.error == "access_denied" -> DevicePoll.Denied
            r.error == "device_flow_disabled" -> DevicePoll.Failed("Device flow is not enabled for this GitHub App/OAuth App. Enable \"Device Flow\" in its GitHub settings.")
            r.error == "incorrect_client_credentials" -> DevicePoll.Failed("The GitHub client ID built into Bolt Store is not valid.")
            r.error == "incorrect_device_code" -> DevicePoll.Expired
            else -> DevicePoll.Failed("GitHub sign-in failed. Try again.")
        }

        private fun deviceFlowError(text: String): GitHubError {
            // Never echo the body; only recognise a few well-known error codes.
            return when {
                text.contains("device_flow_disabled") ->
                    DeviceFlowException("Device flow is not enabled for this GitHub App/OAuth App. Enable \"Device Flow\" in its GitHub settings.")
                text.contains("incorrect_client_credentials") || text.contains("Not Found") ->
                    DeviceFlowException("The GitHub client ID built into Bolt Store is not valid.")
                else -> DeviceFlowException("GitHub did not start the sign-in. Try again.")
            }
        }
    }
}

/** A device-flow failure with a safe, fixed message. */
class DeviceFlowException(message: String) : GitHubError(message) {
    override val kind = Kind.AUTH
}
