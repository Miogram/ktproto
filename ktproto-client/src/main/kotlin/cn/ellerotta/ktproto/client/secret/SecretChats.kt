package cn.ellerotta.ktproto.client.secret

import cn.ellerotta.ktproto.api.functions.messages.AcceptEncryption
import cn.ellerotta.ktproto.api.functions.messages.DiscardEncryption
import cn.ellerotta.ktproto.api.functions.messages.GetDhConfig
import cn.ellerotta.ktproto.api.functions.messages.ReadEncryptedHistory
import cn.ellerotta.ktproto.api.functions.messages.ReceivedQueue
import cn.ellerotta.ktproto.api.functions.messages.RequestEncryption
import cn.ellerotta.ktproto.api.functions.messages.SendEncrypted
import cn.ellerotta.ktproto.api.functions.messages.SendEncryptedFile
import cn.ellerotta.ktproto.api.functions.messages.SendEncryptedService
import cn.ellerotta.ktproto.api.functions.messages.SetEncryptedTyping
import cn.ellerotta.ktproto.api.types.EncryptedChat
import cn.ellerotta.ktproto.api.types.EncryptedChatDiscarded
import cn.ellerotta.ktproto.api.types.EncryptedChatRequested
import cn.ellerotta.ktproto.api.types.EncryptedChatWaiting
import cn.ellerotta.ktproto.api.types.EncryptedFile
import cn.ellerotta.ktproto.api.types.EncryptedMessage
import cn.ellerotta.ktproto.api.types.EncryptedMessageService
import cn.ellerotta.ktproto.api.types.InputEncryptedChat
import cn.ellerotta.ktproto.api.types.InputEncryptedFile
import cn.ellerotta.ktproto.api.types.TypeEncryptedChat
import cn.ellerotta.ktproto.api.types.TypeEncryptedFile
import cn.ellerotta.ktproto.api.types.TypeEncryptedMessage
import cn.ellerotta.ktproto.api.types.TypeInputEncryptedFile
import cn.ellerotta.ktproto.api.types.TypeInputUser
import cn.ellerotta.ktproto.api.types.TypeUpdate
import cn.ellerotta.ktproto.api.types.UpdateEncryptedChatTyping
import cn.ellerotta.ktproto.api.types.UpdateEncryptedMessagesRead
import cn.ellerotta.ktproto.api.types.UpdateEncryption
import cn.ellerotta.ktproto.api.types.UpdateNewEncryptedMessage
import cn.ellerotta.ktproto.api.types.messages.DhConfig
import cn.ellerotta.ktproto.api.types.messages.DhConfigNotModified
import cn.ellerotta.ktproto.api.types.messages.SentEncryptedFile
import cn.ellerotta.ktproto.api.types.messages.SentEncryptedMessage
import cn.ellerotta.ktproto.api.types.messages.TypeSentEncryptedMessage
import cn.ellerotta.ktproto.client.ClientEvent
import cn.ellerotta.ktproto.client.TelegramClient
import cn.ellerotta.ktproto.client.UpdateEvent
import cn.ellerotta.ktproto.client.UploadSource
import cn.ellerotta.ktproto.client.UpdatesManager
import cn.ellerotta.ktproto.crypto.SecretChatCrypto
import cn.ellerotta.ktproto.crypto.SecretChatDh
import cn.ellerotta.ktproto.crypto.SecureRandomSource
import cn.ellerotta.ktproto.crypto.SecurityCheckException
import cn.ellerotta.ktproto.secret.LAYER
import cn.ellerotta.ktproto.secret.types.DecryptedMessage
import cn.ellerotta.ktproto.secret.types.DecryptedMessage17
import cn.ellerotta.ktproto.secret.types.DecryptedMessage45
import cn.ellerotta.ktproto.secret.types.DecryptedMessage8
import cn.ellerotta.ktproto.secret.types.DecryptedMessageActionAbortKey
import cn.ellerotta.ktproto.secret.types.DecryptedMessageActionAcceptKey
import cn.ellerotta.ktproto.secret.types.DecryptedMessageActionCommitKey
import cn.ellerotta.ktproto.secret.types.DecryptedMessageActionDeleteMessages
import cn.ellerotta.ktproto.secret.types.DecryptedMessageActionFlushHistory
import cn.ellerotta.ktproto.secret.types.DecryptedMessageActionNoop
import cn.ellerotta.ktproto.secret.types.DecryptedMessageActionNotifyLayer
import cn.ellerotta.ktproto.secret.types.DecryptedMessageActionReadMessages
import cn.ellerotta.ktproto.secret.types.DecryptedMessageActionRequestKey
import cn.ellerotta.ktproto.secret.types.DecryptedMessageActionResend
import cn.ellerotta.ktproto.secret.types.DecryptedMessageActionScreenshotMessages
import cn.ellerotta.ktproto.secret.types.DecryptedMessageActionSetMessageTTL
import cn.ellerotta.ktproto.secret.types.DecryptedMessageActionTyping
import cn.ellerotta.ktproto.secret.types.DecryptedMessageLayer
import cn.ellerotta.ktproto.secret.types.DecryptedMessageMediaDocument
import cn.ellerotta.ktproto.secret.types.DecryptedMessageMediaDocument45
import cn.ellerotta.ktproto.secret.types.DecryptedMessageMediaEmpty
import cn.ellerotta.ktproto.secret.types.DecryptedMessageService
import cn.ellerotta.ktproto.secret.types.DecryptedMessageService8
import cn.ellerotta.ktproto.secret.types.MessageEntityBlockquote
import cn.ellerotta.ktproto.secret.types.MessageEntityCustomEmoji
import cn.ellerotta.ktproto.secret.types.MessageEntitySpoiler
import cn.ellerotta.ktproto.secret.types.MessageEntityStrike
import cn.ellerotta.ktproto.secret.types.MessageEntityUnderline
import cn.ellerotta.ktproto.secret.types.TypeDecryptedMessage
import cn.ellerotta.ktproto.secret.types.TypeDecryptedMessageAction
import cn.ellerotta.ktproto.secret.types.TypeDecryptedMessageMedia
import cn.ellerotta.ktproto.secret.types.TypeMessageEntity
import cn.ellerotta.ktproto.session.RpcException
import cn.ellerotta.ktproto.tl.TlDecodeException
import cn.ellerotta.ktproto.tl.decode
import cn.ellerotta.ktproto.tl.toByteArray
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * the secret chats of one account, https://core.telegram.org/api/end-to-end: creating and
 * accepting them with diffie-hellman, mtproto 2.0 encryption of every message, the sequence numbers
 * of https://core.telegram.org/api/end-to-end/seq_no (messages are handled strictly in order,
 * duplicates are dropped, gaps are held back and asked for with `decryptedMessageActionResend`,
 * which is answered from the stored sent messages), and re-keying after 100 messages or a week,
 * https://core.telegram.org/api/end-to-end/pfs. every change is written to [storage] before it is
 * acknowledged to the server
 *
 * updates reach it through [start] with an [UpdatesManager] (pushed ones and those of
 * `updates.getDifference`, whose encrypted messages are acknowledged by the next difference) or
 * through [handle]; pushed `updateNewEncryptedMessage`s are acknowledged with
 * `messages.receivedQueue` once they are stored. a message that fails a check (unknown key, bad
 * msg_key, bad padding, undecodable) is dropped and never reaches [events]; a sequence number of
 * the wrong parity or an impossible `in_seq_no` aborts the chat as the docs require
 *
 * ktproto speaks mtproto 2.0 only, so peers below layer 73 (clients older than 2017) cannot chat
 */
