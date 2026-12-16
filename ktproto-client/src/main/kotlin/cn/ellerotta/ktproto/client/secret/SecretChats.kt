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
import cn.ellerotta.ktproto.tl.TlFunction
import cn.ellerotta.ktproto.tl.decode
import cn.ellerotta.ktproto.tl.toByteArray
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * the secret chats of one account, https://core.telegram.org/api/end-to-end: creating and
 * accepting them with diffie-hellman, mtproto 2.0 encryption of every message, the sequence numbers
 * of https://core.telegram.org/api/end-to-end/seq_no (messages are handled strictly in order,
 * duplicates are dropped, gaps are held back and asked for with `decryptedMessageActionResend`,
 * which is answered from the stored sent messages), and re-keying after 100 messages or a week,
 * https://core.telegram.org/api/end-to-end/pfs. every change is written to [storage] before it is
 * acknowledged to the server
 *
 * [onEvent] gets what happens in the chats, in order. a message of the other side is stored with
 * its chat before [onEvent] sees it and stays there until [onEvent] returned, so the app stores it
 * before returning: if the process ends first or [onEvent] throws, it comes again with the chat's
 * next message or the next [start], and a random id the app already has is such a repeat.
 * [onEvent] runs while its chat is locked: it must not wait for a call of this class on the same
 * chat (launch such calls instead)
 *
 * updates reach it through [start] with an [UpdatesManager] (pushed ones and those of
 * `updates.getDifference`, whose encrypted messages are acknowledged by the next difference) or
 * through [handle]; pushed `updateNewEncryptedMessage`s are acknowledged with
 * `messages.receivedQueue` once they are stored. a message that fails a check (unknown key, bad
 * msg_key, bad padding, undecodable) is dropped and never reaches [onEvent]; a sequence number of
 * the wrong parity or an impossible `in_seq_no` aborts the chat as the docs require
 *
 * what the other side or the server sends cannot grow without bound: a gap of more than 1000
 * messages, or more than 32 messages (or 512 kib) held after a gap, aborts the chat as telegram's
 * apps do; a chat answers at most 5 resend requests and 500 messages a minute and no range twice
 * in that minute, all chats together resend at most 500 messages a minute; more than 64 protocol
 * replies (layer, resend requests, re-keying) that cannot go out abort the chat; it keeps at most
 * 500 sent messages (512 kib) the other side has not confirmed; at most 16 requests wait to be
 * accepted, 3 of one user, a new one pushing out the oldest, at most 100 discarded chats are
 * kept, a request withdrawn before it was accepted is forgotten and a `g_a` over 256 bytes is
 * dropped. each chat sends on its own, outside the locks,
 * so one busy chat holds up neither the others nor the updates
 *
 * ktproto speaks mtproto 2.0 only, so peers below layer 73 (clients older than 2017) cannot chat
 */
