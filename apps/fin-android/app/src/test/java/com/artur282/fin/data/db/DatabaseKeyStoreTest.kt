package com.artur282.fin.data.db

import java.security.SecureRandom
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * S2/S3: the database passphrase is a random 32-byte key persisted only as
 * lowercase hex, reused on later opens, and every failure is typed.
 */
class DatabaseKeyStoreTest {

    @Test
    fun generates32RandomBytesAsLowercase64CharacterHex() {
        val storage = MemoryStorage()
        val requested = mutableListOf<Int>()
        val random = object : SecureRandom() {
            override fun nextBytes(bytes: ByteArray) {
                requested += bytes.size
                for (i in bytes.indices) bytes[i] = i.toByte()
            }
        }

        val key = DatabaseKeyStore(storage, random).getOrCreate()

        assertEquals(listOf(32), requested)
        assertEquals(64, key.length)
        assertTrue(Regex("[0-9a-f]{64}").matches(key))
        assertEquals(
            "000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f",
            key,
        )
        assertEquals(key, storage.value)
        assertEquals(1, storage.writeCount)
    }

    @Test
    fun persistsTheGeneratedKeyAndReusesItOnLaterCalls() {
        val storage = MemoryStorage()
        val store = DatabaseKeyStore(storage, fixedRandom())

        val first = store.getOrCreate()
        val second = store.getOrCreate()
        val third = DatabaseKeyStore(storage, fixedRandom()).existing()

        assertEquals(first, second)
        assertEquals(first, third)
        assertEquals(1, storage.writeCount)
    }

    @Test
    fun returnsAStoredValidKeyWithoutWriting() {
        val stored = "ab".repeat(32)
        val storage = MemoryStorage(stored)
        val store = DatabaseKeyStore(storage, fixedRandom())

        assertEquals(stored, store.existing())
        assertEquals(stored, store.getOrCreate())
        assertEquals(0, storage.writeCount)
    }

    @Test
    fun doesNotCreateAKeyWhenOnlyTheExistingOneIsRequested() {
        val storage = MemoryStorage()
        val store = DatabaseKeyStore(storage, fixedRandom())

        assertNull(store.existing())
        assertEquals(0, storage.writeCount)
        assertNull(storage.value)
    }

    @Test
    fun rejectsAMalformedStoredKeyWithoutOverwritingIt() {
        val storage = MemoryStorage("not-hex")
        val store = DatabaseKeyStore(storage, fixedRandom())

        assertThrows(DatabaseKeyException.Malformed::class.java) { store.existing() }
        assertThrows(DatabaseKeyException.Malformed::class.java) { store.getOrCreate() }
        assertEquals("not-hex", storage.value)
        assertEquals(0, storage.writeCount)
    }

    @Test
    fun failsTypedWhenTheStorageCannotPersist() {
        val storage = MemoryStorage(failWrite = true)
        val store = DatabaseKeyStore(storage, fixedRandom())

        assertThrows(DatabaseKeyException.NotPersisted::class.java) { store.getOrCreate() }
        assertNull(storage.value)
    }

    @Test
    fun failsTypedWhenTheStorageIsUnavailable() {
        val storage = MemoryStorage(throwOnRead = IllegalStateException("keystore unavailable"))
        val store = DatabaseKeyStore(storage, fixedRandom())

        val error = assertThrows(DatabaseKeyException.Unavailable::class.java) { store.getOrCreate() }
        assertTrue(error.cause is IllegalStateException)
    }

    @Test
    fun failsTypedWhenTheStorageWriteThrows() {
        val storage = MemoryStorage(throwOnWrite = IllegalStateException("keystore invalidated"))
        val store = DatabaseKeyStore(storage, fixedRandom())

        val error = assertThrows(DatabaseKeyException.Unavailable::class.java) { store.getOrCreate() }
        assertTrue(error.cause is IllegalStateException)
    }

    @Test
    fun concurrentGetOrCreateWritesOnlyOneKey() {
        val storage = MemoryStorage(writeDelayMs = 25)
        val store = DatabaseKeyStore(storage, fixedRandom())
        val start = CountDownLatch(1)
        val results = List(4) { AtomicReference<String?>() }
        val threads = results.map { slot ->
            Thread {
                start.await()
                slot.set(store.getOrCreate())
            }.also { it.start() }
        }

        start.countDown()
        threads.forEach { it.join(TimeUnit.SECONDS.toMillis(5)) }

        val keys = results.map { it.get() }
        assertTrue(keys.all { it != null })
        assertEquals(1, keys.toSet().size)
        assertEquals(1, storage.writeCount)
    }

    private fun fixedRandom(): SecureRandom = object : SecureRandom() {
        override fun nextBytes(bytes: ByteArray) {
            for (i in bytes.indices) bytes[i] = (i + 1).toByte()
        }
    }

    private class MemoryStorage(
        var value: String? = null,
        private val failWrite: Boolean = false,
        private val throwOnRead: RuntimeException? = null,
        private val throwOnWrite: RuntimeException? = null,
        private val writeDelayMs: Long = 0,
    ) : DatabaseKeyStorage {
        var writeCount = 0
            private set

        override fun read(): String? {
            throwOnRead?.let { throw it }
            return value
        }

        override fun write(hexKey: String): Boolean {
            throwOnWrite?.let { throw it }
            if (writeDelayMs > 0) Thread.sleep(writeDelayMs)
            if (failWrite) return false
            value = hexKey
            writeCount++
            return true
        }
    }
}