public class SecretChats(
    private val client: TelegramClient,
    private val storage: SecretChatStorage = InMemorySecretChatStorage(),
) {
    private class DhParams(val g: Int, val prime: ByteArray, val version: Int)

    private val lock = Mutex()
    private val random = SecureRandomSource()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    // owned by whoever holds [lock]
    private val records = HashMap<Int, SecretChatRecord>()
    private val published = HashMap<Int, SecretChat>()
    private var dh: DhParams? = null
    private var loaded = false
    // events are queued under the lock and emitted outside it, in order
    private val queue = Channel<SecretChatEvent>(Channel.UNLIMITED)
    private val eventFlow = MutableSharedFlow<SecretChatEvent>(extraBufferCapacity = 1024)
    private val chatsFlow = MutableStateFlow<List<SecretChat>>(emptyList())

    init {
        scope.launch { for (event in queue) eventFlow.emit(event) }
    }

    /** what happens in the chats, in order; collect it before [start] */
    public val events: SharedFlow<SecretChatEvent> = eventFlow.asSharedFlow()

    /** every known chat, discarded ones included until [delete] */
    public val chats: StateFlow<List<SecretChat>> = chatsFlow.asStateFlow()

    /** chat [chatId], or null if unknown */
    public fun chat(chatId: Int): SecretChat? = chatsFlow.value.firstOrNull { it.id == chatId }

    /**
     * loads the stored chats and sends what failed to go out before. with [updates] it follows its
     * batches, pushed and from `updates.getDifference`: call this before [UpdatesManager.start]. a
     * log out (the client's `AuthorizationChanged` to no user) clears the chats, their keys died
     * with the authorization
     */
    public suspend fun start(updates: UpdatesManager? = null) {
        lock.lock()
        try {
            check(!loaded) { "already started" }
            if (updates != null) {
                scope.launch(start = CoroutineStart.UNDISPATCHED) {
                    updates.events.collect { if (it is UpdateEvent.Batch) handle(it.updates) }
                }
            }
            scope.launch(start = CoroutineStart.UNDISPATCHED) {
                client.events.collect { if (it is ClientEvent.AuthorizationChanged && it.userId == null) clear() }
            }
            for ((id, bytes) in storage.load()) {
                val record = try {
                    SecretChatRecord.decode(bytes)
                } catch (_: TlDecodeException) {
                    log("chat $id: unreadable stored state")
                    continue
                }
                records[record.id] = record
                published[record.id] = record.toChat()
            }
            loaded = true
            chatsFlow.value = records.values.sortedBy { it.id }.map { published.getValue(it.id) }
            for (record in records.values) if (record.state == SecretChatState.Ready) tryDeliver(record)
        } finally {
            lock.unlock()
        }
    }

    /** stops following updates; the state is already stored */
    public fun close() {
        scope.cancel()
        queue.close()
    }

    /** handles one update; others than the secret chat ones are ignored */
    public suspend fun handle(update: TypeUpdate) {
        handle(listOf(update))
    }

    /**
     * handles [updates] in order: `updateEncryption`, `updateNewEncryptedMessage` (then
     * acknowledged with `messages.receivedQueue` up to the highest qts), `updateEncryptedChatTyping`
     * and `updateEncryptedMessagesRead`; others are ignored
     */
    public suspend fun handle(updates: List<TypeUpdate>) {
        var maxQts = 0
        locked {
            for (update in updates) {
                when (update) {
                    is UpdateEncryption -> encryption(update.chat)
                    is UpdateNewEncryptedMessage -> {
                        receive(update.message)
                        maxQts = maxOf(maxQts, update.qts)
                    }
                    is UpdateEncryptedChatTyping -> if (records.containsKey(update.chatId)) emit(SecretChatEvent.Typing(update.chatId, null))
                    is UpdateEncryptedMessagesRead -> if (records.containsKey(update.chatId)) emit(SecretChatEvent.HistoryRead(update.chatId, update.maxDate))
                    else -> Unit
                }
            }
        }
        if (maxQts > 0) {
            try {
                client.invoke(ReceivedQueue(maxQts))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // the next updates.getDifference acknowledges them as well
                log("receivedQueue failed: ${e.message}")
            }
        }
    }

    /**
     * asks [user] for a secret chat (`messages.requestEncryption`); it stays
     * [SecretChatState.Waiting] until the other side accepts. throws [SecurityCheckException] if
     * the server's diffie-hellman parameters fail the checks
     */
    public suspend fun request(user: TypeInputUser): SecretChat = locked {
        val params = dhConfig()
        val (a, gA) = SecretChatDh.newExponent(params.first.g, params.first.prime, params.second, random)
        val answer = client.invoke(RequestEncryption(user, random.nextLong().toInt(), gA))
        val chat = answer as? EncryptedChatWaiting ?: run {
            a.fill(0)
            throw IllegalStateException("unexpected answer to requestEncryption: ${answer::class.simpleName}")
        }
        val record = SecretChatRecord(
            id = chat.id, accessHash = chat.accessHash, peerUserId = chat.participantId, creator = true,
            state = SecretChatState.Waiting, date = chat.date, g = params.first.g, prime = params.first.prime, exponent = a,
        )
        records[record.id] = record
        save(record)
        record.toChat()
    }

    /**
     * accepts the request of chat [chatId] (`messages.acceptEncryption`), after which it is
     * [SecretChatState.Ready]. a `g_a` that fails the checks aborts the chat and throws
     * [SecurityCheckException]; `ENCRYPTION_ALREADY_ACCEPTED` (another device was faster) and
     * `ENCRYPTION_ALREADY_DECLINED` discard it and are rethrown
     */
    public suspend fun accept(chatId: Int): SecretChat = locked {
        val record = records[chatId]
        check(record != null && record.state == SecretChatState.Requested) { "chat $chatId is not waiting to be accepted" }
        val params = dhConfig()
        val (b, gB) = SecretChatDh.newExponent(params.first.g, params.first.prime, params.second, random)
        val key = try {
            SecretChatDh.sharedKey(record.gA, b, params.first.prime)
        } catch (e: SecurityCheckException) {
            abort(record, "g_a failed the checks")
            throw e
        } finally {
            b.fill(0)
        }
        record.g = params.first.g
        record.prime = params.first.prime
        val fingerprint = SecretChatCrypto.keyFingerprint(key)
        val answer = try {
            client.invoke(AcceptEncryption(InputEncryptedChat(record.id, record.accessHash), gB, fingerprint))
        } catch (e: RpcException) {
            if (e.errorMessage in CLOSED_ERRORS) discarded(record, false)
            throw e
        }
        when {
            answer is EncryptedChat && answer.keyFingerprint == fingerprint -> ready(record, key)
            answer is EncryptedChatDiscarded -> discarded(record, answer.historyDeleted)
            else -> abort(record, "acceptEncryption answered another key")
        }
        record.toChat()
    }

    /** declines the request of chat [chatId]; the same as [discard] */
    public suspend fun decline(chatId: Int) {
        discard(chatId)
    }

    /**
     * closes chat [chatId] (`messages.discardEncryption`) for both sides, deleting the history on
     * the other side too with [deleteHistory]; its keys are wiped. it stays in [chats] as
     * [SecretChatState.Discarded] until [delete]
     */
    public suspend fun discard(chatId: Int, deleteHistory: Boolean = false): Unit = locked {
        val record = records[chatId] ?: return@locked
        if (record.state == SecretChatState.Discarded) return@locked
        try {
            client.invoke(DiscardEncryption(deleteHistory = deleteHistory, chatId = chatId))
        } catch (e: RpcException) {
            if (e.errorMessage !in CLOSED_ERRORS) throw e
        }
        discarded(record, deleteHistory)
    }

    /** forgets chat [chatId] here, discarding it first if it is still open */
    public suspend fun delete(chatId: Int) {
        discard(chatId)
        locked {
            records.remove(chatId)
            published.remove(chatId)
            storage.delete(chatId)
            chatsFlow.value = chatsFlow.value.filter { it.id != chatId }
        }
    }

    /**
     * sends [text] with [entities] (dropped where the peer's layer lacks them), as a reply to the
     * message [replyToRandomId], self-destructing after [ttlSeconds] (the chat's ttl by default),
     * without a notification when [silent], under [randomId] (an app that keeps the message picks it
     * first, so it knows the message also when sending throws). the message takes its place in the
     * sequence before it is sent: if sending fails it throws, but the message goes out with the next
     * send or [flush]
     */
    public suspend fun sendText(
        chatId: Int,
        text: String,
        entities: List<TypeMessageEntity> = emptyList(),
        replyToRandomId: Long? = null,
        silent: Boolean = false,
        noWebpage: Boolean = false,
        ttlSeconds: Int? = null,
        randomId: Long = random.nextLong(),
    ): SentSecretMessage = sendMedia(chatId, null, null, text, entities, replyToRandomId, silent, noWebpage, ttlSeconds, randomId = randomId)

    /**
     * sends [media] with an optional caption [text]: media without a file (geo point, venue,
     * contact, web page, external document) or with [file], such as `inputEncryptedFile` of a
     * file already on the server (to forward one). new files go through [sendFile]. otherwise like [sendText]
     */
    public suspend fun sendMedia(
        chatId: Int,
        media: TypeDecryptedMessageMedia?,
        file: TypeInputEncryptedFile? = null,
        text: String = "",
        entities: List<TypeMessageEntity> = emptyList(),
        replyToRandomId: Long? = null,
        silent: Boolean = false,
        noWebpage: Boolean = false,
        ttlSeconds: Int? = null,
        groupedId: Long? = null,
        randomId: Long = random.nextLong(),
    ): SentSecretMessage = locked {
        val record = ready(chatId)
        val layer = record.layer
        val message = DecryptedMessage(
            noWebpage = noWebpage,
            silent = silent,
            randomId = randomId,
            ttl = ttlSeconds ?: record.ttl,
            message = text,
            media = media?.let { forLayer(it, layer) },
            entities = entities.filter { supported(it, layer) }.ifEmpty { null },
            replyToRandomId = replyToRandomId,
            groupedId = groupedId,
        )
        val outgoing = enqueue(record, message, file, silent)
        val result = deliverAll(record, outgoing)
        rekeyIfDue(record)
        val date = when (result) {
            is SentEncryptedMessage -> result.date
            is SentEncryptedFile -> result.date
            null -> 0
        }
        SentSecretMessage(chatId, randomId, date, message, (result as? SentEncryptedFile)?.file)
    }

    /**
     * uploads [source] encrypted with a new one-time key ([uploadSecretFile]) and sends it with
     * the media [media] builds from that key: its key, iv and size go into the media, e.g.
     * `DecryptedMessageMediaDocument(thumb, w, h, mimeType, key.size, key.key, key.iv, attributes, caption)`.
     * [onProgress] gets the uploaded and total encrypted bytes. otherwise like [sendMedia]
     */
    public suspend fun sendFile(
        chatId: Int,
        source: UploadSource,
        media: (SecretFileKey) -> TypeDecryptedMessageMedia,
        text: String = "",
        entities: List<TypeMessageEntity> = emptyList(),
        replyToRandomId: Long? = null,
        silent: Boolean = false,
        ttlSeconds: Int? = null,
        groupedId: Long? = null,
        randomId: Long = random.nextLong(),
        onProgress: ((uploaded: Long, total: Long) -> Unit)? = null,
    ): SentSecretMessage {
        locked { ready(chatId) }
        var done: SecretUpload.Done? = null
        client.uploadSecretFile(source).collect { event ->
            when (event) {
                is SecretUpload.Progress -> onProgress?.invoke(event.uploaded, event.total)
                is SecretUpload.Done -> done = event
            }
        }
        val upload = done ?: throw IllegalStateException("the upload ended without a file")
        return sendMedia(chatId, media(upload.key), upload.file, text, entities, replyToRandomId, silent, ttlSeconds = ttlSeconds, groupedId = groupedId, randomId = randomId)
    }

    /** sets the self-destruct time of new messages in chat [chatId] for both sides, 0 for none */
    public suspend fun setTtl(chatId: Int, ttlSeconds: Int) {
        require(ttlSeconds >= 0) { "ttl must not be negative" }
        locked {
            val record = ready(chatId)
            record.ttl = ttlSeconds
            save(record)
            sendService(record, DecryptedMessageActionSetMessageTTL(ttlSeconds))
        }
    }

    /** tells the other side these of its messages were opened (`decryptedMessageActionReadMessages`), which starts their self-destruct timers */
    public suspend fun markRead(chatId: Int, randomIds: List<Long>): Unit = locked {
        sendService(ready(chatId), DecryptedMessageActionReadMessages(randomIds))
    }

    /** marks the other side's messages up to [maxDate] as read (`messages.readEncryptedHistory`) */
    public suspend fun readHistory(chatId: Int, maxDate: Int) {
        val record = locked { ready(chatId) }
        client.invoke(ReadEncryptedHistory(InputEncryptedChat(record.id, record.accessHash), maxDate))
    }

    /**
     * deletes messages for the other side too (`decryptedMessageActionDeleteMessages`); own
     * messages it may not have received yet become deletions of themselves, as
     * https://core.telegram.org/api/end-to-end/seq_no#deleting-unacknowledged-messages asks
     */
    public suspend fun deleteMessages(chatId: Int, randomIds: List<Long>): Unit = locked {
        val record = ready(chatId)
        for (outgoing in record.outgoing) {
            if (outgoing.service || outgoing.randomId !in randomIds) continue
            val layer = DecryptedMessageLayer.decode(outgoing.payload)
            val deletion = DecryptedMessageService(outgoing.randomId, DecryptedMessageActionDeleteMessages(listOf(outgoing.randomId)))
            outgoing.payload = DecryptedMessageLayer(layer.randomBytes, layer.layer, layer.inSeqNo, layer.outSeqNo, deletion).toByteArray()
            outgoing.service = true
            outgoing.file = ByteArray(0)
        }
        save(record)
        sendService(record, DecryptedMessageActionDeleteMessages(randomIds))
    }

    /** clears the history on both sides (`decryptedMessageActionFlushHistory`) */
    public suspend fun clearHistory(chatId: Int): Unit = locked {
        sendService(ready(chatId), DecryptedMessageActionFlushHistory)
    }

    /** tells the other side a screenshot of these messages was taken */
    public suspend fun screenshot(chatId: Int, randomIds: List<Long>): Unit = locked {
        sendService(ready(chatId), DecryptedMessageActionScreenshotMessages(randomIds))
    }

    /** shows or stops the typing status in chat [chatId] (`messages.setEncryptedTyping`) */
    public suspend fun setTyping(chatId: Int, typing: Boolean) {
        val record = locked { ready(chatId) }
        client.invoke(SetEncryptedTyping(InputEncryptedChat(record.id, record.accessHash), typing))
    }

    /** sends the messages of every chat that failed to go out before, in order; throws the first failure */
    public suspend fun flush(): Unit = locked {
        for (record in records.values) if (record.state == SecretChatState.Ready) deliverAll(record, null)
    }

    private suspend fun <T> locked(block: suspend () -> T): T = lock.withLock {
        check(loaded) { "call start() first" }
        block()
    }

    private fun emit(event: SecretChatEvent) {
        queue.trySend(event)
    }

    private fun log(message: String) {
        client.config.logger?.log("secret chats: $message")
    }

    private fun now(): Long = System.currentTimeMillis() / 1000

    /** stores [record] and announces visible changes */
    private suspend fun save(record: SecretChatRecord) {
        storage.save(record.id, record.encode())
        val chat = record.toChat()
        if (published[record.id] != chat) {
            published[record.id] = chat
            chatsFlow.value = records.values.sortedBy { it.id }.mapNotNull { published[it.id] }
            emit(SecretChatEvent.ChatChanged(chat))
        }
    }

    private fun ready(chatId: Int): SecretChatRecord {
        val record = records[chatId]
        check(record != null && record.state == SecretChatState.Ready) { "chat $chatId is not ready" }
        return record
    }

    private suspend fun clear() {
        lock.withLock {
            records.values.forEach { it.wipe() }
            records.clear()
            published.clear()
            storage.clear()
            chatsFlow.value = emptyList()
        }
    }

    private suspend fun dhConfig(): Pair<DhParams, ByteArray> {
        val known = dh
        return when (val answer = client.invoke(GetDhConfig(version = known?.version ?: 0, randomLength = SecretChatCrypto.KEY_SIZE))) {
            is DhConfig -> {
                SecretChatDh.checkParams(answer.g, answer.p)
                DhParams(answer.g, answer.p, answer.version).also { dh = it } to answer.random
            }
            is DhConfigNotModified -> (known ?: throw IllegalStateException("dhConfigNotModified without a known config")) to answer.random
        }
    }

    // chat lifecycle

    private suspend fun encryption(chat: TypeEncryptedChat) {
        when (chat) {
            is EncryptedChatRequested -> {
                if (records.containsKey(chat.id) || chat.adminId == client.userId) return
                val record = SecretChatRecord(
                    id = chat.id, accessHash = chat.accessHash, peerUserId = chat.adminId, creator = false,
                    state = SecretChatState.Requested, date = chat.date, gA = chat.gA,
                )
                records[record.id] = record
                save(record)
            }
            is EncryptedChat -> {
                val record = records[chat.id] ?: return
                if (record.state != SecretChatState.Waiting) return
                record.accessHash = chat.accessHash
                val key = try {
                    SecretChatDh.sharedKey(chat.gAOrB, record.exponent, record.prime)
                } catch (_: SecurityCheckException) {
                    return abort(record, "g_b failed the checks")
                }
                // "otherwise messages.discardEncryption must be executed and the user notified"
                if (SecretChatCrypto.keyFingerprint(key) != chat.keyFingerprint) return abort(record, "key fingerprint mismatch")
                ready(record, key)
            }
            is EncryptedChatDiscarded -> {
                val record = records[chat.id] ?: return
                if (record.state != SecretChatState.Discarded) discarded(record, chat.historyDeleted)
            }
            else -> Unit
        }
    }

    private suspend fun ready(record: SecretChatRecord, key: ByteArray) {
        record.exponent.fill(0)
        record.gA.fill(0)
        record.exponent = ByteArray(0)
        record.gA = ByteArray(0)
        record.key = key
        record.fingerprint = SecretChatCrypto.keyFingerprint(key)
        record.visualization = SecretChatCrypto.keyVisualization(key)
        record.keySince = now()
        record.keyUses = 0
        record.state = SecretChatState.Ready
        save(record)
        // https://core.telegram.org/api/end-to-end#notifying-the-remote-client-about-your-local-layer
        sendServiceQuietly(record, DecryptedMessageActionNotifyLayer(LAYER))
    }

    private suspend fun discarded(record: SecretChatRecord, historyDeleted: Boolean) {
        record.wipe()
        record.state = SecretChatState.Discarded
        record.historyDeleted = historyDeleted
        save(record)
        emit(SecretChatEvent.ChatDiscarded(record.id, historyDeleted))
    }

    /** ends the chat after a failed security check, as the docs require */
    private suspend fun abort(record: SecretChatRecord, reason: String) {
        log("chat ${record.id}: aborted, $reason")
        try {
            client.invoke(DiscardEncryption(chatId = record.id))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log("chat ${record.id}: discardEncryption failed: ${e.message}")
        }
        discarded(record, false)
    }

    // sending

    /** the parity of this side's out_seq_no: 1 for the creator, https://core.telegram.org/api/end-to-end/seq_no */
    private fun SecretChatRecord.xOut() = if (creator) 1 else 0

    /** gives [message] the next sequence numbers and keeps it until the other side confirms it */
    private suspend fun enqueue(record: SecretChatRecord, message: TypeDecryptedMessage, file: TypeInputEncryptedFile?, silent: Boolean): Outgoing {
        val seq = record.outSeq++
        val x = record.xOut()
        val layer = DecryptedMessageLayer(random.bytes(RANDOM_BYTES), record.layer, 2 * record.inSeq + 1 - x, 2 * seq + x, message)
        val randomId = when (message) {
            is DecryptedMessage -> message.randomId
            is DecryptedMessageService -> message.randomId
            else -> random.nextLong()
        }
        val outgoing = Outgoing(seq, randomId, layer.toByteArray(), message is DecryptedMessageService, silent, file?.toByteArray() ?: ByteArray(0), sent = false)
        record.outgoing += outgoing
        save(record)
        return outgoing
    }

    private suspend fun sendService(record: SecretChatRecord, action: TypeDecryptedMessageAction) {
        deliverAll(record, enqueue(record, DecryptedMessageService(random.nextLong(), action), null, false))
        rekeyIfDue(record)
    }

    /** like [sendService] while handling updates: a failed send waits for the next one */
    private suspend fun sendServiceQuietly(record: SecretChatRecord, action: TypeDecryptedMessageAction) {
        enqueue(record, DecryptedMessageService(random.nextLong(), action), null, false)
        tryDeliver(record)
    }

    private suspend fun tryDeliver(record: SecretChatRecord) {
        try {
            deliverAll(record, null)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log("chat ${record.id}: send failed, kept for later: ${e.message}")
        }
    }

    /** sends every unsent message of [record] in order; returns the answer for [target] */
    private suspend fun deliverAll(record: SecretChatRecord, target: Outgoing?): TypeSentEncryptedMessage? {
        var answer: TypeSentEncryptedMessage? = null
        for (outgoing in record.outgoing.filter { !it.sent }.sortedBy { it.seq }) {
            if (record.state != SecretChatState.Ready) throw IllegalStateException("chat ${record.id} was discarded")
            val result = deliver(record, outgoing)
            if (outgoing === target) answer = result
        }
        return answer
    }

    private suspend fun deliver(record: SecretChatRecord, outgoing: Outgoing): TypeSentEncryptedMessage {
        val data = SecretChatCrypto.encrypt(record.key, outgoing.payload, record.creator, random)
        record.keyUses++
        val peer = InputEncryptedChat(record.id, record.accessHash)
        val result = try {
            when {
                outgoing.service -> client.invoke(SendEncryptedService(peer, outgoing.randomId, data))
                outgoing.file.isNotEmpty() ->
                    client.invoke(SendEncryptedFile(silent = outgoing.silent, peer = peer, randomId = outgoing.randomId, data = data, file = TypeInputEncryptedFile.decode(outgoing.file)))
                else -> client.invoke(SendEncrypted(silent = outgoing.silent, peer = peer, randomId = outgoing.randomId, data = data))
            }
        } catch (e: RpcException) {
            if (e.errorMessage in CLOSED_ERRORS) discarded(record, false)
            throw e
        }
        outgoing.sent = true
        // a resend refers to the stored file instead of the uploaded parts
        ((result as? SentEncryptedFile)?.file as? EncryptedFile)?.let { outgoing.file = InputEncryptedFile(it.id, it.accessHash).toByteArray() }
        save(record)
        return result
    }

    /** answers `decryptedMessageActionResend` from the kept messages; one it cannot answer aborts the chat */
    private suspend fun resend(record: SecretChatRecord, action: DecryptedMessageActionResend) {
        val from = action.startSeqNo / 2
        val to = action.endSeqNo / 2
        val wanted = record.outgoing.filter { it.seq in from..to }
        if (from > to || to - from + 1 > MAX_RESEND || wanted.size != to - from + 1) {
            return abort(record, "cannot resend $from..$to")
        }
        wanted.forEach { it.sent = false }
        save(record)
        tryDeliver(record)
    }

    // receiving

    private suspend fun receive(message: TypeEncryptedMessage) {
        val (chatId, date, bytes, file) = when (message) {
            is EncryptedMessage -> Received(message.chatId, message.date, message.bytes, message.file)
            is EncryptedMessageService -> Received(message.chatId, message.date, message.bytes, null)
        }
        val record = records[chatId] ?: return log("chat $chatId: message for an unknown chat dropped")
        if (record.state != SecretChatState.Ready) return log("chat $chatId: message for a ${record.state} chat dropped")
        val fingerprint = SecretChatCrypto.fingerprintOf(bytes) ?: return log("chat $chatId: short message dropped")
        // a key this side accepted in a re-keying: the other side committed it, its commit may still be on the way
        val accepted = record.rekey?.takeIf { it.stage == Rekey.ACCEPTED && it.fingerprint == fingerprint && it.key.isNotEmpty() }
        val key = when {
            fingerprint == record.fingerprint -> record.key
            accepted != null -> accepted.key
            fingerprint == record.oldFingerprint && record.oldKey.isNotEmpty() -> record.oldKey
            else -> null
        } ?: return log("chat $chatId: message with an unknown key dropped")
        val plain = SecretChatCrypto.decrypt(key, bytes, fromCreator = !record.creator)
            ?: return log("chat $chatId: message that fails msg_key or padding checks dropped")
        if (accepted != null && key === accepted.key) switchKey(record, accepted.key)
        if (key === record.key) {
            record.keyUses++
            if (record.held.isEmpty()) forgetOldKey(record)
        }
        val layer = try {
            DecryptedMessageLayer.decode(plain)
        } catch (_: TlDecodeException) {
            return legacy(record, plain)
        }
        val fileBytes = (file as? EncryptedFile)?.toByteArray() ?: ByteArray(0)
        accept(record, layer, date, fileBytes)
    }

    private class Received(val chatId: Int, val date: Int, val bytes: ByteArray, val file: TypeEncryptedFile?) {
        operator fun component1() = chatId
        operator fun component2() = date
        operator fun component3() = bytes
        operator fun component4() = file
    }

    /** a layer 8 `decryptedMessageService` without sequence numbers: only its `notifyLayer` means anything */
    private suspend fun legacy(record: SecretChatRecord, plain: ByteArray) {
        val message = try {
            TypeDecryptedMessage.decode(plain)
        } catch (_: TlDecodeException) {
            return log("chat ${record.id}: undecodable message dropped")
        }
        val action = (message as? DecryptedMessageService8)?.action as? DecryptedMessageActionNotifyLayer
            ?: return log("chat ${record.id}: message without a layer dropped")
        if (action.layer > record.peerLayer) {
            record.peerLayer = action.layer
            save(record)
        }
    }

    private suspend fun accept(record: SecretChatRecord, layer: DecryptedMessageLayer, date: Int, file: ByteArray) {
        if (layer.randomBytes.size < MIN_RANDOM_BYTES) return log("chat ${record.id}: message with too few random bytes dropped")
        val x = record.xOut()
        // the other side's out_seq_no has the parity of this side's in_seq_no and the other way round
        if (layer.outSeqNo < 0 || layer.inSeqNo < 0 || layer.outSeqNo % 2 != 1 - x || layer.inSeqNo % 2 != x) {
            return abort(record, "seq_no parity")
        }
        val seq = layer.outSeqNo / 2
        if (seq < record.inSeq || record.held.any { it.seq == seq }) return log("chat ${record.id}: repeated message $seq dropped")
        if (layer.layer > record.peerLayer) record.peerLayer = layer.layer
        // resend requests are answered at once, even across a gap, and only once
        val action = (layer.message as? DecryptedMessageService)?.action
        if (action is DecryptedMessageActionResend) {
            resend(record, action)
            if (record.state != SecretChatState.Ready) return
        }
        val randomId = randomIdOf(layer.message)
        if (seq > record.inSeq) {
            record.held += Held(seq, randomId, date, layer.toByteArray(), file)
            askForGap(record)
            save(record)
            return
        }
        process(record, layer, randomId, date, file)
        while (record.state == SecretChatState.Ready) {
            val next = record.held.firstOrNull { it.seq == record.inSeq } ?: break
            record.held.remove(next)
            process(record, DecryptedMessageLayer.decode(next.payload), next.randomId, next.date, next.file)
        }
        if (record.state != SecretChatState.Ready) return
        askForGap(record)
        save(record)
        rekeyIfDue(record)
    }

    /** asks once per gap for the messages missing before the held ones */
    private suspend fun askForGap(record: SecretChatRecord) {
        val first = record.held.minOfOrNull { it.seq }
        if (first == null) {
            record.resendFrom = -1
            return
        }
        if (record.resendFrom == record.inSeq) return
        record.resendFrom = record.inSeq
        val x = 1 - record.xOut()
        sendServiceQuietly(record, DecryptedMessageActionResend(2 * record.inSeq + x, 2 * (first - 1) + x))
    }

    /** one message in sequence order: checks in_seq_no, confirms own messages, tells the app */
    private suspend fun process(record: SecretChatRecord, layer: DecryptedMessageLayer, randomId: Long, date: Int, file: ByteArray) {
        val peerIn = layer.inSeqNo / 2
        if (peerIn < record.peerInSeq || peerIn > record.outSeq) return abort(record, "in_seq_no out of order")
        record.peerInSeq = peerIn
        record.inSeq++
        // what the other side received is confirmed, even if its send looked failed here
        record.outgoing.removeAll { it.seq < peerIn }
        when (val message = layer.message) {
            is DecryptedMessageService -> action(record, message.action)
            is DecryptedMessageService8 -> action(record, message.action)
            else -> normalized(message)?.let {
                val encryptedFile = if (file.isEmpty()) null else TypeEncryptedFile.decode(file)
                emit(SecretChatEvent.NewMessage(record.id, randomId, date, it, encryptedFile))
            }
        }
    }

    private suspend fun action(record: SecretChatRecord, action: TypeDecryptedMessageAction) {
        val id = record.id
        when (action) {
            is DecryptedMessageActionSetMessageTTL -> {
                record.ttl = action.ttlSeconds
                emit(SecretChatEvent.TtlChanged(id, action.ttlSeconds))
            }
            is DecryptedMessageActionReadMessages -> emit(SecretChatEvent.MessagesRead(id, action.randomIds))
            is DecryptedMessageActionDeleteMessages -> emit(SecretChatEvent.MessagesDeleted(id, action.randomIds))
            is DecryptedMessageActionScreenshotMessages -> emit(SecretChatEvent.ScreenshotTaken(id, action.randomIds))
            is DecryptedMessageActionFlushHistory -> emit(SecretChatEvent.HistoryCleared(id))
            is DecryptedMessageActionNotifyLayer -> if (action.layer > record.peerLayer) record.peerLayer = action.layer
            is DecryptedMessageActionTyping -> emit(SecretChatEvent.Typing(id, action.action))
            is DecryptedMessageActionRequestKey -> requestKey(record, action)
            is DecryptedMessageActionAcceptKey -> acceptKey(record, action)
            is DecryptedMessageActionCommitKey -> commitKey(record, action)
            is DecryptedMessageActionAbortKey -> if (record.rekey?.exchangeId == action.exchangeId) endRekey(record)
            is DecryptedMessageActionNoop, is DecryptedMessageActionResend -> Unit
        }
    }

    // re-keying, https://core.telegram.org/api/end-to-end/pfs

    /** starts re-keying chat [chatId] now unless one is already running; it also starts by itself after 100 messages or a week */
    public suspend fun rekey(chatId: Int): Unit = locked {
        val record = ready(chatId)
        if (record.rekey == null) startRekey(record)
    }

    /** re-keys once the key encrypted or decrypted more than 100 messages, or is a week old and was used */
    private suspend fun rekeyIfDue(record: SecretChatRecord) {
        if (record.state != SecretChatState.Ready || record.rekey != null) return
        val old = now() - record.keySince >= REKEY_SECONDS
        if (record.keyUses > REKEY_MESSAGES || (old && record.keyUses > 0)) startRekey(record)
    }

    private suspend fun startRekey(record: SecretChatRecord) {
        val exchangeId = random.nextLong()
        val (a, gA) = SecretChatDh.newExponent(record.g, record.prime, ByteArray(0), random)
        record.rekey = Rekey(exchangeId, Rekey.REQUESTED, a, ByteArray(0), 0)
        save(record)
        sendServiceQuietly(record, DecryptedMessageActionRequestKey(exchangeId, gA))
    }

    private suspend fun requestKey(record: SecretChatRecord, action: DecryptedMessageActionRequestKey) {
        val current = record.rekey
        if (current != null) {
            if (current.stage == Rekey.ACCEPTED) return sendServiceQuietly(record, DecryptedMessageActionAbortKey(action.exchangeId))
            // both asked at once: the smaller exchange_id gives way, equal ones both end, nothing is sent for either
            when {
                current.exchangeId > action.exchangeId -> return
                current.exchangeId == action.exchangeId -> return endRekey(record)
                else -> endRekey(record)
            }
        }
        val (b, gB) = SecretChatDh.newExponent(record.g, record.prime, ByteArray(0), random)
        val key = try {
            SecretChatDh.sharedKey(action.gA, b, record.prime)
        } catch (_: SecurityCheckException) {
            log("chat ${record.id}: re-keying g_a failed the checks")
            return sendServiceQuietly(record, DecryptedMessageActionAbortKey(action.exchangeId))
        } finally {
            b.fill(0)
        }
        val fingerprint = SecretChatCrypto.keyFingerprint(key)
        record.rekey = Rekey(action.exchangeId, Rekey.ACCEPTED, ByteArray(0), key, fingerprint)
        save(record)
        sendServiceQuietly(record, DecryptedMessageActionAcceptKey(action.exchangeId, gB, fingerprint))
    }

    private suspend fun acceptKey(record: SecretChatRecord, action: DecryptedMessageActionAcceptKey) {
        val current = record.rekey
        if (current == null || current.stage != Rekey.REQUESTED || current.exchangeId != action.exchangeId) return
        val key = try {
            SecretChatDh.sharedKey(action.gB, current.exponent, record.prime)
        } catch (_: SecurityCheckException) {
            log("chat ${record.id}: re-keying g_b failed the checks")
            endRekey(record)
            return sendServiceQuietly(record, DecryptedMessageActionAbortKey(action.exchangeId))
        }
        val fingerprint = SecretChatCrypto.keyFingerprint(key)
        if (fingerprint != action.keyFingerprint) {
            key.fill(0)
            log("chat ${record.id}: re-keying fingerprint mismatch")
            endRekey(record)
            return sendServiceQuietly(record, DecryptedMessageActionAbortKey(action.exchangeId))
        }
        // the commit is the last message under the old key, everything after it uses the new one
        sendServiceQuietly(record, DecryptedMessageActionCommitKey(action.exchangeId, fingerprint))
        switchKey(record, key)
    }

    private suspend fun commitKey(record: SecretChatRecord, action: DecryptedMessageActionCommitKey) {
        val current = record.rekey
        if (current == null || current.stage != Rekey.ACCEPTED || current.exchangeId != action.exchangeId) return
        if (current.fingerprint != action.keyFingerprint) return abort(record, "re-keying commit names another key")
        switchKey(record, current.key)
        if (record.held.isEmpty()) forgetOldKey(record)
        // the other side drops the old key once something arrives under the new one
        sendServiceQuietly(record, DecryptedMessageActionNoop)
    }

    /** the new [key] takes over, the old one stays until no message can need it */
    private suspend fun switchKey(record: SecretChatRecord, key: ByteArray) {
        record.oldKey.fill(0)
        record.oldKey = record.key
        record.oldFingerprint = record.fingerprint
        record.key = key
        record.fingerprint = SecretChatCrypto.keyFingerprint(key)
        record.keyUses = 0
        record.keySince = now()
        record.rekey?.exponent?.fill(0)
        record.rekey = null
        save(record)
        log("chat ${record.id}: re-keyed")
    }

    private suspend fun endRekey(record: SecretChatRecord) {
        record.rekey?.let { it.exponent.fill(0); it.key.fill(0) }
        record.rekey = null
        save(record)
    }

    private fun forgetOldKey(record: SecretChatRecord) {
        if (record.oldKey.isEmpty()) return
        record.oldKey.fill(0)
        record.oldKey = ByteArray(0)
        record.oldFingerprint = 0
    }

    internal companion object {
        /** what tdlib sends: 31 bytes, 32 with the tl length byte */
        const val RANDOM_BYTES = 31

        /** "clients are required to check that there are at least 15 random bytes", https://core.telegram.org/constructor/decryptedMessageLayer */
        const val MIN_RANDOM_BYTES = 15

        /** "once a key has been used to decrypt and encrypt more than 100 messages" */
        const val REKEY_MESSAGES = 100

        /** "or has been in use for more than one week" */
        const val REKEY_SECONDS = 7 * 24 * 3600L

        /** a resend request for more messages than this is not answered */
        const val MAX_RESEND = 1000

        /** errors that say the chat is closed on the server */
        val CLOSED_ERRORS = setOf("ENCRYPTION_DECLINED", "ENCRYPTION_ALREADY_DECLINED", "ENCRYPTION_ALREADY_ACCEPTED", "CHAT_ID_INVALID")

        fun randomIdOf(message: TypeDecryptedMessage): Long = when (message) {
            is DecryptedMessage -> message.randomId
            is DecryptedMessage45 -> message.randomId
            is DecryptedMessage17 -> message.randomId
            is DecryptedMessage8 -> message.randomId
            is DecryptedMessageService -> message.randomId
            is DecryptedMessageService8 -> message.randomId
        }

        /** a message of an older layer in the newest constructor */
        fun normalized(message: TypeDecryptedMessage): DecryptedMessage? = when (message) {
            is DecryptedMessage -> message
            is DecryptedMessage45 -> DecryptedMessage(
                randomId = message.randomId, ttl = message.ttl, message = message.message, media = message.media,
                entities = message.entities, viaBotName = message.viaBotName, replyToRandomId = message.replyToRandomId,
            )
            is DecryptedMessage17 -> DecryptedMessage(
                randomId = message.randomId, ttl = message.ttl, message = message.message,
                media = message.media.takeUnless { it is DecryptedMessageMediaEmpty },
            )
            is DecryptedMessage8 -> DecryptedMessage(
                randomId = message.randomId, ttl = 0, message = message.message,
                media = message.media.takeUnless { it is DecryptedMessageMediaEmpty },
            )
            is DecryptedMessageService, is DecryptedMessageService8 -> null
        }

        /** [media] in a constructor the peer's [layer] knows: documents carry a 32-bit size before layer 143 */
        fun forLayer(media: TypeDecryptedMessageMedia, layer: Int): TypeDecryptedMessageMedia =
            if (media is DecryptedMessageMediaDocument && layer < SUPPORT_BIG_FILES_LAYER) {
                require(media.size <= Int.MAX_VALUE) { "the peer's layer $layer cannot take files over 2 gb" }
                DecryptedMessageMediaDocument45(
                    media.thumb, media.thumbW, media.thumbH, media.mimeType, media.size.toInt(), media.key, media.iv, media.attributes, media.caption,
                )
            } else {
                media
            }

        /** false for entities newer than the peer's [layer] */
        fun supported(entity: TypeMessageEntity, layer: Int): Boolean = when (entity) {
            is MessageEntitySpoiler, is MessageEntityCustomEmoji -> layer >= SPOILER_LAYER
            is MessageEntityUnderline, is MessageEntityStrike, is MessageEntityBlockquote -> layer >= NEW_ENTITIES_LAYER
            else -> true
        }

        const val NEW_ENTITIES_LAYER = 101
        const val SUPPORT_BIG_FILES_LAYER = 143
        const val SPOILER_LAYER = 144
    }
}
