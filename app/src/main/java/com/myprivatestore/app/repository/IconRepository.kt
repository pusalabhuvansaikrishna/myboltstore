package com.myprivatestore.app.repository

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.myprivatestore.app.data.CatalogSource
import com.myprivatestore.app.download.Sha256
import com.myprivatestore.app.model.CatalogApp
import com.myprivatestore.app.network.GitHubClient
import com.myprivatestore.app.network.GitHubError
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Loads app icons declared in the catalog:
 *  - `iconPath`: a file in the catalog repository, read through the Contents API (with the
 *    signed-in token when there is one, so private catalog repositories work);
 *  - `iconUrl`: an https URL on an allowlisted GitHub content host, fetched without credentials.
 * Small in-memory LRU + bounded disk cache; no image library is needed.
 */
class IconRepository(
    private val client: GitHubClient,
    private val dir: File,
    private val tokens: TokenProvider,
    private val source: () -> CatalogSource?,
    private val isOnline: () -> Boolean,
) {
    private val memory = LruCache<String, ImageBitmap>(MEMORY_ENTRIES)
    private val failed = ConcurrentHashMap.newKeySet<String>()
    private val locks = ConcurrentHashMap<String, Mutex>()

    private fun keyFor(app: CatalogApp): String? {
        val id = app.iconUrl?.let { "url:$it" }
            ?: app.iconPath?.let { path -> source()?.let { "${tokens.cacheScope}:${it.repo.key}/$path" } }
            ?: return null
        return Sha256.toHex(Sha256.of(id.toByteArray())).take(32)
    }

    fun cached(app: CatalogApp): ImageBitmap? = keyFor(app)?.let { memory.get(it) }

    suspend fun load(app: CatalogApp): ImageBitmap? {
        val key = keyFor(app) ?: return null
        memory.get(key)?.let { return it }
        if (key in failed) return null
        return locks.getOrPut(key) { Mutex() }.withLock {
            memory.get(key) ?: withContext(Dispatchers.IO) { loadFromDiskOrNetwork(app, key) }?.also { memory.put(key, it) }
        }
    }

    private suspend fun loadFromDiskOrNetwork(app: CatalogApp, key: String): ImageBitmap? {
        val file = File(dir, "$key.img")
        if (file.exists() && System.currentTimeMillis() - file.lastModified() < DISK_TTL_MILLIS) {
            decode(file.readBytes())?.let { return it }
        }
        if (!isOnline()) return if (file.exists()) decode(file.readBytes()) else null
        val bytes = try {
            val url = app.iconUrl?.toHttpUrlOrNull()
            when {
                url != null -> client.fetchPublicFile(url, MAX_ICON_BYTES)
                app.iconPath != null -> {
                    val src = source() ?: return null
                    client.fetchRepoFile(src.repo, app.iconPath, tokens.currentToken(), MAX_ICON_BYTES)
                }
                else -> return null
            }
        } catch (_: GitHubError) {
            failed += key
            return if (file.exists()) decode(file.readBytes()) else null
        }
        val bitmap = decode(bytes) ?: run { failed += key; return null }
        runCatching {
            dir.mkdirs()
            file.writeBytes(bytes)
            trimDisk()
        }
        return bitmap
    }

    private fun decode(bytes: ByteArray): ImageBitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0 || bounds.outWidth > 4096 || bounds.outHeight > 4096) return null
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= TARGET_PX && bounds.outHeight / (sample * 2) >= TARGET_PX) sample *= 2
        val opts = BitmapFactory.Options().apply { inSampleSize = sample; inPreferredConfig = Bitmap.Config.ARGB_8888 }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)?.asImageBitmap()
    }

    private fun trimDisk() {
        val files = dir.listFiles()?.sortedByDescending { it.lastModified() } ?: return
        var total = 0L
        files.forEach { f ->
            total += f.length()
            if (total > MAX_DISK_BYTES) f.delete()
        }
    }

    fun clear() {
        memory.evictAll()
        failed.clear()
        dir.listFiles()?.forEach { it.delete() }
    }

    /** Allows a retry of icons that failed earlier (called on manual refresh). */
    fun forgetFailures() = failed.clear()

    fun sizeBytes(): Long = dir.listFiles()?.sumOf { it.length() } ?: 0L

    companion object {
        private const val MEMORY_ENTRIES = 64
        private const val MAX_ICON_BYTES = 512L * 1024
        private const val MAX_DISK_BYTES = 8L * 1024 * 1024
        private const val DISK_TTL_MILLIS = 7L * 24 * 60 * 60 * 1000
        private const val TARGET_PX = 192
    }
}
