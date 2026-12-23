package com.myprivatestore.app.model

import com.myprivatestore.app.network.GitHubError
import kotlinx.serialization.Serializable

/** The APK asset chosen from a release. */
data class ApkAssetInfo(
    val id: Long,
    val name: String,
    val size: Long,
    /** Lower-case hex SHA-256 from GitHub's server-computed asset digest, if available. */
    val sha256: String?,
)

/**
 * Optional machine-readable metadata embedded by the publishing workflow in the release body as
 * an HTML comment (invisible on github.com):
 *
 *     <!-- boltstore {"packageName":"com.example","versionCode":3,"versionName":"1.2.0","minSdk":26,"sha256":"…","asset":"app-v1.2.0.apk"} -->
 */
@Serializable
data class ReleaseMetadata(
    val packageName: String? = null,
    val versionCode: Long? = null,
    val versionName: String? = null,
    val minSdk: Int? = null,
    val sha256: String? = null,
    val asset: String? = null,
)

/** The newest eligible release of an app repository, with its APK. */
data class ReleaseInfo(
    val id: Long,
    val tag: String,
    val name: String,
    val publishedAt: String?,
    val htmlUrl: String?,
    /** Release notes with the metadata marker removed (GitHub Markdown, shown as text). */
    val notes: String,
    val prerelease: Boolean,
    val asset: ApkAssetInfo,
    val metadata: ReleaseMetadata?,
) {
    val versionName: String get() = metadata?.versionName ?: VersionNames.fromTag(tag)
    val versionCode: Long? get() = metadata?.versionCode
    val minSdk: Int? get() = metadata?.minSdk
    val packageName: String? get() = metadata?.packageName

    /**
     * Expected SHA-256 of the APK. When both GitHub's digest and the workflow metadata are present
     * they must agree (checked in ReleaseResolver); GitHub's server-computed digest wins.
     */
    val expectedSha256: String? get() = asset.sha256 ?: metadata?.sha256
}

/** A catalog entry combined with what is known about its latest release. */
data class StoreApp(
    val entry: CatalogApp,
    val release: ReleaseInfo?,
    /** Why no release could be resolved (or why the last refresh failed if [release] is cached). */
    val releaseError: GitHubError?,
    /** True when the release information comes from the cache and may be out of date. */
    val releaseFromCache: Boolean = false,
    /** True while the release is being fetched for the first time. */
    val releaseLoading: Boolean = false,
    /** Package name learned from a previous verified download (when neither catalog nor release declares it). */
    val learnedPackageName: String? = null,
) {
    val id: String get() = entry.id
    val name: String get() = entry.name

    /** Best known Android package name: catalog → release metadata → previously verified APK. */
    val packageName: String? get() = entry.packageName ?: release?.packageName ?: learnedPackageName
}

/** Version-name helpers used when a release does not declare a versionCode. */
object VersionNames {
    private val TAG_VERSION = Regex("(?:^|[^0-9A-Za-z])[vV]?(\\d+(?:\\.\\d+)*(?:[-+][0-9A-Za-z.\\-+]+)?)$")
    private val NUMERIC = Regex("^[vV]?(\\d+(?:\\.\\d+)*)([-+].*)?$")

    /** "v1.2.0" → "1.2.0", "geox-v1.2.0" → "1.2.0", "release-7" → "7"; otherwise the tag itself. */
    fun fromTag(tag: String): String {
        val t = tag.trim()
        if (NUMERIC.matches(t)) return t.removePrefix("v").removePrefix("V")
        return TAG_VERSION.find(t)?.groupValues?.get(1) ?: t
    }

    /**
     * Compares dotted numeric versions ("1.10" > "1.9"; "1.2" == "1.2.0"). A pre-release suffix
     * ("1.2.0-beta") sorts before the plain version. Returns null when either is not numeric.
     */
    fun compare(a: String?, b: String?): Int? {
        val pa = parse(a ?: return null) ?: return null
        val pb = parse(b ?: return null) ?: return null
        val n = maxOf(pa.first.size, pb.first.size)
        for (i in 0 until n) {
            val x = pa.first.getOrElse(i) { 0 }
            val y = pb.first.getOrElse(i) { 0 }
            if (x != y) return x.compareTo(y)
        }
        val sa = pa.second
        val sb = pb.second
        return when {
            sa == sb -> 0
            sa == null -> 1
            sb == null -> -1
            else -> sa.compareTo(sb)
        }
    }

    private fun parse(v: String): Pair<List<Long>, String?>? {
        val m = NUMERIC.matchEntire(v.trim()) ?: return null
        val nums = m.groupValues[1].split('.').map { it.toLongOrNull() ?: return null }
        // Build metadata ("+abc") does not affect precedence; a pre-release ("-beta") does.
        val suffix = m.groupValues[2].takeIf { it.startsWith("-") }
        return nums to suffix
    }
}
