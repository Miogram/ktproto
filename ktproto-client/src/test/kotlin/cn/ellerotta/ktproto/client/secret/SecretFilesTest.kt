package cn.ellerotta.ktproto.client.secret

import cn.ellerotta.ktproto.api.types.EncryptedFile
import cn.ellerotta.ktproto.api.types.InputEncryptedFile
import cn.ellerotta.ktproto.client.UPLOAD_PART_SIZE
import cn.ellerotta.ktproto.client.UploadSource
import cn.ellerotta.ktproto.crypto.AesIge
import cn.ellerotta.ktproto.crypto.SecurityCheckException
import cn.ellerotta.ktproto.secret.types.DecryptedMessageMediaDocument
import cn.ellerotta.ktproto.secret.types.DecryptedMessageMediaPhoto
import cn.ellerotta.ktproto.secret.types.DocumentAttributeFilename
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** files of secret chats: encrypted upload, relay, download and decryption with the message's key */
class SecretFilesTest {
    private fun document(name: String) = { key: SecretFileKey ->
        DecryptedMessageMediaDocument(ByteArray(0), 0, 0, "application/octet-stream", key.size, key.key, key.iv, listOf(DocumentAttributeFilename(name)), "a caption")
    }

    @Test
    fun aFileGoesThroughEncryptedAndComesOutWhole() = twoClients { cluster, alice, bob ->
        val id = readyChat(alice, bob)
        val bytes = Random(1).nextBytes(1_300_001)
        var progress = 0L
        val sent = alice.chats.sendFile(id, UploadSource.of(bytes), document("a.bin"), onProgress = { uploaded, _ -> progress = uploaded })
        assertEquals(1_300_016L, progress)
        val stored = assertIs<EncryptedFile>(sent.file)
        assertEquals(1_300_016L, stored.size)
        val onServer = cluster.secretChats.fileBytes(stored.id)!!
        assertFalse(onServer.copyOf(64).contentEquals(bytes.copyOf(64)), "the server holds the file encrypted")

        val received = bob.await<SecretChatEvent.NewMessage>()
        val media = assertIs<DecryptedMessageMediaDocument>(received.message.media)
        assertEquals("a caption", media.caption)
        val file = assertIs<EncryptedFile>(received.file)
        val key = assertNotNull(media.secretFileKey())
        assertEquals(file.keyFingerprint, key.fingerprint)
        val parts = bob.client.downloadSecretFile(file, key).toList()
        assertContentEquals(bytes, parts.fold(ByteArray(0)) { acc, part -> acc + part.bytes })
        assertEquals(parts.map { it.offset }, parts.map { it.offset }.sorted())
    }

    @Test
    fun aBigFileUsesBigPartsAndAStoredFileCanBeSentAgain() = twoClients { cluster, alice, bob ->
        val id = readyChat(alice, bob)
        val bytes = Random(2).nextBytes(10 * 1024 * 1024 + 4096)
        val sent = alice.chats.sendFile(id, UploadSource.of(bytes), document("big.bin"))
        val first = bob.await<SecretChatEvent.NewMessage>()
        val key = first.message.media!!.secretFileKey()!!
        assertContentEquals(bytes, bob.client.downloadSecretFile(first.file as EncryptedFile, key).toList().fold(ByteArray(0)) { acc, part -> acc + part.bytes })
        // forwarding: the stored file again with the same key, no upload
        val stored = sent.file as EncryptedFile
        alice.chats.sendMedia(id, sent.message.media, InputEncryptedFile(stored.id, stored.accessHash), text = "again")
        val again = bob.await<SecretChatEvent.NewMessage>()
        assertEquals(stored.id, (again.file as EncryptedFile).id)
        assertEquals(1, cluster.secretChats.chatIds().size)
    }

    @Test
    fun aWrongKeyOrSizeIsRefusedBeforeTheDownload() = twoClients { _, alice, bob ->
        val id = readyChat(alice, bob)
        val bytes = Random(3).nextBytes(5000)
        alice.chats.sendFile(id, UploadSource.of(bytes), { key -> DecryptedMessageMediaPhoto(ByteArray(0), 0, 0, 10, 10, key.size.toInt(), key.key, key.iv, "") })
        val received = bob.await<SecretChatEvent.NewMessage>()
        val file = received.file as EncryptedFile
        val key = received.message.media!!.secretFileKey()!!
        assertFailsWith<SecurityCheckException> { bob.client.downloadSecretFile(file, SecretFileKey.random(key.size)).toList() }
        assertFailsWith<SecurityCheckException> { bob.client.downloadSecretFile(file, SecretFileKey(key.key, key.iv, key.size + 100)).toList() }
        assertContentEquals(bytes, bob.client.downloadSecretFile(file, key).toList().single().bytes)
    }

    @Test
    fun partsReadOutOfOrderEncryptLikeTheWholeFile() = runBlocking {
        val bytes = Random(4).nextBytes(3 * UPLOAD_PART_SIZE + 77)
        val key = SecretFileKey.random(bytes.size.toLong())
        val source = EncryptingSource(UploadSource.of(bytes), key)
        assertEquals(bytes.size + 3L, source.size)
        val offsets = listOf(2, 0, 3, 1, 3).map { it.toLong() * UPLOAD_PART_SIZE }
        val parts = offsets.associateWith { source.read(it, minOf(UPLOAD_PART_SIZE.toLong(), source.size - it).toInt()) }
        val whole = (0..3).map { parts.getValue(it.toLong() * UPLOAD_PART_SIZE) }.reduce(ByteArray::plus)
        val plain = AesIge.decrypt(whole, key.key, key.iv)
        assertContentEquals(bytes, plain.copyOf(bytes.size))
        assertTrue(source.read(3L * UPLOAD_PART_SIZE, 80).contentEquals(parts.getValue(3L * UPLOAD_PART_SIZE)))
    }
}
