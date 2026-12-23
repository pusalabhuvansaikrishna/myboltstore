package com.myprivatestore.app

import com.myprivatestore.app.data.CatalogSource
import com.myprivatestore.app.model.ApkAssetInfo
import com.myprivatestore.app.model.CatalogApp
import com.myprivatestore.app.model.ReleaseInfo
import com.myprivatestore.app.model.ReleaseMetadata
import com.myprivatestore.app.model.RepoRef
import com.myprivatestore.app.model.StoreApp
import com.myprivatestore.app.model.Visibility
import com.myprivatestore.app.repository.TokenProvider
import com.myprivatestore.app.security.GitHubToken

/** Shared test data. The token is a FAKE value that only has the shape of a GitHub token. */
object TestFixtures {
    const val FAKE_TOKEN = "github_pat_TESTONLY_NotARealToken_0000000000"
    val token = GitHubToken(FAKE_TOKEN)
    val repo = RepoRef("octo-org", "geox")
    val catalogSource = CatalogSource(RepoRef("octo-org", "bolt-store"), "catalog.json")

    const val SHA_A = "a3f1c2d4e5b6a7980123456789abcdef0123456789abcdef0123456789abcdef"
    const val SHA_B = "b3f1c2d4e5b6a7980123456789abcdef0123456789abcdef0123456789abcdef"

    fun appJson(
        id: String = "geox",
        owner: String = "octo-org",
        repo: String = "geox",
        visibility: String = "public",
        extra: String = "",
    ) = """
        {
          "id": "$id",
          "name": "GeoX",
          "description": "Mock location app",
          "owner": "$owner",
          "repo": "$repo",
          "category": "Tools",
          "visibility": "$visibility"
          $extra
        }
    """.trimIndent()

    fun catalogJson(vararg apps: String, schemaVersion: String = "2") = """
        {
          "schemaVersion": $schemaVersion,
          "storeName": "Bolt Store",
          "updatedAt": "2026-12-01T00:00:00Z",
          "apps": [${apps.joinToString(",")}]
        }
    """.trimIndent()

    fun releaseJson(
        id: Long = 1,
        tag: String = "v1.1.0",
        assets: String = assetJson(),
        body: String = "Fixes",
        draft: Boolean = false,
        prerelease: Boolean = false,
        publishedAt: String = "2026-12-01T00:00:00Z",
    ) = """{"id":$id,"tag_name":"$tag","name":"$tag","body":${kotlinx.serialization.json.JsonPrimitive(body)},"draft":$draft,"prerelease":$prerelease,"published_at":"$publishedAt","html_url":"https://github.com/octo-org/geox/releases/tag/$tag","assets":[$assets]}"""

    fun assetJson(id: Long = 7, name: String = "geox-v1.1.0.apk", size: Long = 4, digest: String? = "sha256:$SHA_A", state: String = "uploaded") =
        """{"id":$id,"name":"$name","size":$size,"state":"$state"${digest?.let { ",\"digest\":\"$it\"" } ?: ""}}"""

    fun entry(
        id: String = "geox",
        packageName: String? = "com.gpsmock.app",
        visibility: Visibility = Visibility.PUBLIC,
        includePrereleases: Boolean = false,
        pattern: String? = null,
        pin: String? = null,
    ) = CatalogApp(
        id = id, name = "GeoX", description = "", repository = repo, packageName = packageName, category = "Tools",
        iconPath = null, iconUrl = null, visibility = visibility, order = 1, includePrereleases = includePrereleases,
        apkAssetPattern = pattern, signingCertificateSha256 = pin,
    )

    fun release(versionCode: Long? = 2, versionName: String = "1.1.0", minSdk: Int? = 26, size: Long = 4, sha: String? = SHA_A) = ReleaseInfo(
        id = 1, tag = "v$versionName", name = "v$versionName", publishedAt = "2026-12-01T00:00:00Z", htmlUrl = null, notes = "",
        prerelease = false, asset = ApkAssetInfo(7, "geox.apk", size, sha),
        metadata = if (versionCode != null || minSdk != null) ReleaseMetadata(versionCode = versionCode, minSdk = minSdk) else null,
    )

    fun storeApp(release: ReleaseInfo? = release(), packageName: String? = "com.gpsmock.app") =
        StoreApp(entry(packageName = packageName), release, null)

    /** Token provider for tests; records rejected tokens. */
    class FakeTokens(var token: GitHubToken? = null) : TokenProvider {
        val rejected = mutableListOf<GitHubToken>()
        override val cacheScope: String get() = if (token == null) "anon" else "u1"
        override suspend fun currentToken(): GitHubToken? = token
        override suspend fun onUnauthorized(token: GitHubToken) {
            rejected += token
            this.token = null
        }
    }
}
