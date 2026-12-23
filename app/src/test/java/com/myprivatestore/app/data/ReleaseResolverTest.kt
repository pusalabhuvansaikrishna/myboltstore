package com.myprivatestore.app.data

import com.myprivatestore.app.TestFixtures
import com.myprivatestore.app.TestFixtures.SHA_A
import com.myprivatestore.app.TestFixtures.SHA_B
import com.myprivatestore.app.TestFixtures.assetJson
import com.myprivatestore.app.TestFixtures.releaseJson
import com.myprivatestore.app.model.ReleaseDto
import com.myprivatestore.app.network.GitHubError
import kotlinx.serialization.builtins.ListSerializer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReleaseResolverTest {

    private val arm64 = listOf("arm64-v8a", "armeabi-v7a", "armeabi")

    private fun releases(vararg json: String): List<ReleaseDto> =
        CatalogParser.json.decodeFromString(ListSerializer(ReleaseDto.serializer()), "[${json.joinToString(",")}]")

    private fun select(list: List<ReleaseDto>, entry: com.myprivatestore.app.model.CatalogApp = TestFixtures.entry()) =
        ReleaseResolver.select(list, entry, arm64)

    @Test
    fun `newest published release with an apk wins`() {
        val r = select(
            releases(
                releaseJson(id = 1, tag = "v1.0.0", publishedAt = "2026-10-01T00:00:00Z"),
                releaseJson(id = 3, tag = "v1.2.0", publishedAt = "2026-12-01T00:00:00Z"),
                releaseJson(id = 2, tag = "v1.1.0", publishedAt = "2026-11-01T00:00:00Z"),
            )
        ) as ReleaseSelection.Found
        assertEquals("v1.2.0", r.release.tag)
        assertEquals("1.2.0", r.release.versionName)
        assertEquals(SHA_A, r.release.expectedSha256)
    }

    @Test
    fun `drafts are never offered and prereleases only when configured`() {
        val list = releases(
            releaseJson(id = 1, tag = "v1.0.0", publishedAt = "2026-10-01T00:00:00Z"),
            releaseJson(id = 2, tag = "v2.0.0-beta", prerelease = true, publishedAt = "2026-11-01T00:00:00Z"),
            releaseJson(id = 3, tag = "v3.0.0", draft = true, publishedAt = "2026-12-01T00:00:00Z"),
        )
        assertEquals("v1.0.0", (select(list) as ReleaseSelection.Found).release.tag)
        assertEquals("v2.0.0-beta", (select(list, TestFixtures.entry(includePrereleases = true)) as ReleaseSelection.Found).release.tag)
    }

    @Test
    fun `release without apk falls back to an older one, none at all is reported`() {
        val noApk = releaseJson(id = 2, tag = "v2.0.0", assets = assetJson(name = "source.zip"), publishedAt = "2026-12-01T00:00:00Z")
        val withApk = releaseJson(id = 1, tag = "v1.0.0", publishedAt = "2026-10-01T00:00:00Z")
        assertEquals("v1.0.0", (select(releases(noApk, withApk)) as ReleaseSelection.Found).release.tag)
        assertTrue((select(releases(noApk)) as ReleaseSelection.Unavailable).error is GitHubError.NoApkAsset)
        assertTrue((select(emptyList()) as ReleaseSelection.Unavailable).error is GitHubError.NoPublishedRelease)
    }

    @Test
    fun `the first asset is not assumed to be the apk`() {
        val assets = listOf(
            assetJson(id = 1, name = "mapping.txt"),
            assetJson(id = 2, name = "app.aab"),
            assetJson(id = 3, name = "app-release.apk"),
            assetJson(id = 4, name = "broken.apk", state = "starter"),
            assetJson(id = 5, name = "empty.apk", size = 0),
        ).joinToString(",")
        val r = select(releases(releaseJson(assets = assets))) as ReleaseSelection.Found
        assertEquals(3L, r.release.asset.id)
    }

    @Test
    fun `debug and unsigned builds are avoided and device abi is preferred`() {
        val assets = listOf(
            assetJson(id = 1, name = "app-debug.apk"),
            assetJson(id = 2, name = "app-release-unsigned.apk"),
            assetJson(id = 3, name = "app-x86_64-release.apk"),
            assetJson(id = 4, name = "app-universal-release.apk"),
            assetJson(id = 5, name = "app-arm64-v8a-release.apk"),
        ).joinToString(",")
        assertEquals(5L, (select(releases(releaseJson(assets = assets))) as ReleaseSelection.Found).release.asset.id)
        val x86Only = listOf(assetJson(id = 3, name = "app-x86_64.apk"), assetJson(id = 4, name = "app-universal.apk")).joinToString(",")
        assertEquals(4L, (select(releases(releaseJson(assets = x86Only))) as ReleaseSelection.Found).release.asset.id)
    }

    @Test
    fun `asset pattern filters candidates`() {
        val assets = listOf(assetJson(id = 1, name = "geox-v1.apk"), assetJson(id = 2, name = "other-v1.apk")).joinToString(",")
        val r = select(releases(releaseJson(assets = assets)), TestFixtures.entry(pattern = "other-.*\\.apk")) as ReleaseSelection.Found
        assertEquals(2L, r.release.asset.id)
        val none = select(releases(releaseJson(assets = assets)), TestFixtures.entry(pattern = "nothing\\.apk"))
        assertTrue((none as ReleaseSelection.Unavailable).error is GitHubError.NoApkAsset)
    }

    @Test
    fun `metadata marker is parsed, stripped and validated`() {
        val body = "Fixed things\n\n<!-- boltstore {\"packageName\":\"com.gpsmock.app\",\"versionCode\":5,\"versionName\":\"1.4.0\",\"minSdk\":24,\"sha256\":\"$SHA_A\"} -->"
        val r = (select(releases(releaseJson(body = body))) as ReleaseSelection.Found).release
        assertEquals(5L, r.versionCode)
        assertEquals("1.4.0", r.versionName)
        assertEquals(24, r.minSdk)
        assertEquals("com.gpsmock.app", r.packageName)
        assertEquals("Fixed things", r.notes)
    }

    @Test
    fun `metadata checksum that disagrees with github digest rejects the release`() {
        val body = "<!-- boltstore {\"sha256\":\"$SHA_B\"} -->"
        val r = select(releases(releaseJson(body = body)))
        assertTrue((r as ReleaseSelection.Unavailable).error is GitHubError.ChecksumConflict)
    }

    @Test
    fun `metadata checksum is used when github has no digest`() {
        val body = "<!-- boltstore {\"sha256\":\"${SHA_B.uppercase()}\"} -->"
        val r = (select(releases(releaseJson(body = body, assets = assetJson(digest = null)))) as ReleaseSelection.Found).release
        assertEquals(SHA_B, r.expectedSha256)
    }

    @Test
    fun `malformed metadata and digests are ignored`() {
        assertNull(ReleaseResolver.parseMetadata("<!-- boltstore {not json} -->"))
        assertNull(ReleaseResolver.parseDigest("md5:abc"))
        assertNull(ReleaseResolver.parseDigest("sha256:xyz"))
        assertEquals(SHA_A, ReleaseResolver.parseDigest("sha256:${SHA_A.uppercase()}"))
    }
}
