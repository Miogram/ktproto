package cn.ellerotta.ktproto.samples

import cn.ellerotta.ktproto.api.types.EncryptedFile
import cn.ellerotta.ktproto.api.types.TypeInputUser
import cn.ellerotta.ktproto.client.TelegramClient
import cn.ellerotta.ktproto.client.UpdatesManager
import cn.ellerotta.ktproto.client.UploadSource
import cn.ellerotta.ktproto.client.secret.SecretChat
import cn.ellerotta.ktproto.client.secret.SecretChatEvent
import cn.ellerotta.ktproto.client.secret.SecretChatState
import cn.ellerotta.ktproto.client.secret.SecretChatStorage
import cn.ellerotta.ktproto.client.secret.SecretChats
import cn.ellerotta.ktproto.client.secret.downloadSecretFile
import cn.ellerotta.ktproto.client.secret.secretFileKey
import cn.ellerotta.ktproto.secret.types.DecryptedMessageMediaDocument
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.fold
import kotlinx.coroutines.launch
import java.io.ByteArrayOutputStream
import java.io.File

class SecretMessenger(
    private val client: TelegramClient,
    storage: SecretChatStorage,
    private val scope: CoroutineScope,
    private val onMessage: suspend (SecretChatEvent.NewMessage) -> Unit,
) {
    // #region secret-events
    val chats = SecretChats(client, storage) { event ->
        when (event) {
            // someone asked for a chat: accept it outside the handler, which holds the chat's lock
            is SecretChatEvent.ChatChanged ->
                if (event.chat.state == SecretChatState.Requested) scope.launch { accept(event.chat.id) }
            // store the message before returning: it counts as delivered once the handler returns
            is SecretChatEvent.NewMessage -> onMessage(event)
            is SecretChatEvent.ChatDiscarded -> Unit // closed by the other side
            else -> Unit // read receipts, typing, ttl changes, deletions, screenshots
        }
    }
    // #endregion secret-events

    // #region secret-start
    suspend fun start(updates: UpdatesManager) {
        chats.start(updates) // loads the stored chats; before updates.start()
        updates.start()
    }
    // #endregion secret-start

    private suspend fun accept(chatId: Int) {
        chats.accept(chatId)
    }

    // #region secret-request
    suspend fun open(user: TypeInputUser): SecretChat {
        val requested = chats.request(user) // Waiting until the other side accepts
        return chats.chats.first { list -> list.any { it.id == requested.id && it.state == SecretChatState.Ready } }
            .first { it.id == requested.id }
    }
    // #endregion secret-request

    // #region secret-send
    suspend fun sendText(chat: SecretChat, text: String) {
        chats.sendText(chat.id, text)
    }
    // #endregion secret-send

    // #region secret-send-file
    suspend fun sendDocument(chat: SecretChat, file: File, mimeType: String) {
        chats.sendFile(chat.id, UploadSource.of(file), { key ->
            DecryptedMessageMediaDocument(
                thumb = ByteArray(0),
                thumbW = 0,
                thumbH = 0,
                mimeType = mimeType,
                size = key.size,
                key = key.key,
                iv = key.iv,
                attributes = emptyList(),
                caption = file.name,
            )
        })
    }
    // #endregion secret-send-file

    // #region secret-receive-file
    suspend fun receivedFile(event: SecretChatEvent.NewMessage): ByteArray? {
        val file = event.file as? EncryptedFile ?: return null
        val key = event.message.media?.secretFileKey() ?: return null
        return client.downloadSecretFile(file, key)
            .fold(ByteArrayOutputStream()) { out, part -> out.apply { write(part.bytes) } }
            .toByteArray()
    }
    // #endregion secret-receive-file

    // #region secret-close
    suspend fun end(chat: SecretChat) {
        chats.discard(chat.id, deleteHistory = true) // for both sides; the keys are wiped here first
        chats.delete(chat.id) // forget it locally too
    }
    // #endregion secret-close

    fun close() {
        chats.close()
    }
}
