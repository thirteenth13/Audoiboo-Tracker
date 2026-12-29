package org.audoiboo.tracker

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.GeneralSecurityException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal data class SecretReadResult(
    val value: String,
    val needsMigration: Boolean
)

internal object SecretEnvelopePolicy {
    const val PREFIX = "enc:v1:"
    private val HEX_CHARS = charArrayOf(
        '0', '1', '2', '3', '4', '5', '6', '7',
        '8', '9', 'a', 'b', 'c', 'd', 'e', 'f'
    )

    fun isEncrypted(stored: String?): Boolean = stored?.startsWith(PREFIX) == true

    fun encodeEnvelope(iv: ByteArray, ciphertext: ByteArray): String {
        return "$PREFIX${toHex(iv)}:${toHex(ciphertext)}"
    }

    fun decodeEnvelope(stored: String): Pair<ByteArray, ByteArray>? {
        if (!stored.startsWith(PREFIX)) return null
        val body = stored.removePrefix(PREFIX)
        val sep = body.indexOf(':')
        if (sep <= 0 || sep != body.lastIndexOf(':') || sep == body.lastIndex) return null
        val iv = fromHex(body.substring(0, sep)) ?: return null
        val ciphertext = fromHex(body.substring(sep + 1)) ?: return null
        if (iv.isEmpty() || ciphertext.isEmpty()) return null
        return iv to ciphertext
    }

    fun unwrap(
        stored: String?,
        decrypt: (iv: ByteArray, ciphertext: ByteArray) -> String?
    ): SecretReadResult {
        if (stored.isNullOrEmpty()) return SecretReadResult("", needsMigration = false)
        if (!isEncrypted(stored)) return SecretReadResult(stored, needsMigration = true)
        val (iv, ciphertext) = decodeEnvelope(stored) ?: return SecretReadResult("", needsMigration = false)
        val decrypted = decrypt(iv, ciphertext) ?: return SecretReadResult("", needsMigration = false)
        return SecretReadResult(decrypted, needsMigration = false)
    }

    private fun toHex(bytes: ByteArray): String {
        val out = CharArray(bytes.size * 2)
        for (i in bytes.indices) {
            val v = bytes[i].toInt() and 0xFF
            out[i * 2] = HEX_CHARS[v ushr 4]
            out[i * 2 + 1] = HEX_CHARS[v and 0x0F]
        }
        return String(out)
    }

    private fun fromHex(hex: String): ByteArray? {
        if (hex.isEmpty() || hex.length % 2 != 0) return null
        val out = ByteArray(hex.length / 2)
        for (i in out.indices) {
            val hi = hexNibble(hex[i * 2])
            val lo = hexNibble(hex[i * 2 + 1])
            if (hi < 0 || lo < 0) return null
            out[i] = ((hi shl 4) or lo).toByte()
        }
        return out
    }

    private fun hexNibble(c: Char): Int = when (c) {
        in '0'..'9' -> c - '0'
        in 'a'..'f' -> c - 'a' + 10
        in 'A'..'F' -> c - 'A' + 10
        else -> -1
    }
}

internal object SecretCipher {
    private const val ANDROID_KEYSTORE = "AndroidKeyStore"
    private const val KEY_ALIAS = "audoiboo_secret_aes_v1"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val KEY_SIZE_BITS = 256
    private const val GCM_TAG_LENGTH_BITS = 128

    private val keyLock = Any()

    fun encrypt(plain: String): String {
        if (plain.isEmpty()) return ""
        return encryptWithRecovery(
            plain = plain,
            loadOrCreateKey = ::getOrCreateKey,
            recreateKey = ::recreateKey,
            encryptWithKey = ::encryptWithKey
        )
    }

    internal fun <K> encryptWithRecovery(
        plain: String,
        loadOrCreateKey: () -> K,
        recreateKey: () -> K,
        encryptWithKey: (plain: String, key: K) -> String
    ): String {
        if (plain.isEmpty()) return ""
        return try {
            encryptWithKey(plain, loadOrCreateKey())
        } catch (_: GeneralSecurityException) {
            encryptWithKey(plain, recreateKey())
        }
    }

    fun decryptWithMigrationFlag(stored: String?): SecretReadResult {
        return SecretEnvelopePolicy.unwrap(stored) { iv, ciphertext ->
            try {
                val key = getExistingKey() ?: return@unwrap null
                val cipher = Cipher.getInstance(TRANSFORMATION)
                cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_LENGTH_BITS, iv))
                String(cipher.doFinal(ciphertext), Charsets.UTF_8)
            } catch (_: GeneralSecurityException) {
                null
            } catch (_: Throwable) {
                null
            }
        }
    }

    private fun encryptWithKey(plain: String, key: SecretKey): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key)
        val ciphertext = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        return SecretEnvelopePolicy.encodeEnvelope(cipher.iv, ciphertext)
    }

    private fun getExistingKey(): SecretKey? {
        synchronized(keyLock) {
            val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            return keyStore.getKey(KEY_ALIAS, null) as? SecretKey
        }
    }

    private fun getOrCreateKey(): SecretKey {
        synchronized(keyLock) {
            val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            val existing = try {
                keyStore.getKey(KEY_ALIAS, null) as? SecretKey
            } catch (_: GeneralSecurityException) {
                runCatching { keyStore.deleteEntry(KEY_ALIAS) }
                null
            }
            if (existing != null) return existing
            if (runCatching { keyStore.containsAlias(KEY_ALIAS) }.getOrDefault(false)) {
                runCatching { keyStore.deleteEntry(KEY_ALIAS) }
            }
            return generateKey()
        }
    }

    private fun recreateKey(): SecretKey {
        synchronized(keyLock) {
            val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            runCatching { keyStore.deleteEntry(KEY_ALIAS) }
            return generateKey()
        }
    }

    private fun generateKey(): SecretKey {
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(KEY_SIZE_BITS)
            .setRandomizedEncryptionRequired(true)
            .build()
        generator.init(spec)
        return generator.generateKey()
    }
}
