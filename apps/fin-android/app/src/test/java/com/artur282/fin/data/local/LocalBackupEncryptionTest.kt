package com.artur282.fin.data.local

import java.security.SecureRandom
import java.util.Base64
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

/** S1: the portable v2 envelope matches the shared desktop/Android contract. */
class LocalBackupEncryptionTest {

    @Test
    fun aFixedSaltAndNonceMatchThePortableVector() {
        val envelope = LocalBackupEncryption.encrypt(
            plaintext = "hello fin backup".toByteArray(Charsets.UTF_8),
            passphrase = "correct horse battery staple",
            random = fixedRandom(listOf(SALT, NONCE)),
        )

        assertEquals(EXPECTED_ENVELOPE, envelope.toString(Charsets.UTF_8))
    }

    @Test
    fun decryptReadsThePortableVectorBack() {
        val plaintext = LocalBackupEncryption.decrypt(
            salt = SALT,
            nonce = NONCE,
            ciphertext = Base64.getDecoder().decode(EXPECTED_CIPHERTEXT),
            passphrase = "correct horse battery staple",
        )

        assertArrayEquals("hello fin backup".toByteArray(Charsets.UTF_8), plaintext)
    }

    @Test
    fun aNonAsciiPassphraseUsesUtf8() {
        val plaintext = LocalBackupEncryption.decrypt(
            salt = SALT,
            nonce = NONCE,
            ciphertext = Base64.getDecoder().decode("5WrV1gR8z9TC3uyDdEufqOZ+f0rpGTii8sRX4l/3O0M="),
            passphrase = "caf\u00e9 \uD83D\uDD12",
        )

        assertArrayEquals("hello fin backup".toByteArray(Charsets.UTF_8), plaintext)
    }

    @Test
    fun encryptionRequestsAFreshSaltAndNonce() {
        val requested = mutableListOf<Int>()
        val random = object : SecureRandom() {
            override fun nextBytes(bytes: ByteArray) {
                requested += bytes.size
                bytes.fill(7)
            }
        }

        LocalBackupEncryption.encrypt("x".toByteArray(), "passphrase", random)

        assertEquals(
            listOf(LocalBackupEncryption.SALT_BYTES, LocalBackupEncryption.NONCE_BYTES),
            requested,
        )
    }

    private fun fixedRandom(chunks: List<ByteArray>): SecureRandom {
        val iterator = chunks.iterator()
        return object : SecureRandom() {
            override fun nextBytes(bytes: ByteArray) {
                val chunk = iterator.next()
                require(chunk.size == bytes.size)
                chunk.copyInto(bytes)
            }
        }
    }

    private companion object {
        val SALT = ByteArray(16) { (0x00 + it).toByte() }
        val NONCE = ByteArray(12) { (0x10 + it).toByte() }
        const val EXPECTED_CIPHERTEXT = "ZHcRqX/fzh6lmvupr5gBimpJNx6GNd4qV+Zb/KkExEI="
        const val EXPECTED_ENVELOPE =
            "{\"kind\":\"fin-local-backup\",\"schema_version\":2," +
                "\"encryption\":{\"alg\":\"AES-256-GCM\"," +
                "\"kdf\":\"PBKDF2-HMAC-SHA256\",\"iterations\":600000," +
                "\"salt\":\"AAECAwQFBgcICQoLDA0ODw==\"," +
                "\"nonce\":\"EBESExQVFhcYGRob\"}," +
                "\"ciphertext\":\"$EXPECTED_CIPHERTEXT\"}"
    }
}
