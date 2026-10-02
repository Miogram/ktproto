package cn.ellerotta.ktproto.client

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest
import java.io.File
import java.nio.file.Files
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** a software key stands in for the android keystore key */
class EncryptedSessionStorageTest {
    private val dir: File = Files.createTempDirectory("ktproto").toFile()
    private val file = File(dir, "default.session")
    private val key = newKey()
    private val authKey = ByteArray(256) { (it * 31 + 7).toByte() }
    private val session = StoredSession(homeDcId = 2, testMode = false, authKeys = mapOf(2 to authKey), authorizedDcs = setOf(2), userId = 42)

    private fun newKey(): SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()

    @AfterTest
    fun cleanUp() {
        dir.deleteRecursively()
    }

    @Test
    fun roundTripWithoutPlaintextOnDisk() = runTest {
        val storage = EncryptedSessionStorage(file) { key }
        assertNull(storage.load())
        storage.save(session)
        val bytes = file.readBytes()
        assertEquals("KTPE", bytes.copyOf(4).decodeToString())
        assertFalse(bytes.containsSlice(authKey.copyOf(32)), "auth key must not be stored in the clear")
        assertEquals(session, storage.load())
        // a fresh iv every time
        storage.save(session)
        assertFalse(bytes.contentEquals(file.readBytes()))
        storage.clear()
        assertNull(storage.load())
    }

    @Test
    fun tamperingWrongKeyAndRenamingLoadAsNoSession() = runTest {
        EncryptedSessionStorage(file) { key }.save(session)
        val good = file.readBytes()

        file.writeBytes(good.copyOf().also { it[it.size - 20] = (it[it.size - 20].toInt() xor 1).toByte() })
        assertNull(EncryptedSessionStorage(file) { key }.load())

        file.writeBytes(good)
        assertNull(EncryptedSessionStorage(file) { newKey() }.load())

        val other = File(dir, "other.session")
        other.writeBytes(good)
        assertNull(EncryptedSessionStorage(other) { key }.load(), "the file name is authenticated")

        file.writeBytes(good.copyOf(20))
        assertNull(EncryptedSessionStorage(file) { key }.load())
    }

    @Test
    fun plaintextSessionIsMigrated() = runTest {
        FileSessionStorage(file).save(session)
        val storage = EncryptedSessionStorage(file) { key }
        assertEquals(session, storage.load())
        assertEquals("KTPE", file.readBytes().copyOf(4).decodeToString())
        assertEquals(session, storage.load())
        assertNull(FileSessionStorage(file).load(), "the old reader cannot parse the encrypted file")
    }

    @Test
    fun concurrentSavesLeaveAValidFile() = runTest {
        val storage = EncryptedSessionStorage(file) { key }
        val sessions = (1..20).map { session.copy(userId = it.toLong()) }
        sessions.map { async { storage.save(it) } }.awaitAll()
        val loaded = storage.load()
        assertTrue(loaded in sessions)
    }

    private fun ByteArray.containsSlice(slice: ByteArray): Boolean =
        (0..size - slice.size).any { start -> slice.indices.all { this[start + it] == slice[it] } }
}
