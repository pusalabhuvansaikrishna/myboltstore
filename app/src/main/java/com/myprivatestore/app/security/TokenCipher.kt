package com.myprivatestore.app.security

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Encrypts/decrypts small secrets. Abstracted so storage logic can be tested with a fake. */
interface TokenCipher {
    /** Returns an opaque, printable ciphertext envelope. */
    fun encrypt(plaintext: ByteArray): String

    /** @throws GeneralSecurityException when the key is gone/invalidated or data was tampered with. */
    fun decrypt(envelope: String): ByteArray

    /** Destroys the key so any remaining ciphertext becomes permanently unreadable. */
    fun deleteKey()
}

/**
 * AES-256-GCM with a non-exportable key held by Android Keystore (hardware-backed TEE/StrongBox
 * where the device provides it). The key never leaves the Keystore; only ciphertext + IV are
 * written to app-private storage.
 *
 * This replaces the deprecated androidx.security:security-crypto (EncryptedSharedPreferences)
 * with a direct use of the platform API, which is actively supported on every API level we target.
 *
 * SECURITY BOUNDARY: entering the PAT manually keeps it out of the compiled APK and the
 * repository. Keystore encryption protects it at rest against casual file extraction and
 * backups, but on a rooted or otherwise compromised device an attacker who can run code as
 * this app can ask the Keystore to decrypt it. Use a fine-grained PAT restricted to the single
 * distribution repository with Contents: Read-only, so a leak exposes as little as possible.
 */
class KeystoreTokenCipher(private val alias: String = DEFAULT_ALIAS) : TokenCipher {

    private val keyStore: KeyStore by lazy { KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) } }

    private fun getOrCreateKey(): SecretKey {
        (keyStore.getKey(alias, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setRandomizedEncryptionRequired(true)
                .build()
        )
        return generator.generateKey()
    }

    override fun encrypt(plaintext: ByteArray): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val ciphertext = cipher.doFinal(plaintext)
        val encoder = Base64.getEncoder()
        return VERSION + ":" + encoder.encodeToString(cipher.iv) + ":" + encoder.encodeToString(ciphertext)
    }

    override fun decrypt(envelope: String): ByteArray {
        val parts = envelope.split(':')
        if (parts.size != 3 || parts[0] != VERSION) throw GeneralSecurityException("Unsupported envelope")
        val key = keyStore.getKey(alias, null) as? SecretKey
            ?: throw GeneralSecurityException("Key missing")
        val decoder = Base64.getDecoder()
        val iv = try {
            decoder.decode(parts[1])
        } catch (_: IllegalArgumentException) {
            throw GeneralSecurityException("Bad IV")
        }
        val data = try {
            decoder.decode(parts[2])
        } catch (_: IllegalArgumentException) {
            throw GeneralSecurityException("Bad data")
        }
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
        return cipher.doFinal(data)
    }

    override fun deleteKey() {
        try {
            if (keyStore.containsAlias(alias)) keyStore.deleteEntry(alias)
        } catch (_: GeneralSecurityException) {
            // Nothing else we can do; the ciphertext is deleted separately.
        }
    }

    companion object {
        const val DEFAULT_ALIAS = "myprivatestore_pat_key_v1"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val GCM_TAG_BITS = 128
        private const val VERSION = "v1"
    }
}
