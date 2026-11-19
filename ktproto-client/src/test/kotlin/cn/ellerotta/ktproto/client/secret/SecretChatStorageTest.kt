package cn.ellerotta.ktproto.client.secret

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
import kotlin.test.assertTrue

/** the stored state of a chat and the storages that keep it; a software key stands in for the android keystore key */
class SecretChatStorageTest {
    private val dir: File = Files.createTempDirectory("ktproto-secret").toFile()
    private val key = newKey()
    private val chatKey = ByteArray(256) { (it * 13 + 5).toByte() }

    private fun newKey(): SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()

    @AfterTest
    fun cleanUp() {
        dir.deleteRecursively()
    }

    private fun record() = SecretChatRecord(
        id = 77, accessHash = 5, peerUserId = 9, creator = true, state = SecretChatState.Ready, date = 100,
        g = 3, prime = ByteArray(256) { 1 }, key = chatKey, fingerprint = 42, oldKey = ByteArray(256) { 2 }, oldFingerprint = 43,
        visualization = ByteArray(36) { 3 }, keyUses = 12, keySince = 1000, peerLayer = 144, ttl = 30, outSeq = 4, inSeq = 3,
        peerInSeq = 2, resendFrom = 1,
    ).apply {
        outgoing += Outgoing(3, 11, byteArrayOf(1, 2, 3, 4), service = false, silent = true, file = byteArrayOf(5, 6, 7, 8), sent = false)
        held += Held(5, 12, 200, byteArrayOf(9, 9, 9, 9), ByteArray(0))
        rekey = Rekey(99, Rekey.REQUESTED, ByteArray(256) { 4 }, ByteArray(0), 0)
    }

    @Test
    fun theRecordRoundTrips() {
        val bytes = record().encode()
        val decoded = SecretChatRecord.decode(bytes)
        assertContentEquals(bytes, decoded.encode())
        assertEquals(record().toChat(), decoded.toChat())
        assertEquals(1, decoded.outgoing.size)
        assertEquals(99, decoded.rekey!!.exchangeId)
    }

    @Test
    fun olderRecordsStillRead() {
        val record = record().apply {
            outgoing.clear()
            outgoing += Outgoing(3, 11, byteArrayOf(1, 2, 3, 4), service = true, silent = false, file = ByteArray(0), sent = true, reply = true)
            discardPending = true
            early += Early(300, byteArrayOf(7, 7, 7, 7), ByteArray(0))
        }
        val current = SecretChatRecord.decode(record.encode())
        assertTrue(current.outgoing.single().reply && current.discardPending)
        assertEquals(300, current.early.single().date)
        for (version in 1 until SecretChatRecord.VERSION) {
            val decoded = SecretChatRecord.decode(record.encode(version))
            assertEquals(record.toChat(), decoded.toChat())
            assertEquals(99, decoded.rekey!!.exchangeId)
            assertEquals(1, decoded.held.size)
            assertTrue(decoded.outgoing.single().let { it.sent && it.seq == 3 && it.reply == (version >= 2) }, "version $version")
            assertEquals(version >= 3, decoded.discardPending, "version $version")
            assertEquals(if (version >= 4) 1 else 0, decoded.early.size, "version $version")
        }
    }

    @Test
    fun wipingForgetsKeysAndMessages() {
        val record = record()
        val key = record.key
        record.wipe()
        assertTrue(key.all { it == 0.toByte() })
        assertEquals(0, record.key.size)
        assertTrue(record.outgoing.isEmpty() && record.held.isEmpty() && record.rekey == null)
    }

    @Test
    fun fileStorageKeepsOneFilePerChat() = runTest {
        val storage = FileSecretChatStorage(dir)
        storage.save(1, byteArrayOf(1, 2, 3, 4))
        storage.save(2, byteArrayOf(5, 6, 7, 8))
        File(dir, "notes.txt").writeText("not a chat")
        assertEquals(setOf(1, 2), storage.load().keys)
        storage.delete(1)
        assertEquals(setOf(2), FileSecretChatStorage(dir).load().keys)
        storage.clear()
        assertTrue(storage.load().isEmpty())
    }

    @Test
    fun encryptedStorageKeepsNoKeyInTheClear() = runTest {
        val storage = EncryptedSecretChatStorage(dir) { key }
        val state = record().encode()
        storage.save(77, state)
        val bytes = File(dir, "77.chat").readBytes()
        assertEquals("KTPE", bytes.copyOf(4).decodeToString())
        assertFalse(bytes.containsSlice(chatKey.copyOf(32)), "the chat key must not be stored in the clear")
        assertContentEquals(state, EncryptedSecretChatStorage(dir) { key }.load().getValue(77))
    }

    @Test
    fun aTamperedRenamedOrForeignFileIsSkipped() = runTest {
        EncryptedSecretChatStorage(dir) { key }.save(77, record().encode())
        EncryptedSecretChatStorage(dir) { key }.save(78, record().encode())
        val good = File(dir, "77.chat").readBytes()
        File(dir, "79.chat").writeBytes(good)
        File(dir, "78.chat").writeBytes(good.copyOf().also { it[it.size - 3] = (it[it.size - 3].toInt() xor 1).toByte() })
        // only 77 opens: 78 is tampered and 79 carries the name of another chat
        assertEquals(setOf(77), EncryptedSecretChatStorage(dir) { key }.load().keys)
        assertTrue(EncryptedSecretChatStorage(dir) { newKey() }.load().isEmpty())
    }

    @Test
    fun aKeyStoreThatFailsNowLeavesNoChatOut() = runTest {
        EncryptedSecretChatStorage(dir) { key }.save(77, record().encode())
        val good = File(dir, "77.chat").readBytes()
        // before, the chat was skipped: the client went on without it and dropped its messages
        assertFailsWith<KeyStoreException> { EncryptedSecretChatStorage(dir) { throw KeyStoreException("keystore busy") }.load() }
        assertContentEquals(good, File(dir, "77.chat").readBytes())
        assertEquals(setOf(77), EncryptedSecretChatStorage(dir) { key }.load().keys, "the next try opens it")
    }

    private fun ByteArray.containsSlice(slice: ByteArray): Boolean =
        (0..size - slice.size).any { start -> slice.indices.all { this[start + it] == slice[it] } }
}
