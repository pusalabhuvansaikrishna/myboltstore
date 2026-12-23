package com.myprivatestore.app.download

import java.io.File

/**
 * APK storage in app-specific cache (`cacheDir/apks`). No storage permission is needed, other
 * apps cannot read it, and the system may reclaim it under storage pressure. The FileProvider
 * exposes only this directory (res/xml/file_paths.xml).
 *
 * Files are named `<appId>@<assetId>.apk[.part]`. `@` cannot occur in an app id, so one app's
 * files never match another's prefix, and a partial file is only resumed for the same asset.
 */
class ApkStorage(private val dir: File) {

    fun partFile(appId: String, assetId: Long): File = File(ensureDir(), "$appId@$assetId.apk.part")
    fun apkFile(appId: String, assetId: Long): File = File(ensureDir(), "$appId@$assetId.apk")

    /** Deletes every file of [appId] except those of [keepAssetId]. */
    fun deleteFor(appId: String, keepAssetId: Long? = null) {
        dir.listFiles()?.forEach { f ->
            if (f.name.startsWith("$appId@") && (keepAssetId == null || !f.name.startsWith("$appId@$keepAssetId."))) f.delete()
        }
    }

    /** Completed (non-partial) APK files of [appId]. */
    fun apkFileNamesFor(appId: String): List<File> =
        dir.listFiles()?.filter { it.name.startsWith("$appId@") && it.name.endsWith(".apk") }.orEmpty()

    /** Free space available for downloads. */
    fun usableBytes(): Long = ensureDir().usableSpace

    /**
     * Removes interrupted downloads not written to for [STALE_PART_MILLIS] (so an active download
     * is never touched) and verified APKs older than [maxAgeMillis].
     */
    fun cleanupStale(maxAgeMillis: Long = DEFAULT_RETENTION_MILLIS, now: Long = System.currentTimeMillis()) {
        dir.listFiles()?.forEach { file ->
            val age = now - file.lastModified()
            val stale = if (file.name.endsWith(".part")) age > STALE_PART_MILLIS else age > maxAgeMillis
            if (stale) file.delete()
        }
    }

    fun deleteAll() {
        dir.listFiles()?.forEach { it.delete() }
    }

    fun sizeBytes(): Long = dir.listFiles()?.sumOf { it.length() } ?: 0L

    private fun ensureDir(): File = dir.apply { mkdirs() }

    companion object {
        const val DEFAULT_RETENTION_MILLIS = 24L * 60 * 60 * 1000
        /** Partial downloads are kept this long so Retry can resume them. */
        const val STALE_PART_MILLIS = 6L * 60 * 60 * 1000
    }
}
