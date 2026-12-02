package cn.ellerotta.ktproto.samples

import cn.ellerotta.ktproto.api.types.EncryptedFile
import cn.ellerotta.ktproto.api.types.InputUser
import cn.ellerotta.ktproto.client.UpdatesManager
import cn.ellerotta.ktproto.client.secret.InMemorySecretChatStorage
import cn.ellerotta.ktproto.client.secret.SecretChatEvent
import cn.ellerotta.ktproto.client.secret.SecretChatState
import cn.ellerotta.ktproto.secret.types.DecryptedMessage
import cn.ellerotta.ktproto.secret.types.DecryptedMessageMediaDocument
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.io.TempDir
import java.io.File
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs

class SecretChatsTest {
    @TempDir
    lateinit var directory: File

    @Test
    fun chatsBothWaysWithTextAndFiles() = onCluster(timeoutMillis = 120_000) { cluster ->
        loggedIn(cluster) { client ->
            val messages = Channel<SecretChatEvent.NewMessage>(Channel.UNLIMITED)
            val messenger = SecretMessenger(client, InMemorySecretChatStorage(), this) { messages.send(it) }
            val updates = UpdatesManager(client, gapTimeoutMillis = 200)
            messenger.start(updates)
            updates.state.first { it != null }
            val peer = cluster.secretChats.peer(9_000)

            // this side asks, the other one accepts
            peer.autoAccept = true
            val chat = messenger.open(InputUser(9_000, 0))
            assertEquals(SecretChatState.Ready, chat.state)
            messenger.sendText(chat, "hello")
            assertEquals("hello", peer.next().text)

            // the other side asks, the handler accepts
            val incoming = peer.requestChat(USER_ID)
            peer.awaitReady(incoming)
            messenger.chats.chats.first { list -> list.any { it.id == incoming && it.state == SecretChatState.Ready } }
            peer.sendText(incoming, "hi there")
            assertEquals("hi there", messages.receive().message.message)

            // files both ways
            val bytes = Random(7).nextBytes(70_001)
            peer.sendFile(incoming, bytes, { key, iv, size -> DecryptedMessageMediaDocument(ByteArray(0), 0, 0, "image/png", size, key, iv, emptyList(), "") })
            assertContentEquals(bytes, messenger.receivedFile(messages.receive()))
            val document = File(directory, "notes.txt").apply { writeBytes(Random(8).nextBytes(40_000)) }
            messenger.sendDocument(chat, document, "text/plain")
            val got = peer.next { it.text == "" }
            val media = assertIs<DecryptedMessageMediaDocument>(assertIs<DecryptedMessage>(got.message).media)
            assertEquals("notes.txt", media.caption)
            assertContentEquals(document.readBytes(), peer.downloadFile(got.file as EncryptedFile, media.key, media.iv, media.size))

            messenger.end(chat)
            withTimeout(10_000) { while (!peer.isDiscarded(chat.id)) delay(10) }
            assertEquals(null, messenger.chats.chat(chat.id))
            messenger.close()
            updates.close()
        }
    }
}
