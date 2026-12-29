package org.audoiboo.tracker

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SecretEnvelopePolicyTest {
    @Test fun detectsEncryptedPrefixOnly() {
        assertTrue(SecretEnvelopePolicy.isEncrypted("enc:v1:abc:def"))
        assertFalse(SecretEnvelopePolicy.isEncrypted("plain-secret"))
        assertFalse(SecretEnvelopePolicy.isEncrypted(""))
        assertFalse(SecretEnvelopePolicy.isEncrypted(null))
    }

    @Test fun roundTripsIvAndCiphertextEnvelope() {
        val iv = byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12)
        val cipher = byteArrayOf(21, 22, 23, 24, 25)
        val encoded = SecretEnvelopePolicy.encodeEnvelope(iv, cipher)
        assertTrue(encoded.startsWith(SecretEnvelopePolicy.PREFIX))
        val decoded = SecretEnvelopePolicy.decodeEnvelope(encoded)!!
        assertArrayEquals(iv, decoded.first)
        assertArrayEquals(cipher, decoded.second)
    }

    @Test fun flagsLegacyPlaintextForMigrationAndLeavesBlankAlone() {
        val legacy = SecretEnvelopePolicy.unwrap("my-pass") { _, _ -> error("must not decrypt plaintext") }
        assertEquals(SecretReadResult("my-pass", needsMigration = true), legacy)

        val empty = SecretEnvelopePolicy.unwrap("") { _, _ -> error("must not decrypt empty") }
        assertEquals(SecretReadResult("", needsMigration = false), empty)
    }

    @Test fun returnsEmptyStringWhenEncryptedPayloadIsCorruptedOrUnreadable() {
        val corrupted = SecretEnvelopePolicy.unwrap("enc:v1:not-valid") { _, _ -> "unused" }
        assertEquals(SecretReadResult("", needsMigration = false), corrupted)

        val encoded = SecretEnvelopePolicy.encodeEnvelope(ByteArray(12) { 1 }, ByteArray(16) { 2 })
        val keystoreLost = SecretEnvelopePolicy.unwrap(encoded) { _, _ -> null }
        assertEquals(SecretReadResult("", needsMigration = false), keystoreLost)
        assertNull(SecretEnvelopePolicy.decodeEnvelope("enc:v1:only-one-part"))
    }

    @Test fun unwrapsValidEncryptedEnvelopeWithoutMigrationFlag() {
        val iv = byteArrayOf(0x00, 0x7f, (-128).toByte(), (-1).toByte())
        val cipher = byteArrayOf(0x0a, 0xbc.toByte(), 0xde.toByte(), 0xf0.toByte())
        val encoded = SecretEnvelopePolicy.encodeEnvelope(iv, cipher)
        assertEquals("enc:v1:007f80ff:0abcdef0", encoded)

        var seenIv: ByteArray? = null
        var seenCipher: ByteArray? = null
        val result = SecretEnvelopePolicy.unwrap(encoded) { decodedIv, decodedCipher ->
            seenIv = decodedIv
            seenCipher = decodedCipher
            "decoded-secret"
        }
        assertEquals(SecretReadResult("decoded-secret", needsMigration = false), result)
        assertArrayEquals(iv, seenIv)
        assertArrayEquals(cipher, seenCipher)
    }

    @Test fun rejectsMalformedEnvelopesAndHandlesNullStoredSecret() {
        assertEquals(SecretReadResult("", needsMigration = false), SecretEnvelopePolicy.unwrap(null) { _, _ -> error("must not decrypt null") })
        assertNull(SecretEnvelopePolicy.decodeEnvelope("plain"))
        assertNull(SecretEnvelopePolicy.decodeEnvelope("enc:v1::0102"))
        assertNull(SecretEnvelopePolicy.decodeEnvelope("enc:v1:0102:"))
        assertNull(SecretEnvelopePolicy.decodeEnvelope("enc:v1:0102:0304:0506"))
        assertNull(SecretEnvelopePolicy.decodeEnvelope("enc:v1:abc:0102"))
        assertNull(SecretEnvelopePolicy.decodeEnvelope("enc:v1:zzzz:0102"))
    }

    @Test fun secretCipherReturnsEmptyForBlankAndDegradesSafelyWhenKeystoreUnavailable() {
        assertEquals("", SecretCipher.encrypt(""))
        assertEquals(SecretReadResult("", needsMigration = false), SecretCipher.decryptWithMigrationFlag(null))
        assertEquals(SecretReadResult("", needsMigration = false), SecretCipher.decryptWithMigrationFlag(""))
        assertEquals(SecretReadResult("legacy-pw", needsMigration = true), SecretCipher.decryptWithMigrationFlag("legacy-pw"))

        val encoded = SecretEnvelopePolicy.encodeEnvelope(ByteArray(12) { 3 }, ByteArray(16) { 4 })
        assertEquals(SecretReadResult("", needsMigration = false), SecretCipher.decryptWithMigrationFlag(encoded))
    }
}
