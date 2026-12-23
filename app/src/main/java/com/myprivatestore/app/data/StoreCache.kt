package com.myprivatestore.app.data

import com.myprivatestore.app.download.Sha256
import com.myprivatestore.app.model.ReleaseDto
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import java.io.File
import java.io.IOException

/** Last valid catalog file of one catalog source, with its ETag. */
@Serializable
data class CachedCatalog(val sourceKey: String, val etag: String? = null, val fetchedAtMillis: Long, val content: String)

/** Last releases list of one repository, with its ETag. */
@Serializable
data class CachedReleases(val repoKey: String, val etag: String? = null, val fetchedAtMillis: Long, val releases: List<ReleaseDto>)

/**
 * Offline cache for the catalog and release metadata, stored in `noBackupFilesDir`.
 *
 * PRIVACY: every entry lives in a **scope directory** – `anon` for data fetched without a token,
 * or `u<GitHub user id>` for data fetched while signed in. Data fetched with one account is
 * therefore never shown to another account or to anonymous use, and signing out deletes the
 * account's scope. The cache contains no credentials. Contents are re-validated when loaded.
 */
class StoreCache(private val root: File) {

    @Synchronized
    fun readCatalog(scope: String, sourceKey: String): CachedCatalog? =
        read(file(scope, "catalog", sourceKey), CachedCatalog.serializer())?.takeIf { it.sourceKey == sourceKey }

    @Synchronized
    fun writeCatalog(scope: String, value: CachedCatalog) = write(file(scope, "catalog", value.sourceKey), CachedCatalog.serializer(), value)

    @Synchronized
    fun readReleases(scope: String, repoKey: String): CachedReleases? =
        read(file(scope, "releases", repoKey), CachedReleases.serializer())?.takeIf { it.repoKey == repoKey }

    @Synchronized
    fun writeReleases(scope: String, value: CachedReleases) = write(file(scope, "releases", value.repoKey), CachedReleases.serializer(), value)

    @Synchronized
    fun clearScope(scope: String) {
        File(root, sanitize(scope)).deleteRecursively()
    }

    @Synchronized
    fun clearAll() {
        root.listFiles()?.forEach { it.deleteRecursively() }
    }

    fun sizeBytes(): Long = root.walkTopDown().filter { it.isFile }.sumOf { it.length() }

    private fun file(scope: String, kind: String, key: String): File {
        val name = kind + "-" + Sha256.toHex(Sha256.of(key.toByteArray())).take(32) + ".json"
        return File(File(root, sanitize(scope)), name)
    }

    private fun sanitize(scope: String) = scope.filter { it.isLetterOrDigit() || it == '-' || it == '_' }.ifEmpty { "anon" }

    private fun <T> read(file: File, serializer: KSerializer<T>): T? = try {
        if (!file.isFile) null else CatalogParser.json.decodeFromString(serializer, file.readText())
    } catch (_: Exception) {
        file.delete()
        null
    }

    private fun <T> write(file: File, serializer: KSerializer<T>, value: T) {
        try {
            file.parentFile?.mkdirs()
            val tmp = File(file.parentFile, file.name + ".tmp")
            tmp.writeText(CatalogParser.json.encodeToString(serializer, value))
            if (!tmp.renameTo(file)) {
                file.delete()
                if (!tmp.renameTo(file)) throw IOException("rename failed")
            }
        } catch (_: IOException) {
            // Best-effort; live data is still shown.
        }
    }
}