public class SecretChats(
    private val client: TelegramClient,
    private val storage: SecretChatStorage = InMemorySecretChatStorage(),
    private val onEvent: suspend (SecretChatEvent) -> Unit,
) {
    private class DhParams(val g: Int, val prime: ByteArray, val version: Int)

    /** a resend request answered at [at] (milliseconds) for this side's raw out_seq_no [from] to [to] */
    private class Resend(val at: Long, val from: Int, val to: Int)

    /**
     * one chat: [record] is read and changed only under [lock], which no network call holds except
     * the user's own accept; [sending] lets one sender at a time go through the unsent
     * messages in order. [order] counts the chats as they came, the stored ones by date first
     */
    private class Chat(val record: SecretChatRecord, val order: Long) {
        val lock = Mutex()
        val sending = Mutex()
        val scheduled = AtomicBoolean(false)

        /** resend requests answered in the last minute, under [lock] */
        val resends = ArrayDeque<Resend>()
    }

    private val random = SecureRandomSource()
    // resends of all chats in the last minute, under its own monitor
    private val allResends = ArrayDeque<Resend>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    // adding and removing chats; also held over requestEncryption until its chat is added. never taken under a chat's lock
    private val chatsLock = Mutex()
    private val byId = ConcurrentHashMap<Int, Chat>()
    // the next Chat.order, under chatsLock
    private var nextOrder = 0L
    private val published = ConcurrentHashMap<Int, SecretChat>()
    @Volatile private var dh: DhParams? = null
    @Volatile private var loaded = false
    private val chatsFlow = MutableStateFlow<List<SecretChat>>(emptyList())

    /** every known chat, discarded ones included until [delete] */
    public val chats: StateFlow<List<SecretChat>> = chatsFlow.asStateFlow()

    /** chat [chatId], or null if unknown */
    public fun chat(chatId: Int): SecretChat? = chatsFlow.value.firstOrNull { it.id == chatId }

    /**
     * loads the stored chats, gives [onEvent] what it did not take before and sends what failed to
     * go out. with [updates] it follows its batches, pushed and from `updates.getDifference`: call
     * this before [UpdatesManager.start]. a log out (the client's `AuthorizationChanged` to no user)
     * clears the chats, their keys died with the authorization. what [SecretChatStorage.load] throws
     * is thrown here with nothing started: start the manager only after this returned, or the
     * messages of the chats not loaded yet would be dropped; a later call loads them again
     */
    public suspend fun start(updates: UpdatesManager? = null) {
        chatsLock.withLock {
            check(!loaded) { "already started" }
            val records = storage.load().mapNotNull { (id, bytes) ->
                try {
                    SecretChatRecord.decode(bytes)
                } catch (_: TlDecodeException) {
                    log("chat $id: unreadable stored state")
                    null
                }
            }
            for (record in records.sortedWith(compareBy({ it.date }, { it.id }))) {
                byId[record.id] = Chat(record, nextOrder++)
                published[record.id] = record.toChat()
            }
            chatsFlow.value = published.values.sortedBy { it.id }
            loaded = true
        }
        // durable: the manager saves the qts of a message only once its chat's record stored it; nothing after close
        updates?.addDurableConsumer { if (it is UpdateEvent.Batch && scope.isActive) guarded("updates") { handle(it.updates) } }
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            client.events.collect { if (it is ClientEvent.AuthorizationChanged && it.userId == null) guarded("log out") { clear() } }
        }
        for (chat in byId.values.sortedBy { it.record.id }) {
            val unsent = chat.lock.withLock {
                val record = chat.record
                if (record.discardPending) tellDiscardedLater(chat)
                if (record.state != SecretChatState.Ready) return@withLock false
                if (record.held.any { it.seq == record.inSeq }) drain(chat)
                record.outgoing.any { !it.sent }
            }
            if (unsent) schedule(chat)
        }
    }

    /** stops following updates; the state is already stored */
    public fun close() {
        scope.cancel()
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
        check(loaded) { "call start() first" }
        var maxQts = 0
        for (update in updates) {
            when (update) {
                is UpdateEncryption -> encryption(update.chat)
                is UpdateNewEncryptedMessage -> {
                    receive(update.message)
                    maxQts = maxOf(maxQts, update.qts)
                }
                is UpdateEncryptedChatTyping -> if (byId.containsKey(update.chatId)) emit(SecretChatEvent.Typing(update.chatId, null))
                is UpdateEncryptedMessagesRead -> if (byId.containsKey(update.chatId)) emit(SecretChatEvent.HistoryRead(update.chatId, update.maxDate))
                else -> Unit
            }
        }
        // every message is stored by now; the acknowledgement does not hold up the next updates
        if (maxQts > 0) {
            scope.launch {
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
    }

    /**
     * asks [user] for a secret chat (`messages.requestEncryption`); it stays
     * [SecretChatState.Waiting] until the other side accepts. throws [SecurityCheckException] if
     * the server's diffie-hellman parameters fail the checks, or if the server answers with the id
     * of a chat that exists here (that chat stays as it was)
     */
    public suspend fun request(user: TypeInputUser): SecretChat {
        check(loaded) { "call start() first" }
        val params = dhConfig()
        val (a, gA) = SecretChatDh.newExponent(params.first.g, params.first.prime, params.second, random)
        // held until the chat is known, so the updateEncryption of a quick acceptance finds it
        val chat = chatsLock.withLock {
            val answer = try {
                client.invoke(RequestEncryption(user, random.nextLong().toInt(), gA))
            } catch (e: Throwable) {
                a.fill(0)
                throw e
            }
            val waiting = answer as? EncryptedChatWaiting ?: run {
                a.fill(0)
                throw IllegalStateException("unexpected answer to requestEncryption: ${answer::class.simpleName}")
            }
            if (byId.containsKey(waiting.id)) {
                a.fill(0)
                log("chat ${waiting.id}: requestEncryption named a known chat, refused")
                throw SecurityCheckException("requestEncryption answered with chat ${waiting.id}, which exists")
            }
            val record = SecretChatRecord(
                id = waiting.id, accessHash = waiting.accessHash, peerUserId = waiting.participantId, creator = true,
                state = SecretChatState.Waiting, date = waiting.date, g = params.first.g, prime = params.first.prime, exponent = a,
            )
            makeRoom(null)
            Chat(record, nextOrder++).also { byId[record.id] = it }
        }
        return chat.lock.withLock {
            save(chat)
            chat.record.toChat()
        }
    }

    /**
     * accepts the request of chat [chatId] (`messages.acceptEncryption`), after which it is
     * [SecretChatState.Ready]. a `g_a` that fails the checks aborts the chat and throws
     * [SecurityCheckException]; `ENCRYPTION_ALREADY_ACCEPTED` (another device was faster) and
     * `ENCRYPTION_ALREADY_DECLINED` discard it and are rethrown
     */
    public suspend fun accept(chatId: Int): SecretChat {
        val chat = known(chatId) ?: throw IllegalStateException("chat $chatId is not waiting to be accepted")
        // the chat's messages wait for the answer: the other side may write before it arrives
        return chat.lock.withLock {
            val record = chat.record
            check(record.state == SecretChatState.Requested) { "chat $chatId is not waiting to be accepted" }
            val params = dhConfig()
            val (b, gB) = SecretChatDh.newExponent(params.first.g, params.first.prime, params.second, random)
            val key = try {
                SecretChatDh.sharedKey(record.gA, b, params.first.prime)
            } catch (e: SecurityCheckException) {
                abort(chat, "g_a failed the checks")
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
                key.fill(0)
                if (e.errorMessage in CLOSED_ERRORS) discarded(chat, false)
                throw e
            }
            when {
                answer is EncryptedChat && answer.keyFingerprint == fingerprint -> ready(chat, key)
                answer is EncryptedChatDiscarded -> discarded(chat, answer.historyDeleted)
                else -> abort(chat, "acceptEncryption answered another key")
            }
            record.toChat()
        }
    }

    /** declines the request of chat [chatId]; the same as [discard] */
    public suspend fun decline(chatId: Int) {
        discard(chatId)
    }

    /**
     * closes chat [chatId] (`messages.discardEncryption`) for both sides, deleting the history on
     * the other side too with [deleteHistory]. its keys and messages are wiped here first, so an
     * error or no network leaves none behind: then it throws and the server hears of it with the
     * next [start] or [flush]. it stays in [chats] as [SecretChatState.Discarded] until [delete]
     */
    public suspend fun discard(chatId: Int, deleteHistory: Boolean = false) {
        val chat = known(chatId) ?: return
        chat.lock.withLock { if (chat.record.state != SecretChatState.Discarded) discarded(chat, deleteHistory, pending = true) }
        tellDiscarded(chat)
    }

    /**
     * forgets chat [chatId] here, discarding it first if it is still open. it is forgotten even if
     * the server cannot be told, which then throws; the chat stays open on the server until the
     * other side closes it
     */
    public suspend fun delete(chatId: Int) {
        val chat = known(chatId) ?: return
        try {
            discard(chatId)
        } finally {
            forget(chat)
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
    ): SentSecretMessage {
        val chat = ready(chatId)
        val (message, outgoing) = chat.lock.withLock {
            val record = checkReady(chat)
            val layer = record.layer
            val built = DecryptedMessage(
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
            built to enqueue(chat, built, file, silent)
        }
        val result = deliverAll(chat, outgoing)
        chat.lock.withLock { rekeyIfDue(chat) }
        val date = when (result) {
            is SentEncryptedMessage -> result.date
            is SentEncryptedFile -> result.date
            null -> 0
        }
        return SentSecretMessage(chatId, randomId, date, message, (result as? SentEncryptedFile)?.file)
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
        ready(chatId).let { chat -> chat.lock.withLock { checkReady(chat) } }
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
        sendService(chatId) { record ->
            record.ttl = ttlSeconds
            DecryptedMessageActionSetMessageTTL(ttlSeconds)
        }
    }

    /** tells the other side these of its messages were opened (`decryptedMessageActionReadMessages`), which starts their self-destruct timers */
    public suspend fun markRead(chatId: Int, randomIds: List<Long>) {
        sendService(chatId) { DecryptedMessageActionReadMessages(randomIds) }
    }

    /** marks the other side's messages up to [maxDate] as read (`messages.readEncryptedHistory`) */
    public suspend fun readHistory(chatId: Int, maxDate: Int) {
        val peer = ready(chatId).let { chat -> chat.lock.withLock { checkReady(chat).let { InputEncryptedChat(it.id, it.accessHash) } } }
        client.invoke(ReadEncryptedHistory(peer, maxDate))
    }

    /**
     * deletes messages for the other side too (`decryptedMessageActionDeleteMessages`); own
     * messages it may not have received yet become deletions of themselves, as
     * https://core.telegram.org/api/end-to-end/seq_no#deleting-unacknowledged-messages asks
     */
    public suspend fun deleteMessages(chatId: Int, randomIds: List<Long>) {
        sendService(chatId) { record ->
            for (outgoing in record.outgoing) {
                if (outgoing.service || outgoing.randomId !in randomIds) continue
                val layer = DecryptedMessageLayer.decode(outgoing.payload)
                val deletion = DecryptedMessageService(outgoing.randomId, DecryptedMessageActionDeleteMessages(listOf(outgoing.randomId)))
                outgoing.payload = DecryptedMessageLayer(layer.randomBytes, layer.layer, layer.inSeqNo, layer.outSeqNo, deletion).toByteArray()
                outgoing.service = true
                outgoing.file = ByteArray(0)
                outgoing.encrypted = null
            }
            DecryptedMessageActionDeleteMessages(randomIds)
        }
    }

    /** clears the history on both sides (`decryptedMessageActionFlushHistory`) */
    public suspend fun clearHistory(chatId: Int) {
        sendService(chatId) { DecryptedMessageActionFlushHistory }
    }

    /** tells the other side a screenshot of these messages was taken */
    public suspend fun screenshot(chatId: Int, randomIds: List<Long>) {
        sendService(chatId) { DecryptedMessageActionScreenshotMessages(randomIds) }
    }

    /** shows or stops the typing status in chat [chatId] (`messages.setEncryptedTyping`) */
    public suspend fun setTyping(chatId: Int, typing: Boolean) {
        val peer = ready(chatId).let { chat -> chat.lock.withLock { checkReady(chat).let { InputEncryptedChat(it.id, it.accessHash) } } }
        client.invoke(SetEncryptedTyping(peer, typing))
    }

    /**
     * sends the messages of every chat that failed to go out before, in order, and tells the server
     * of chats discarded here it did not hear of; throws the first failure
     */
    public suspend fun flush() {
        check(loaded) { "call start() first" }
        for (chat in byId.values.sortedBy { it.record.id }) {
            when (chat.lock.withLock { chat.record.state }) {
                SecretChatState.Ready -> deliverAll(chat, null)
                SecretChatState.Discarded -> tellDiscarded(chat)
                else -> Unit
            }
        }
    }

    private fun known(chatId: Int): Chat? {
        check(loaded) { "call start() first" }
        return byId[chatId]
    }

    private fun ready(chatId: Int): Chat = known(chatId) ?: throw IllegalStateException("chat $chatId is not ready")

    /** [chat]'s record if it is ready; under its lock */
    private fun checkReady(chat: Chat): SecretChatRecord {
        check(chat.record.state == SecretChatState.Ready) { "chat ${chat.record.id} is not ready" }
        return chat.record
    }

    /** gives [event] to the app; false if it threw */
    private suspend fun emit(event: SecretChatEvent): Boolean = try {
        onEvent(event)
        true
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        log("chat ${event.chatId}: the app failed on ${event::class.simpleName}: ${e.message}")
        false
    }

    private fun log(message: String) {
        client.config.logger?.log("secret chats: $message")
    }

    /**
     * runs [block] for a collector, which must outlive one failure (storage, a bug): the failure is
     * logged and the next batch handled. what was stored stays; what was not comes again with the
     * chat's next message or the next [start]
     */
    private suspend fun guarded(what: String, block: suspend () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log("$what failed: $e")
        }
    }

    private fun now(): Long = System.currentTimeMillis() / 1000

    /** stores [chat]'s record and announces visible changes; under its lock */
    private suspend fun save(chat: Chat) {
        val record = chat.record
        // a chat deleted or cleared meanwhile, e.g. while a send was on its way, stays gone
        if (byId[record.id] !== chat) return
        storage.save(record.id, record.encode())
        val shown = record.toChat()
        if (published[record.id] != shown) {
            published[record.id] = shown
            chatsFlow.update { list -> (list.filter { it.id != shown.id } + shown).sortedBy { it.id } }
            emit(SecretChatEvent.ChatChanged(shown))
        }
    }

    private suspend fun clear() {
        chatsLock.withLock {
            for (chat in byId.values) chat.lock.withLock { chat.record.wipe() }
            byId.clear()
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

    private suspend fun encryption(update: TypeEncryptedChat) {
        when (update) {
            is EncryptedChatRequested -> requested(update)
            is EncryptedChat -> {
                // waits for a request() that is still adding its chat
                val chat = chatsLock.withLock { byId[update.id] } ?: return
                chat.lock.withLock {
                    val record = chat.record
                    if (record.state != SecretChatState.Waiting) return
                    record.accessHash = update.accessHash
                    val key = try {
                        SecretChatDh.sharedKey(update.gAOrB, record.exponent, record.prime)
                    } catch (_: SecurityCheckException) {
                        return abort(chat, "g_b failed the checks")
                    }
                    // "otherwise messages.discardEncryption must be executed and the user notified"
                    if (SecretChatCrypto.keyFingerprint(key) != update.keyFingerprint) {
                        key.fill(0)
                        return abort(chat, "key fingerprint mismatch")
                    }
                    ready(chat, key)
                }
            }
            is EncryptedChatDiscarded -> {
                val chat = chatsLock.withLock { byId[update.id] } ?: return
                val withdrawn = chat.lock.withLock {
                    val state = chat.record.state
                    if (state != SecretChatState.Discarded) discarded(chat, update.historyDeleted)
                    state == SecretChatState.Requested
                }
                // a request withdrawn before anyone accepted it leaves nothing to keep
                if (withdrawn) forget(chat)
            }
            else -> Unit
        }
    }

    /**
     * a request of the other side becomes a chat waiting for [accept], unless its `g_a` is longer
     * than the 2048-bit `p` it must be below, https://core.telegram.org/api/end-to-end#sending-a-request.
     * it pushes out the oldest request of its user past [MAX_REQUESTED_PER_USER] and the oldest
     * of all past [MAX_REQUESTED], so nobody can keep later requests out; the server does not hear
     * of those, so no request makes this side send
     */
    private suspend fun requested(request: EncryptedChatRequested) {
        if (request.adminId == client.userId) return
        if (request.gA.size > MAX_G_A_BYTES) return log("chat ${request.id}: request with a g_a of ${request.gA.size} bytes dropped")
        val chat = chatsLock.withLock {
            if (byId.containsKey(request.id)) return
            makeRoom(request.adminId)
            val record = SecretChatRecord(
                id = request.id, accessHash = request.accessHash, peerUserId = request.adminId, creator = false,
                state = SecretChatState.Requested, date = request.date, gA = request.gA,
            )
            Chat(record, nextOrder++).also { byId[record.id] = it }
        }
        chat.lock.withLock { save(chat) }
    }

    /**
     * forgets the oldest chats over the limits before a new one comes: requests of user [requester]
     * past [MAX_REQUESTED_PER_USER], requests past [MAX_REQUESTED], discarded chats the server knows
     * of past [MAX_DISCARDED]. under [chatsLock]
     */
    private suspend fun makeRoom(requester: Long?) {
        val oldestFirst = byId.values.sortedBy { it.order }
        val requests = oldestFirst.filter { it.record.state == SecretChatState.Requested }
        val own = requests.filter { requester != null && it.record.peerUserId == requester }
        val out = own.take((own.size - MAX_REQUESTED_PER_USER + 1).coerceAtLeast(0)).toMutableList()
        val others = requests - out.toSet()
        out += others.take((others.size - MAX_REQUESTED + 1).coerceAtLeast(0))
        val discarded = oldestFirst.filter { it.record.state == SecretChatState.Discarded && !it.record.discardPending }
        out += discarded.take((discarded.size - MAX_DISCARDED).coerceAtLeast(0))
        for (chat in out) {
            val state = chat.record.state
            // an accept that finished meanwhile keeps its chat
            if (forgetLocked(chat) { it.state == state }) log("chat ${chat.record.id}: $state chat forgotten to make room")
        }
    }

    private suspend fun ready(chat: Chat, key: ByteArray) {
        val record = chat.record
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
        save(chat)
        // https://core.telegram.org/api/end-to-end#notifying-the-remote-client-about-your-local-layer
        sendServiceQuietly(chat, DecryptedMessageActionNotifyLayer(LAYER))
        // what came before this update, as in a difference; a crash before the save below only decrypts them again, repeats are dropped
        for (early in record.early.toList()) {
            if (record.state != SecretChatState.Ready) break
            receive(chat, early.date, early.bytes, if (early.file.isEmpty()) null else TypeEncryptedFile.decode(early.file))
        }
        if (record.early.isNotEmpty()) {
            record.early.clear()
            save(chat)
        }
    }

    /** wipes [chat] for good; with [pending] the server has not heard of it yet, see [tellDiscarded] */
    private suspend fun discarded(chat: Chat, historyDeleted: Boolean, pending: Boolean = false) {
        val record = chat.record
        record.wipe()
        record.state = SecretChatState.Discarded
        record.historyDeleted = historyDeleted
        record.discardPending = pending
        save(chat)
        emit(SecretChatEvent.ChatDiscarded(record.id, historyDeleted))
    }

    /** ends the chat after a failed security check or a broken limit, as the docs require; the server hears of it in the background */
    private suspend fun abort(chat: Chat, reason: String) {
        log("chat ${chat.record.id}: aborted, $reason")
        discarded(chat, false, pending = true)
        tellDiscardedLater(chat)
    }

    /** tells the server [chat] was discarded here unless it knows; until it heard, the stored flag makes [start] and [flush] try again */
    private suspend fun tellDiscarded(chat: Chat) {
        val record = chat.record
        if (!chat.lock.withLock { record.discardPending }) return
        try {
            client.invoke(DiscardEncryption(deleteHistory = record.historyDeleted, chatId = record.id))
        } catch (e: RpcException) {
            if (e.errorMessage !in CLOSED_ERRORS) throw e
        }
        chat.lock.withLock {
            record.discardPending = false
            save(chat)
        }
    }

    /** [tellDiscarded] in the background; a failure waits for the next [start] or [flush] */
    private fun tellDiscardedLater(chat: Chat) {
        scope.launch {
            try {
                tellDiscarded(chat)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log("chat ${chat.record.id}: discardEncryption failed, kept for later: ${e.message}")
            }
        }
    }

    /** forgets [chat] here: its keys, its stored state and its place in [chats] */
    private suspend fun forget(chat: Chat) {
        chatsLock.withLock { forgetLocked(chat) }
    }

    /** [forget] under [chatsLock], if [condition] holds for its record under its lock; true if forgotten */
    private suspend fun forgetLocked(chat: Chat, condition: (SecretChatRecord) -> Boolean = { true }): Boolean {
        val id = chat.record.id
        return chat.lock.withLock {
            if (!condition(chat.record) || !byId.remove(id, chat)) return@withLock false
            chat.record.wipe()
            published.remove(id)
            storage.delete(id)
            chatsFlow.update { list -> list.filter { it.id != id } }
            true
        }
    }

    // sending

    /** the parity of this side's out_seq_no: 1 for the creator, https://core.telegram.org/api/end-to-end/seq_no */
    private fun SecretChatRecord.xOut() = if (creator) 1 else 0

    /**
     * gives [message] the next sequence numbers, encrypts it with the key in use and keeps it until
     * the other side confirms it; the oldest sent ones go past [MAX_UNCONFIRMED] or
     * [MAX_UNCONFIRMED_BYTES]. stores the chat unless the caller does with the rest of its step
     * ([save] false). under the chat's lock
     */
    private suspend fun enqueue(chat: Chat, message: TypeDecryptedMessage, file: TypeInputEncryptedFile?, silent: Boolean, reply: Boolean = false, save: Boolean = true): Outgoing {
        val record = chat.record
        val seq = record.outSeq++
        val x = record.xOut()
        val layer = DecryptedMessageLayer(random.bytes(RANDOM_BYTES), record.layer, 2 * record.inSeq + 1 - x, 2 * seq + x, message)
        val randomId = when (message) {
            is DecryptedMessage -> message.randomId
            is DecryptedMessageService -> message.randomId
            else -> random.nextLong()
        }
        val outgoing = Outgoing(seq, randomId, layer.toByteArray(), message is DecryptedMessageService, silent, file?.toByteArray() ?: ByteArray(0), sent = false, reply = reply)
        outgoing.encrypted = SecretChatCrypto.encrypt(record.key, outgoing.payload, record.creator, random)
        record.keyUses++
        record.outgoing += outgoing
        var bytes = record.outgoing.sumOf { it.payload.size + it.file.size }
        while (record.outgoing.size > MAX_UNCONFIRMED || bytes > MAX_UNCONFIRMED_BYTES) {
            val oldest = record.outgoing.firstOrNull { it.sent } ?: break
            record.outgoing.remove(oldest)
            bytes -= oldest.payload.size + oldest.file.size
        }
        if (save) save(chat)
        return outgoing
    }

    private suspend fun sendService(chatId: Int, action: (SecretChatRecord) -> TypeDecryptedMessageAction) {
        val chat = ready(chatId)
        val outgoing = chat.lock.withLock { enqueue(chat, DecryptedMessageService(random.nextLong(), action(checkReady(chat))), null, false) }
        deliverAll(chat, outgoing)
        chat.lock.withLock { rekeyIfDue(chat) }
    }

    /**
     * like [sendService] while handling updates: it goes out in the background, a failed send waits
     * for the next one. [MAX_UNSENT_REPLIES] waiting already abort the chat instead, so the other
     * side cannot grow the queue while sends lag. [save] as for [enqueue]
     */
    private suspend fun sendServiceQuietly(chat: Chat, action: TypeDecryptedMessageAction, save: Boolean = true) {
        if (chat.record.outgoing.count { it.reply && !it.sent } >= MAX_UNSENT_REPLIES) {
            return abort(chat, "$MAX_UNSENT_REPLIES protocol replies wait to go out")
        }
        enqueue(chat, DecryptedMessageService(random.nextLong(), action), null, false, reply = true, save = save)
        schedule(chat)
    }

    /** sends [chat]'s unsent messages in the background; a failure waits for the next send or [flush] */
    private fun schedule(chat: Chat) {
        if (!chat.scheduled.compareAndSet(false, true)) return
        scope.launch {
            chat.scheduled.set(false)
            try {
                deliverAll(chat, null)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log("chat ${chat.record.id}: send failed, kept for later: ${e.message}")
            }
        }
    }

    /**
     * sends every unsent message of [chat] in order, the chat's lock released over each call; returns
     * the answer for [target]. the chat is stored once at the end, not for every message: a sent flag
     * lost to a crash only sends that message again, which the other side drops as a repeat
     */
    private suspend fun deliverAll(chat: Chat, target: Outgoing?): TypeSentEncryptedMessage? = chat.sending.withLock {
        var answer: TypeSentEncryptedMessage? = null
        var unsaved = false
        try {
            while (true) {
                val (outgoing, request) = chat.lock.withLock { next(chat) } ?: break
                val result = try {
                    client.invoke(request)
                } catch (e: RpcException) {
                    if (e.errorMessage in CLOSED_ERRORS) chat.lock.withLock { if (chat.record.state != SecretChatState.Discarded) discarded(chat, false) }
                    throw e
                }
                chat.lock.withLock {
                    outgoing.sent = true
                    unsaved = true
                    // a resend refers to the stored file instead of the uploaded parts, which must not be lost
                    ((result as? SentEncryptedFile)?.file as? EncryptedFile)?.let {
                        outgoing.file = InputEncryptedFile(it.id, it.accessHash).toByteArray()
                        save(chat)
                        unsaved = false
                    }
                }
                if (outgoing === target) answer = result
            }
        } finally {
            if (unsaved) withContext(NonCancellable) { chat.lock.withLock { save(chat) } }
        }
        answer
    }

    /** the next unsent message of [chat] with its call, null when all went; throws if the chat closed with some unsent. under its lock */
    private fun next(chat: Chat): Pair<Outgoing, TlFunction<TypeSentEncryptedMessage>>? {
        val record = chat.record
        val outgoing = record.outgoing.filter { !it.sent }.minByOrNull { it.seq } ?: return null
        if (record.state != SecretChatState.Ready) throw IllegalStateException("chat ${record.id} was discarded")
        val data = outgoing.encrypted ?: SecretChatCrypto.encrypt(record.key, outgoing.payload, record.creator, random).also { record.keyUses++ }
        outgoing.encrypted = null
        val peer = InputEncryptedChat(record.id, record.accessHash)
        val request: TlFunction<TypeSentEncryptedMessage> = when {
            outgoing.service -> SendEncryptedService(peer, outgoing.randomId, data)
            outgoing.file.isNotEmpty() ->
                SendEncryptedFile(silent = outgoing.silent, peer = peer, randomId = outgoing.randomId, data = data, file = TypeInputEncryptedFile.decode(outgoing.file))
            else -> SendEncrypted(silent = outgoing.silent, peer = peer, randomId = outgoing.randomId, data = data)
        }
        return outgoing to request
    }

    /**
     * answers `decryptedMessageActionResend` from the kept messages; one it cannot answer aborts
     * the chat. a range answered in the last minute, more than [MAX_RESENDS_PER_MINUTE] requests or
     * [MAX_RESEND] messages a minute, or more than [MAX_RESEND_ALL_CHATS] messages a minute of all
     * chats together are dropped, so the other side cannot keep this side sending. the resent
     * messages are not stored as unsent: after a restart the other side asks again
     */
    private suspend fun resend(chat: Chat, action: DecryptedMessageActionResend) {
        val record = chat.record
        val from = action.startSeqNo / 2
        val to = action.endSeqNo / 2
        val count = to.toLong() - from + 1
        val wanted = record.outgoing.filter { it.seq in from..to }
        if (count < 1 || count > MAX_RESEND || wanted.size.toLong() != count) return abort(chat, "cannot resend $from..$to")
        val now = System.currentTimeMillis()
        chat.resends.removeAll { now - it.at >= RESEND_WINDOW_MILLIS }
        if (chat.resends.any { it.from <= from && to <= it.to }) return log("chat ${record.id}: resend of $from..$to answered within a minute, dropped")
        if (chat.resends.size >= MAX_RESENDS_PER_MINUTE || chat.resends.sumOf { it.to - it.from + 1 } + count > MAX_RESEND) {
            return log("chat ${record.id}: resend of $from..$to over the limit, dropped")
        }
        val allowed = synchronized(allResends) {
            allResends.removeAll { now - it.at >= RESEND_WINDOW_MILLIS }
            (allResends.sumOf { it.to - it.from + 1L } + count <= MAX_RESEND_ALL_CHATS).also { if (it) allResends += Resend(now, from, to) }
        }
        if (!allowed) return log("chat ${record.id}: resend of $from..$to over the limit of all chats, dropped")
        chat.resends += Resend(now, from, to)
        wanted.forEach {
            it.sent = false
            it.encrypted = null
        }
        schedule(chat)
    }

    // receiving

    private suspend fun receive(message: TypeEncryptedMessage) {
        val (chatId, date, bytes, file) = when (message) {
            is EncryptedMessage -> Received(message.chatId, message.date, message.bytes, message.file)
            is EncryptedMessageService -> Received(message.chatId, message.date, message.bytes, null)
        }
        // a request() still adding its chat holds chatsLock
        val chat = byId[chatId] ?: chatsLock.withLock { byId[chatId] } ?: return log("chat $chatId: message for an unknown chat dropped")
        chat.lock.withLock { receive(chat, date, bytes, file) }
    }

    private suspend fun receive(chat: Chat, date: Int, bytes: ByteArray, file: TypeEncryptedFile?) {
        val record = chat.record
        val chatId = record.id
        if (record.state == SecretChatState.Waiting) return keepEarly(chat, date, bytes, file)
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
        if (accepted != null && key === accepted.key) switchKey(chat, accepted.key)
        if (key === record.key) {
            record.keyUses++
            if (record.held.isEmpty()) forgetOldKey(record)
        }
        val layer = try {
            DecryptedMessageLayer.decode(plain)
        } catch (_: TlDecodeException) {
            return legacy(chat, plain)
        }
        val fileBytes = (file as? EncryptedFile)?.toByteArray() ?: ByteArray(0)
        sequence(chat, layer, plain, date, fileBytes)
    }

    /**
     * keeps a message for a chat this side asked for that is not ready yet: in a difference the
     * encrypted messages come before the `updateEncryption` that makes it ready. at most [MAX_HELD]
     * messages ([MAX_HELD_BYTES]) are kept, later ones are dropped
     */
    private suspend fun keepEarly(chat: Chat, date: Int, bytes: ByteArray, file: TypeEncryptedFile?) {
        val record = chat.record
        val fileBytes = (file as? EncryptedFile)?.toByteArray() ?: ByteArray(0)
        if (record.early.size >= MAX_HELD || record.early.sumOf { it.bytes.size + it.file.size } + bytes.size + fileBytes.size > MAX_HELD_BYTES) {
            return log("chat ${record.id}: message before the chat is ready dropped, ${record.early.size} wait")
        }
        record.early += Early(date, bytes, fileBytes)
        save(chat)
    }

    private class Received(val chatId: Int, val date: Int, val bytes: ByteArray, val file: TypeEncryptedFile?) {
        operator fun component1() = chatId
        operator fun component2() = date
        operator fun component3() = bytes
        operator fun component4() = file
    }

    /** a layer 8 `decryptedMessageService` without sequence numbers: only its `notifyLayer` means anything */
    private suspend fun legacy(chat: Chat, plain: ByteArray) {
        val record = chat.record
        val message = try {
            TypeDecryptedMessage.decode(plain)
        } catch (_: TlDecodeException) {
            return log("chat ${record.id}: undecodable message dropped")
        }
        val action = (message as? DecryptedMessageService8)?.action as? DecryptedMessageActionNotifyLayer
            ?: return log("chat ${record.id}: message without a layer dropped")
        if (action.layer > record.peerLayer) {
            record.peerLayer = action.layer
            save(chat)
        }
    }

    /**
     * puts a decrypted message in its place of the sequence: repeated ones are dropped, the next one
     * and those held after it go to the app, one ahead of a gap is held and the gap asked for. a
     * gap over [MAX_GAP] or more than [MAX_HELD] messages ([MAX_HELD_BYTES]) held abort the chat,
     * https://core.telegram.org/api/end-to-end/seq_no. messages held only because the app keeps
     * failing on the next one do not: past the limit a new one is dropped and asked for again once
     * the app took the held ones
     */
    private suspend fun sequence(chat: Chat, layer: DecryptedMessageLayer, plain: ByteArray, date: Int, file: ByteArray) {
        val record = chat.record
        if (layer.randomBytes.size < MIN_RANDOM_BYTES) return log("chat ${record.id}: message with too few random bytes dropped")
        val x = record.xOut()
        // the other side's out_seq_no has the parity of this side's in_seq_no and the other way round
        if (layer.outSeqNo < 0 || layer.inSeqNo < 0 || layer.outSeqNo % 2 != 1 - x || layer.inSeqNo % 2 != x) {
            return abort(chat, "seq_no parity")
        }
        val seq = layer.outSeqNo / 2
        if (seq < record.inSeq || record.held.any { it.seq == seq }) return log("chat ${record.id}: repeated message $seq dropped")
        if (layer.layer > record.peerLayer) record.peerLayer = layer.layer
        // resend requests are answered at once, even across a gap, and only once
        val action = (layer.message as? DecryptedMessageService)?.action
        if (action is DecryptedMessageActionResend) {
            resend(chat, action)
            if (record.state != SecretChatState.Ready) return
        }
        // the bytes as received: decoding them again gives the same message, encoding it again could fail
        val payload = plain
        if (seq > record.inSeq) {
            // a gap nobody fills ends the chat instead of growing it, as telegram's apps do
            if (seq - record.inSeq > MAX_GAP) return abort(chat, "a gap of ${seq - record.inSeq} messages")
            val bytes = record.held.sumOf { it.payload.size + it.file.size } + payload.size + file.size
            if (record.held.size >= MAX_HELD || bytes > MAX_HELD_BYTES) {
                if (record.held.none { it.seq == record.inSeq }) return abort(chat, "${record.held.size + 1} messages held after a gap")
                // no gap: the app failed on the next one, so it gets another try first
                val before = record.inSeq
                drain(chat)
                if (record.state != SecretChatState.Ready) return
                if (record.inSeq == before) return log("chat ${record.id}: message $seq dropped, the app has not taken the ${record.held.size} held ones")
                return sequence(chat, layer, plain, date, file)
            }
        }
        // stored before the app hears of it: the acknowledgement never comes before the app could keep it
        record.held += Held(seq, randomIdOf(layer.message), date, payload, file)
        // the next one in order may still wait for the app, which failed on it before
        if (record.held.none { it.seq == record.inSeq }) {
            askForGap(chat)
            save(chat)
            return
        }
        save(chat)
        drain(chat)
    }

    /** gives the app the held messages that are next in order, each taken out once the app returned */
    private suspend fun drain(chat: Chat) {
        val record = chat.record
        while (record.state == SecretChatState.Ready) {
            val next = record.held.firstOrNull { it.seq == record.inSeq } ?: break
            if (!process(chat, next)) break
        }
        if (record.state != SecretChatState.Ready) return
        askForGap(chat)
        save(chat)
        rekeyIfDue(chat)
    }

    /** asks once per gap for the messages missing before the held ones */
    private suspend fun askForGap(chat: Chat) {
        val record = chat.record
        val first = record.held.filter { it.seq > record.inSeq }.minOfOrNull { it.seq }
        if (first == null) {
            record.resendFrom = -1
            return
        }
        // the next message is here, only the app has not taken it yet
        if (record.resendFrom == record.inSeq || record.held.any { it.seq == record.inSeq }) return
        record.resendFrom = record.inSeq
        val x = 1 - record.xOut()
        sendServiceQuietly(chat, DecryptedMessageActionResend(2 * record.inSeq + x, 2 * (first - 1) + x))
    }

    /**
     * the held message next in order: checks in_seq_no, tells the app, confirms own messages; false
     * if the app threw (the message stays held) or the chat ended
     */
    private suspend fun process(chat: Chat, held: Held): Boolean {
        val record = chat.record
        val layer = DecryptedMessageLayer.decode(held.payload)
        val peerIn = layer.inSeqNo / 2
        if (peerIn < record.peerInSeq || peerIn > record.outSeq) {
            abort(chat, "in_seq_no out of order")
            return false
        }
        val event = eventOf(record.id, layer.message, held)
        if (event != null && !emit(event)) return false
        record.held.remove(held)
        record.peerInSeq = peerIn
        record.inSeq++
        // what the other side received is confirmed, even if its send looked failed here
        record.outgoing.removeAll { it.seq < peerIn }
        when (val message = layer.message) {
            is DecryptedMessageService -> action(chat, message.action)
            is DecryptedMessageService8 -> action(chat, message.action)
            else -> Unit
        }
        return true
    }

    /** what the app hears of [message], null for nothing */
    private fun eventOf(chatId: Int, message: TypeDecryptedMessage, held: Held): SecretChatEvent? = when (message) {
        is DecryptedMessageService -> eventOf(chatId, message.action)
        is DecryptedMessageService8 -> eventOf(chatId, message.action)
        else -> normalized(message)?.let {
            val encryptedFile = if (held.file.isEmpty()) null else TypeEncryptedFile.decode(held.file)
            SecretChatEvent.NewMessage(chatId, held.randomId, held.date, it, encryptedFile)
        }
    }

    private fun eventOf(chatId: Int, action: TypeDecryptedMessageAction): SecretChatEvent? = when (action) {
        is DecryptedMessageActionSetMessageTTL -> SecretChatEvent.TtlChanged(chatId, action.ttlSeconds)
        is DecryptedMessageActionReadMessages -> SecretChatEvent.MessagesRead(chatId, action.randomIds)
        is DecryptedMessageActionDeleteMessages -> SecretChatEvent.MessagesDeleted(chatId, action.randomIds)
        is DecryptedMessageActionScreenshotMessages -> SecretChatEvent.ScreenshotTaken(chatId, action.randomIds)
        is DecryptedMessageActionFlushHistory -> SecretChatEvent.HistoryCleared(chatId)
        is DecryptedMessageActionTyping -> SecretChatEvent.Typing(chatId, action.action)
        else -> null
    }

    private suspend fun action(chat: Chat, action: TypeDecryptedMessageAction) {
        val record = chat.record
        when (action) {
            is DecryptedMessageActionSetMessageTTL -> record.ttl = action.ttlSeconds
            is DecryptedMessageActionNotifyLayer -> if (action.layer > record.peerLayer) record.peerLayer = action.layer
            is DecryptedMessageActionRequestKey -> requestKey(chat, action)
            is DecryptedMessageActionAcceptKey -> acceptKey(chat, action)
            is DecryptedMessageActionCommitKey -> commitKey(chat, action)
            is DecryptedMessageActionAbortKey -> if (record.rekey?.exchangeId == action.exchangeId) endRekey(chat)
            else -> Unit
        }
    }

    // re-keying, https://core.telegram.org/api/end-to-end/pfs. each step is stored in one write, the new stage with the message
    // that announces it: a crash between two writes would leave a stage the other side never hears of, or a sent commit without
    // the switch to its key, and no timeout ends either

    /** starts re-keying chat [chatId] now unless one is already running; it also starts by itself after 100 messages or a week */
    public suspend fun rekey(chatId: Int) {
        val chat = ready(chatId)
        chat.lock.withLock { if (checkReady(chat).rekey == null) startRekey(chat) }
    }

    /** re-keys once the key encrypted or decrypted more than 100 messages, or is a week old and was used */
    private suspend fun rekeyIfDue(chat: Chat) {
        val record = chat.record
        if (record.state != SecretChatState.Ready || record.rekey != null) return
        val old = now() - record.keySince >= REKEY_SECONDS
        if (record.keyUses > REKEY_MESSAGES || (old && record.keyUses > 0)) startRekey(chat)
    }

    private suspend fun startRekey(chat: Chat) {
        val record = chat.record
        val exchangeId = random.nextLong()
        val (a, gA) = SecretChatDh.newExponent(record.g, record.prime, ByteArray(0), random)
        record.rekey = Rekey(exchangeId, Rekey.REQUESTED, a, ByteArray(0), 0)
        sendServiceQuietly(chat, DecryptedMessageActionRequestKey(exchangeId, gA))
    }

    private suspend fun requestKey(chat: Chat, action: DecryptedMessageActionRequestKey) {
        val record = chat.record
        val current = record.rekey
        if (current != null) {
            if (current.stage == Rekey.ACCEPTED) return sendServiceQuietly(chat, DecryptedMessageActionAbortKey(action.exchangeId))
            // both asked at once: the smaller exchange_id gives way, equal ones both end, nothing is sent for either
            when {
                current.exchangeId > action.exchangeId -> return
                current.exchangeId == action.exchangeId -> return endRekey(chat)
                else -> endRekey(chat, save = false)
            }
        }
        val (b, gB) = SecretChatDh.newExponent(record.g, record.prime, ByteArray(0), random)
        val key = try {
            SecretChatDh.sharedKey(action.gA, b, record.prime)
        } catch (_: SecurityCheckException) {
            log("chat ${record.id}: re-keying g_a failed the checks")
            return sendServiceQuietly(chat, DecryptedMessageActionAbortKey(action.exchangeId))
        } finally {
            b.fill(0)
        }
        val fingerprint = SecretChatCrypto.keyFingerprint(key)
        record.rekey = Rekey(action.exchangeId, Rekey.ACCEPTED, ByteArray(0), key, fingerprint)
        sendServiceQuietly(chat, DecryptedMessageActionAcceptKey(action.exchangeId, gB, fingerprint))
    }

    private suspend fun acceptKey(chat: Chat, action: DecryptedMessageActionAcceptKey) {
        val record = chat.record
        val current = record.rekey
        if (current == null || current.stage != Rekey.REQUESTED || current.exchangeId != action.exchangeId) return
        val key = try {
            SecretChatDh.sharedKey(action.gB, current.exponent, record.prime)
        } catch (_: SecurityCheckException) {
            log("chat ${record.id}: re-keying g_b failed the checks")
            endRekey(chat, save = false)
            return sendServiceQuietly(chat, DecryptedMessageActionAbortKey(action.exchangeId))
        }
        val fingerprint = SecretChatCrypto.keyFingerprint(key)
        if (fingerprint != action.keyFingerprint) {
            key.fill(0)
            log("chat ${record.id}: re-keying fingerprint mismatch")
            endRekey(chat, save = false)
            return sendServiceQuietly(chat, DecryptedMessageActionAbortKey(action.exchangeId))
        }
        // the commit is the last message under the old key (encrypted as it is queued), everything after it uses the new one
        sendServiceQuietly(chat, DecryptedMessageActionCommitKey(action.exchangeId, fingerprint), save = false)
        if (record.state != SecretChatState.Ready) return key.fill(0)
        switchKey(chat, key)
    }

    private suspend fun commitKey(chat: Chat, action: DecryptedMessageActionCommitKey) {
        val record = chat.record
        val current = record.rekey
        if (current == null || current.stage != Rekey.ACCEPTED || current.exchangeId != action.exchangeId) return
        if (current.fingerprint != action.keyFingerprint) return abort(chat, "re-keying commit names another key")
        switchKey(chat, current.key, save = false)
        if (record.held.isEmpty()) forgetOldKey(record)
        // the other side drops the old key once something arrives under the new one
        sendServiceQuietly(chat, DecryptedMessageActionNoop)
    }

    /** the new [key] takes over, the old one stays until no message can need it; [save] as for [enqueue] */
    private suspend fun switchKey(chat: Chat, key: ByteArray, save: Boolean = true) {
        val record = chat.record
        record.oldKey.fill(0)
        record.oldKey = record.key
        record.oldFingerprint = record.fingerprint
        record.key = key
        record.fingerprint = SecretChatCrypto.keyFingerprint(key)
        record.keyUses = 0
        record.keySince = now()
        record.rekey?.exponent?.fill(0)
        record.rekey = null
        if (save) save(chat)
        log("chat ${record.id}: re-keyed")
    }

    private suspend fun endRekey(chat: Chat, save: Boolean = true) {
        val record = chat.record
        record.rekey?.let { it.exponent.fill(0); it.key.fill(0) }
        record.rekey = null
        if (save) save(chat)
    }

    private fun forgetOldKey(record: SecretChatRecord) {
        if (record.oldKey.isEmpty()) return
        record.oldKey.fill(0)
        record.oldKey = ByteArray(0)
        record.oldFingerprint = 0
    }

    internal companion object {
        /** random bytes sent: 31, 32 with the tl length byte, well over the 15 required */
        const val RANDOM_BYTES = 31

        /** "clients are required to check that there are at least 15 random bytes", https://core.telegram.org/constructor/decryptedMessageLayer */
        const val MIN_RANDOM_BYTES = 15

        /** "once a key has been used to decrypt and encrypt more than 100 messages" */
        const val REKEY_MESSAGES = 100

        /** "or has been in use for more than one week" */
        const val REKEY_SECONDS = 7 * 24 * 3600L

        /** sent messages kept for resends; a resend request for more is not answered */
        const val MAX_RESEND = 500

        /** sent messages the other side has not confirmed that are kept, the oldest sent ones go first */
        const val MAX_UNCONFIRMED = MAX_RESEND

        /** bytes of those messages */
        const val MAX_UNCONFIRMED_BYTES = 512 * 1024

        /** resend requests a chat answers in [RESEND_WINDOW_MILLIS] */
        const val MAX_RESENDS_PER_MINUTE = 5

        /** the window of the resend limits; a range answered within it is not answered again */
        const val RESEND_WINDOW_MILLIS = 60_000L

        /** messages resent in [RESEND_WINDOW_MILLIS] by all chats together */
        const val MAX_RESEND_ALL_CHATS = MAX_RESEND

        /** protocol replies (layer, resend requests, re-keying) waiting to go out; one more aborts the chat */
        const val MAX_UNSENT_REPLIES = 64

        /** messages missing before a received one that are asked for; more abort the chat */
        const val MAX_GAP = 1000

        /** messages held after a gap; one more aborts the chat (telegram's android app aborts at 5) */
        const val MAX_HELD = 32

        /** bytes of those messages */
        const val MAX_HELD_BYTES = 512 * 1024

        /** requests of other users waiting for [accept]; a new one pushes out the oldest */
        const val MAX_REQUESTED = 16

        /** requests of one user waiting for [accept]; a new one pushes out that user's oldest */
        const val MAX_REQUESTED_PER_USER = 3

        /** discarded chats kept; a new chat pushes out the oldest */
        const val MAX_DISCARDED = 100

        /** `g_a` is below the 2048-bit `p` */
        const val MAX_G_A_BYTES = 256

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
