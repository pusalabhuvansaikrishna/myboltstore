package com.myprivatestore.app.download

import java.io.File
import java.io.InputStream
import java.security.MessageDigest

object Sha256 {
    fun newDigest(): MessageDigest = MessageDigest.getInstance("SHA-256")

    fun of(bytes: ByteArray): ByteArray = newDigest().digest(bytes)

    fun of(input: InputStream): ByteArray {
        val digest = newDigest()
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            digest.update(buffer, 0, n)
        }
        return digest.digest()
    }

    fun of(file: File): ByteArray = file.inputStream().use { of(it) }

    fun toHex(bytes: ByteArray): String {
        val chars = CharArray(bytes.size * 2)
        bytes.forEachIndexed { i, b ->
            val v = b.toInt() and 0xFF
            chars[i * 2] = HEX[v ushr 4]
            chars[i * 2 + 1] = HEX[v and 0x0F]
        }
        return String(chars)
    }

    /** Parses 64 hex characters (any case) into 32 bytes, or returns null. */
    fun fromHex(hex: String): ByteArray? {
        if (hex.length != 64) return null
        val out = ByteArray(32)
        for (i in 0 until 32) {
            val hi = Character.digit(hex[i * 2], 16)
            val lo = Character.digit(hex[i * 2 + 1], 16)
            if (hi < 0 || lo < 0) return null
            out[i] = ((hi shl 4) or lo).toByte()
        }
        return out
    }

    /** Constant-time comparison of a computed digest with the expected hex value. */
    fun matches(actual: ByteArray, expectedHex: String): Boolean {
        val expected = fromHex(expectedHex) ?: return false
        return MessageDigest.isEqual(actual, expected)
    }

    private val HEX = "0123456789abcdef".toCharArray()
}
