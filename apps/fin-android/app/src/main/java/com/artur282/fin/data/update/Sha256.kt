package com.artur282.fin.data.update

import java.io.File
import java.security.MessageDigest

private val hexDigits = "0123456789abcdef".toCharArray()

fun isSha256Hex(value: String): Boolean =
    value.length == 64 && value.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }

/**
 * Reads the expected lowercase digest of [fileName] from a SHA256SUMS document.
 * Both the `hash  file` and `hash *file` formats are accepted, with optional
 * directory prefixes. Returns null when the file is not listed.
 */
fun parseSha256Sums(document: String, fileName: String): String? {
    val wanted = baseName(fileName)
    for (line in document.lineSequence()) {
        val trimmed = line.trim()
        if (trimmed.isEmpty() || trimmed.startsWith("#")) continue
        val separator = trimmed.indexOfFirst { it.isWhitespace() }
        if (separator <= 0) continue
        val hash = trimmed.substring(0, separator)
        if (!isSha256Hex(hash)) continue
        val listed = trimmed.substring(separator).trimStart().removePrefix("*").trim()
        if (baseName(listed) == wanted) return hash.lowercase()
    }
    return null
}

private fun baseName(value: String): String = value.substringAfterLast('/')

fun sha256Hex(bytes: ByteArray): String {
    val digest = MessageDigest.getInstance("SHA-256")
    digest.update(bytes)
    return digest.digest().toHex()
}

fun sha256Hex(file: File): String {
    val digest = MessageDigest.getInstance("SHA-256")
    file.inputStream().use { input ->
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val read = input.read(buffer)
            if (read == -1) break
            digest.update(buffer, 0, read)
        }
    }
    return digest.digest().toHex()
}

/** Throws [UpdateException] when the file does not match the expected digest. */
fun verifySha256(file: File, expected: String) {
    val expectedHash = expected.trim()
    val actual = sha256Hex(file)
    if (!actual.equals(expectedHash, ignoreCase = true)) {
        throw UpdateException(
            "checksum mismatch for ${file.name}: expected $expectedHash, got $actual",
        )
    }
}

private fun ByteArray.toHex(): String {
    val chars = CharArray(size * 2)
    forEachIndexed { index, byte ->
        val value = byte.toInt() and 0xFF
        chars[index * 2] = hexDigits[value ushr 4]
        chars[index * 2 + 1] = hexDigits[value and 0x0F]
    }
    return String(chars)
}
