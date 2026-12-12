package com.artur282.fin.data.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** Parsing and verification of the release SHA256SUMS document. */
class Sha256SumsTest {

    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private val hashA = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
    private val hashB = "9f86d081884c7d659a2feaa0c55ad015a3bf4f1b2b0b822cd15d6c15b0f00a08"

    @Test
    fun readsBothChecksumFormatsAndPlainOrPathedFileNames() {
        val sums = "$hashA  fin-android-0.2.0.apk\n$hashB *fin-android-0.2.0.apk.sha256\n"

        assertEquals(hashA, parseSha256Sums(sums, "fin-android-0.2.0.apk"))
        assertEquals(hashB, parseSha256Sums(sums, "fin-android-0.2.0.apk.sha256"))

        val pathed = "$hashA  ./dist/fin-android-0.2.0.apk\n"
        assertEquals(hashA, parseSha256Sums(pathed, "fin-android-0.2.0.apk"))
    }

    @Test
    fun normalisesHexCaseAndSkipsCommentsAndBlankLines() {
        val sums = """
            # generated checksums
            ${hashA.uppercase()}  fin-android-0.2.0.apk

        """.trimIndent()

        assertEquals(hashA, parseSha256Sums(sums, "fin-android-0.2.0.apk"))
    }

    @Test
    fun returnsNullWhenTheFileIsAbsentOrTheHashIsInvalid() {
        val sums = "$hashB  other.apk\n"
        assertNull(parseSha256Sums(sums, "fin-android-0.2.0.apk"))
        assertNull(parseSha256Sums("", "fin-android-0.2.0.apk"))
        assertNull(parseSha256Sums("not-a-hash  fin-android-0.2.0.apk\n", "fin-android-0.2.0.apk"))
        assertNull(parseSha256Sums("abc123  fin-android-0.2.0.apk\n", "fin-android-0.2.0.apk"))
    }

    @Test
    fun hashesAByteArrayWithTheKnownDigest() {
        assertEquals(hashA, sha256Hex("abc".toByteArray()))
    }

    @Test
    fun verifiesADownloadedFileAndRejectsAWrongDigest() {
        val file: File = temporaryFolder.newFile("fin-android-0.2.0.apk")
        file.writeBytes("abc".toByteArray())

        assertEquals(hashA, sha256Hex(file))
        verifySha256(file, hashA)
        verifySha256(file, hashA.uppercase())

        val failure = runCatching { verifySha256(file, hashB) }.exceptionOrNull()
        assertTrue(failure is UpdateException)
        assertTrue(failure!!.message!!.contains("checksum mismatch"))
    }
}