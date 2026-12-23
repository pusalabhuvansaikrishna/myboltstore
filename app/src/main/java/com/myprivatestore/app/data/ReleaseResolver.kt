package com.myprivatestore.app.data

import com.myprivatestore.app.model.ApkAssetInfo
import com.myprivatestore.app.model.CatalogApp
import com.myprivatestore.app.model.ReleaseAssetDto
import com.myprivatestore.app.model.ReleaseDto
import com.myprivatestore.app.model.ReleaseInfo
import com.myprivatestore.app.model.ReleaseMetadata
import com.myprivatestore.app.network.GitHubError
import kotlinx.serialization.SerializationException

/** Result of choosing the release + APK to offer for an app. */
sealed interface ReleaseSelection {
    data class Found(val release: ReleaseInfo) : ReleaseSelection
    data class Unavailable(val error: GitHubError) : ReleaseSelection
}

/**
 * Pure selection of the newest eligible release and its APK asset. Unit-tested.
 *
 * Rules:
 *  - Drafts are never offered; pre-releases only when the catalog entry sets includePrereleases.
 *  - A release is eligible only if it has a usable APK asset (name ends in `.apk`, upload state
 *    `uploaded`, non-empty). The first asset is never assumed to be the APK.
 *  - Among several APKs: the asset named in the release metadata wins; otherwise
 *    `apkAssetPattern` filters; then debug/unsigned builds are avoided; then an APK for this
 *    device's ABI, then a universal APK.
 *  - Newest = latest `published_at` (falls back to `created_at`).
 */
object ReleaseResolver {

    private val MARKER = Regex("<!--\\s*boltstore\\s*(\\{.*?})\\s*-->", RegexOption.DOT_MATCHES_ALL)
    private val KNOWN_ABIS = listOf("arm64-v8a", "armeabi-v7a", "x86_64", "x86", "armeabi")
    private const val MAX_NOTES = 20_000

    fun select(releases: List<ReleaseDto>, entry: CatalogApp, supportedAbis: List<String>): ReleaseSelection {
        val published = releases
            .filter { !it.draft && (entry.includePrereleases || !it.prerelease) }
            .sortedByDescending { it.publishedAt ?: it.createdAt ?: "" }
        if (published.isEmpty()) return ReleaseSelection.Unavailable(GitHubError.NoPublishedRelease())

        for (release in published) {
            val metadata = parseMetadata(release.body)
            val asset = selectApk(release.assets, entry.apkAssetPattern, metadata?.asset, supportedAbis) ?: continue
            val digest = parseDigest(asset.digest)
            val metaSha = metadata?.sha256?.lowercase()?.takeIf { CatalogParser.isValidSha256(it) }
            // The metadata hash only describes the asset it names (or the single APK).
            val metaAppliesToAsset = metadata?.asset == null || metadata.asset == asset.name
            if (digest != null && metaSha != null && metaAppliesToAsset && digest != metaSha) {
                return ReleaseSelection.Unavailable(GitHubError.ChecksumConflict())
            }
            val cleanMeta = metadata?.copy(
                sha256 = metaSha.takeIf { metaAppliesToAsset },
                packageName = metadata.packageName?.takeIf { CatalogParser.isValidPackageName(it) },
                versionCode = metadata.versionCode?.takeIf { it > 0 },
                minSdk = metadata.minSdk?.takeIf { it in 1..100 },
                versionName = metadata.versionName?.trim()?.takeIf { it.isNotEmpty() && it.length <= 100 && it.none(Char::isISOControl) },
            )
            return ReleaseSelection.Found(
                ReleaseInfo(
                    id = release.id,
                    tag = release.tagName,
                    name = release.name?.trim()?.takeIf { it.isNotEmpty() } ?: release.tagName,
                    publishedAt = release.publishedAt ?: release.createdAt,
                    htmlUrl = release.htmlUrl?.takeIf { it.startsWith("https://github.com/") },
                    notes = stripMetadata(release.body.orEmpty()).take(MAX_NOTES),
                    prerelease = release.prerelease,
                    asset = ApkAssetInfo(asset.id, asset.name, asset.size, digest),
                    metadata = cleanMeta,
                )
            )
        }
        return ReleaseSelection.Unavailable(GitHubError.NoApkAsset())
    }

    fun isUsableApk(asset: ReleaseAssetDto): Boolean =
        asset.name.endsWith(".apk", ignoreCase = true) &&
            (asset.state == null || asset.state == "uploaded") &&
            asset.size > 0

    fun selectApk(
        assets: List<ReleaseAssetDto>,
        pattern: String?,
        preferredName: String?,
        supportedAbis: List<String>,
    ): ReleaseAssetDto? {
        var candidates = assets.filter(::isUsableApk)
        if (candidates.isEmpty()) return null
        preferredName?.let { name -> candidates.firstOrNull { it.name == name }?.let { return it } }
        if (pattern != null) {
            val regex = runCatching { Regex(pattern) }.getOrNull() ?: return null
            candidates = candidates.filter { regex.matches(it.name) }
            if (candidates.isEmpty()) return null
        }
        if (candidates.size == 1) return candidates.single()

        // Avoid debug/unsigned builds when a proper release APK exists.
        candidates.filterNot { isDebugOrUnsigned(it.name) }.takeIf { it.isNotEmpty() }?.let { candidates = it }

        // ABI splits: keep only APKs for this device or without an ABI token (universal).
        val deviceAbis = supportedAbis.map { it.lowercase() }
        val abiOf = { a: ReleaseAssetDto -> KNOWN_ABIS.firstOrNull { abiToken(a.name, it) } }
        val compatible = candidates.filter { a -> abiOf(a)?.let { it in deviceAbis } ?: true }
        if (compatible.isNotEmpty()) candidates = compatible

        return candidates.sortedWith(
            compareBy<ReleaseAssetDto> { a ->
                val abi = abiOf(a)
                if (abi == null) deviceAbis.size else deviceAbis.indexOf(abi).let { if (it < 0) Int.MAX_VALUE else it }
            }.thenBy { if (it.name.contains("universal", ignoreCase = true)) 0 else 1 }
                .thenBy { it.name }
        ).first()
    }

    private fun isDebugOrUnsigned(name: String): Boolean {
        val n = name.lowercase()
        return n.contains("debug") || n.contains("unsigned")
    }

    private fun abiToken(name: String, abi: String): Boolean {
        val n = name.lowercase()
        val i = n.indexOf(abi)
        if (i < 0) return false
        // "x86" must not match inside "x86_64".
        val after = n.getOrNull(i + abi.length)
        return !(abi == "x86" && after == '_')
    }

    /** "sha256:ABC…" → "abc…" when well-formed. */
    fun parseDigest(digest: String?): String? {
        val value = digest?.trim() ?: return null
        if (!value.startsWith("sha256:", ignoreCase = true)) return null
        return value.substring(7).lowercase().takeIf { CatalogParser.isValidSha256(it) }
    }

    fun parseMetadata(body: String?): ReleaseMetadata? {
        val json = MARKER.find(body ?: return null)?.groupValues?.get(1) ?: return null
        if (json.length > 4096) return null
        return try {
            CatalogParser.json.decodeFromString(ReleaseMetadata.serializer(), json)
        } catch (_: SerializationException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    fun stripMetadata(body: String): String = MARKER.replace(body, "").trim()
}
