package com.myprivatestore.app.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** A GitHub repository coordinate. Validated before construction (see InputValidation). */
@Serializable
data class RepoRef(val owner: String, val repo: String) {
    /** Stable, case-insensitive key for caches; contains no secret. */
    val key: String get() = "${owner.lowercase()}/${repo.lowercase()}"
    val htmlUrl: String get() = "https://github.com/$owner/$repo"
    override fun toString(): String = "$owner/$repo"
}

/** Subset of GitHub's "release" object that Bolt Store needs. */
@Serializable
data class ReleaseDto(
    val id: Long,
    @SerialName("tag_name") val tagName: String,
    val name: String? = null,
    val body: String? = null,
    val draft: Boolean = false,
    val prerelease: Boolean = false,
    @SerialName("published_at") val publishedAt: String? = null,
    @SerialName("created_at") val createdAt: String? = null,
    @SerialName("html_url") val htmlUrl: String? = null,
    val assets: List<ReleaseAssetDto> = emptyList(),
)

/**
 * Subset of GitHub's "release asset" object. `browser_download_url` is intentionally ignored:
 * downloads always go through `GET /repos/{o}/{r}/releases/assets/{id}`.
 * [digest] is GitHub's server-computed checksum, e.g. `sha256:…` (present for assets uploaded
 * since mid-2025).
 */
@Serializable
data class ReleaseAssetDto(
    val id: Long,
    val name: String,
    val size: Long = 0,
    val state: String? = null,
    @SerialName("content_type") val contentType: String? = null,
    val digest: String? = null,
)

/** Subset of GitHub's "repository" object used for diagnostics. */
@Serializable
data class RepositoryDto(
    @SerialName("full_name") val fullName: String? = null,
    val private: Boolean = false,
)

/** Subset of `GET /user`. */
@Serializable
data class UserDto(
    val login: String,
    val id: Long,
    val name: String? = null,
)

/** `POST https://github.com/login/device/code` response. */
@Serializable
data class DeviceCodeDto(
    @SerialName("device_code") val deviceCode: String,
    @SerialName("user_code") val userCode: String,
    @SerialName("verification_uri") val verificationUri: String,
    @SerialName("expires_in") val expiresIn: Int = 900,
    val interval: Int = 5,
)

/** `POST https://github.com/login/oauth/access_token` response (success or error shape). */
@Serializable
data class TokenResponseDto(
    @SerialName("access_token") val accessToken: String? = null,
    @SerialName("token_type") val tokenType: String? = null,
    val scope: String? = null,
    @SerialName("expires_in") val expiresIn: Long? = null,
    @SerialName("refresh_token") val refreshToken: String? = null,
    @SerialName("refresh_token_expires_in") val refreshTokenExpiresIn: Long? = null,
    val error: String? = null,
    @SerialName("error_description") val errorDescription: String? = null,
    val interval: Int? = null,
)
