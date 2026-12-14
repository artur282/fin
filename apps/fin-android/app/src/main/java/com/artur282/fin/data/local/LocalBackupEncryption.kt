package com.artur282.fin.data.local

import java.security.GeneralSecurityException
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.BadPaddingException
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * The portable v2 encrypted backup envelope (S1, ADR 0008), shared by Android
 * and desktop.
 *
 * The envelope is a JSON object carrying `kind`, `schema_version` 2, the
 * encryption header and a standard-base64 ciphertext. The key is
 * PBKDF2-HMAC-SHA256 (UTF-8 passphrase, 16-byte salt, 600000 iterations,
 * 256 bits), the cipher is AES-256-GCM with a 12-byte nonce and [AAD] as
 * additional authenticated data. The plaintext is the existing v1 backup
 * document, so restoring an encrypted backup runs the same validator.
 */
object LocalBackupEncryption {

    const val ENVELOPE_SCHEMA_VERSION = 2
    const val ALG = "AES-256-GCM"
    const val KDF = "PBKDF2-HMAC-SHA256"
    const val ITERATIONS = 600_000
    const val SALT_BYTES = 16
    const val NONCE_BYTES = 12
    const val KEY_BITS = 256
    const val TAG_BITS = 128
    const val AAD = "fin-local-backup:v2"

    const val WRONG_PASSPHRASE =
        "The passphrase is wrong or the backup file is corrupted"

    private const val JCA_KDF = "PBKDF2WithHmacSHA256"
    private const val JCA_CIPHER = "AES/GCM/NoPadding"

    /** A passphrase is present only when the field is not empty. */
    fun isPassphrasePresent(passphrase: String?): Boolean = !passphrase.isNullOrEmpty()

    /** AES-GCM authentication failed: wrong passphrase or tampered ciphertext. */
    class WrongPassphrase : Exception(WRONG_PASSPHRASE)

    /** Produces the UTF-8 JSON v2 envelope for the v1 document bytes. */
    fun encrypt(
        plaintext: ByteArray,
        passphrase: String,
        random: SecureRandom = SecureRandom(),
    ): ByteArray {
        val salt = ByteArray(SALT_BYTES).also(random::nextBytes)
        val nonce = ByteArray(NONCE_BYTES).also(random::nextBytes)
        val key = deriveKey(passphrase, salt)
        val cipher = Cipher.getInstance(JCA_CIPHER)
        cipher.init(
            Cipher.ENCRYPT_MODE,
            SecretKeySpec(key, "AES"),
            GCMParameterSpec(TAG_BITS, nonce),
        )
        cipher.updateAAD(AAD.toByteArray(Charsets.UTF_8))
        val ciphertext = cipher.doFinal(plaintext)
        val document = buildJsonObject {
            put("kind", LocalBackupFormat.KIND)
            put("schema_version", ENVELOPE_SCHEMA_VERSION)
            put(
                "encryption",
                buildJsonObject {
                    put("alg", ALG)
                    put("kdf", KDF)
                    put("iterations", ITERATIONS)
                    put("salt", encodeBase64(salt))
                    put("nonce", encodeBase64(nonce))
                },
            )
            put("ciphertext", encodeBase64(ciphertext))
        }
        return document.toString().toByteArray(Charsets.UTF_8)
    }

    /**
     * Decrypts an already validated envelope. Authentication failures (a wrong
     * passphrase or a tampered ciphertext) throw [WrongPassphrase].
     */
    @Throws(GeneralSecurityException::class)
    fun decrypt(
        salt: ByteArray,
        nonce: ByteArray,
        ciphertext: ByteArray,
        passphrase: String,
    ): ByteArray {
        val key = deriveKey(passphrase, salt)
        val cipher = Cipher.getInstance(JCA_CIPHER)
        cipher.init(
            Cipher.DECRYPT_MODE,
            SecretKeySpec(key, "AES"),
            GCMParameterSpec(TAG_BITS, nonce),
        )
        cipher.updateAAD(AAD.toByteArray(Charsets.UTF_8))
        return try {
            cipher.doFinal(ciphertext)
        } catch (e: BadPaddingException) {
            throw WrongPassphrase()
        }
    }

    /** Standard base64 with padding; null when [value] is not valid base64. */
    fun decodeBase64(value: String): ByteArray? = try {
        Base64.getDecoder().decode(value)
    } catch (e: IllegalArgumentException) {
        null
    }

    private fun encodeBase64(bytes: ByteArray): String =
        Base64.getEncoder().encodeToString(bytes)

    private fun deriveKey(passphrase: String, salt: ByteArray): ByteArray {
        val spec = PBEKeySpec(passphrase.toCharArray(), salt, ITERATIONS, KEY_BITS)
        return try {
            SecretKeyFactory.getInstance(JCA_KDF).generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }
}
