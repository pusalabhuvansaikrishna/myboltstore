package com.myprivatestore.app.download

import okio.BufferedSource
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/** Outcome of streaming a body to disk. */
class StreamResult(val bytesWritten: Long, val sha256: ByteArray)

/**
 * Thrown when a download exceeds the expected/maximum size. Deliberately not an IOException, so
 * it is not mistaken for a network failure by the HTTP layer.
 */
class SizeLimitExceededException : RuntimeException("Download exceeded the expected size")

/** Thrown when the file cannot be written locally (e.g. storage full). Not an IOException for the same reason. */
class LocalStorageException : RuntimeException("Could not write download to local storage")

/**
 * Streams [source] into [target] in fixed-size chunks while computing SHA-256, so the APK is
 * never held in memory. [maxBytes] guards against an endless or oversized body.
 *
 * When [resumeFrom] > 0 the first [resumeFrom] bytes already in [target] are hashed and the body
 * is appended (HTTP Range resume); otherwise [target] is overwritten.
 * [onProgress] receives the total number of bytes on disk, throttled to roughly every 256 KiB.
 *
 * Network read errors propagate as IOException; local write errors become [LocalStorageException].
 */
object StreamingFileWriter {
    private const val CHUNK = 64 * 1024
    private const val PROGRESS_STEP = 256 * 1024L

    fun write(
        source: BufferedSource,
        target: File,
        maxBytes: Long,
        resumeFrom: Long = 0,
        onProgress: (bytes: Long) -> Unit = {},
    ): StreamResult {
        val digest = Sha256.newDigest()
        val buffer = ByteArray(CHUNK)
        var total = 0L
        if (resumeFrom > 0) {
            try {
                target.inputStream().use { input ->
                    while (total < resumeFrom) {
                        val n = input.read(buffer, 0, minOf(buffer.size.toLong(), resumeFrom - total).toInt())
                        if (n < 0) break
                        digest.update(buffer, 0, n)
                        total += n
                    }
                }
            } catch (_: IOException) {
                throw LocalStorageException()
            }
            if (total != resumeFrom) throw LocalStorageException()
        }
        var lastReported = total
        val out = try {
            FileOutputStream(target, resumeFrom > 0)
        } catch (_: IOException) {
            throw LocalStorageException()
        }
        out.use {
            val input = source.inputStream()
            while (true) {
                val n = input.read(buffer) // network IOException propagates
                if (n < 0) break
                total += n
                if (total > maxBytes) throw SizeLimitExceededException()
                digest.update(buffer, 0, n)
                try {
                    out.write(buffer, 0, n)
                } catch (_: IOException) {
                    throw LocalStorageException()
                }
                if (total - lastReported >= PROGRESS_STEP) {
                    lastReported = total
                    onProgress(total)
                }
            }
            try {
                out.flush()
                out.fd.sync()
            } catch (_: IOException) {
                throw LocalStorageException()
            }
        }
        onProgress(total)
        return StreamResult(total, digest.digest())
    }
}
