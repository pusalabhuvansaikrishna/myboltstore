package com.myprivatestore.app.download

import okio.Buffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class Sha256Test {

    @get:Rule
    val tmp = TemporaryFolder()

    private val abcHex = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
    private val emptyHex = "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"

    @Test
    fun `known test vectors`() {
        assertEquals(abcHex, Sha256.toHex(Sha256.of("abc".toByteArray())))
        assertEquals(emptyHex, Sha256.toHex(Sha256.of(ByteArray(0))))
    }

    @Test
    fun `hex round trip and validation`() {
        val bytes = Sha256.fromHex(abcHex)!!
        assertEquals(abcHex, Sha256.toHex(bytes))
        assertArrayEquals(bytes, Sha256.fromHex(abcHex.uppercase()))
        assertNull(Sha256.fromHex(abcHex.dropLast(2)))
        assertNull(Sha256.fromHex("zz" + abcHex.drop(2)))
    }

    @Test
    fun `matches compares digests in constant time and accepts either case`() {
        val digest = Sha256.of("abc".toByteArray())
        assertTrue(Sha256.matches(digest, abcHex))
        assertTrue(Sha256.matches(digest, abcHex.uppercase()))
        assertFalse(Sha256.matches(digest, emptyHex))
        assertFalse(Sha256.matches(digest, "not-hex"))
    }

    @Test
    fun `streaming writer computes the same hash as a full read and reports progress`() {
        val data = ByteArray(1_000_000) { (it % 251).toByte() }
        val target = tmp.newFile("x.apk.part")
        val progress = mutableListOf<Long>()
        val result = StreamingFileWriter.write(Buffer().write(data), target, maxBytes = data.size.toLong()) { progress += it }
        assertEquals(data.size.toLong(), result.bytesWritten)
        assertArrayEquals(Sha256.of(data), result.sha256)
        assertArrayEquals(Sha256.of(data), Sha256.of(target))
        assertEquals(data.size.toLong(), progress.last())
        assertTrue(progress.size > 2)
    }

    @Test(expected = SizeLimitExceededException::class)
    fun `streaming writer aborts when the body exceeds the limit`() {
        StreamingFileWriter.write(Buffer().write(ByteArray(2048)), tmp.newFile("big.part"), maxBytes = 1024)
    }

    @Test
    fun `apk storage deletes stale files but keeps an active part file`() {
        val dir = tmp.newFolder("apks")
        val storage = ApkStorage(dir)
        val now = System.currentTimeMillis()
        val oldApk = dir.resolve("a-1.apk").apply { writeText("x"); setLastModified(now - ApkStorage.DEFAULT_RETENTION_MILLIS - 1000) }
        val freshApk = dir.resolve("b-1.apk").apply { writeText("x"); setLastModified(now) }
        val stalePart = dir.resolve("c-1.apk.part").apply { writeText("x"); setLastModified(now - ApkStorage.STALE_PART_MILLIS - 1000) }
        val activePart = dir.resolve("d-1.apk.part").apply { writeText("x"); setLastModified(now) }
        storage.cleanupStale(now = now)
        assertFalse(oldApk.exists())
        assertTrue(freshApk.exists())
        assertFalse(stalePart.exists())
        assertTrue(activePart.exists())
        storage.deleteAll()
        assertEquals(0L, storage.sizeBytes())
    }

    @Test
    fun `resumed write appends and hashes the whole file`() {
        val data = ByteArray(700_000) { (it % 251).toByte() }
        val target = tmp.newFile("resume.part")
        target.writeBytes(data.copyOfRange(0, 300_000))
        val result = StreamingFileWriter.write(
            Buffer().write(data.copyOfRange(300_000, data.size)), target, maxBytes = data.size.toLong(), resumeFrom = 300_000,
        )
        assertEquals(data.size.toLong(), result.bytesWritten)
        org.junit.Assert.assertArrayEquals(Sha256.of(data), result.sha256)
        org.junit.Assert.assertArrayEquals(data, target.readBytes())
    }
}
