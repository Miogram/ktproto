package cn.ellerotta.ktproto.client

import cn.ellerotta.ktproto.tl.TlWriter
import kotlinx.coroutines.test.runTest
import java.io.File
import java.nio.file.Files
import java.security.KeyStoreException
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull

/** the update state holds the access hashes of the account's channels: encrypted like the peer cache */
class EncryptedUpdateStateStorageTest {
    private val dir: File = Files.createTempDirectory("ktproto").toFile()
    private val file = File(dir, "default.updates")
    private val key = newKey()
    private val accessHash = 0x1234_5678_9abc_def0L
    private val state = UpdateState(pts = 3, qts = 1, date = 2, seq = 4, channels = mapOf(77L to ChannelUpdateState(9, accessHash)))

    private fun newKey(): SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()

    @AfterTest
    fun cleanUp() {
        dir.deleteRecursively()
    }

    @Test
    fun noAccessHashOnDiskAndTamperingLoadsAsNoState() = runTest {
        val storage = EncryptedUpdateStateStorage(file) { key }
        storage.save(state)
        val bytes = file.readBytes()
        assertEquals("KTPE", bytes.copyOf(4).decodeToString())
        val hash = TlWriter().apply { writeLong(accessHash) }.toByteArray()
        assertFalse(bytes.toList().windowed(hash.size).any { it == hash.toList() }, "an access hash in the clear")
        assertEquals(state, EncryptedUpdateStateStorage(file) { key }.load())

        file.writeBytes(bytes.copyOf().also { it[it.size - 3] = (it[it.size - 3].toInt() xor 1).toByte() })
        assertNull(EncryptedUpdateStateStorage(file) { key }.load())
        file.writeBytes(bytes)
        assertNull(EncryptedUpdateStateStorage(file) { newKey() }.load())
        assertNull(EncryptedUpdateStateStorage(File(dir, "other.updates").apply { writeBytes(bytes) }) { key }.load(), "the file name is authenticated")
    }

    @Test
    fun aPlaintextFileIsMigratedOnlyWhenAsked() = runTest {
        FileUpdateStateStorage(file).save(state)
        assertNull(EncryptedUpdateStateStorage(file) { key }.load())
        assertEquals(state, FileUpdateStateStorage(file).load(), "left as it was")

        assertEquals(state, EncryptedUpdateStateStorage(file, migratePlaintext = true) { key }.load())
        assertEquals("KTPE", file.readBytes().copyOf(4).decodeToString())
        assertNull(FileUpdateStateStorage(file).load(), "the old reader cannot parse the encrypted file")
        assertEquals(state, EncryptedUpdateStateStorage(file) { key }.load())

        file.writeBytes(byteArrayOf(1, 2, 3))
        assertNull(EncryptedUpdateStateStorage(file, migratePlaintext = true) { key }.load(), "garbage is no state")
    }

    @Test
    fun aKeyStoreThatFailsNowLeavesTheFileAlone() = runTest {
        EncryptedUpdateStateStorage(file) { key }.save(state)
        val good = file.readBytes()
        // before, this loaded as no state and the manager started over from updates.getState
        assertFailsWith<KeyStoreException> { EncryptedUpdateStateStorage(file) { throw KeyStoreException("keystore busy") }.load() }
        assertContentEquals(good, file.readBytes())
        assertEquals(state, EncryptedUpdateStateStorage(file) { key }.load(), "the next try opens it")
    }
}
