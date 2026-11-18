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
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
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
 * in that minute, all chats together 500 messages a minute; it keeps at most 500 sent messages
 * (512 kib) the other side has not confirmed, and a reply the other side asks for while 600
 * messages wait to be sent aborts the chat;
 * at most 16 requests wait to be accepted (2 of one user; past 16 the oldest is declined), at most
 * 100 discarded chats are kept, and a `g_a` over 256 bytes is dropped. each chat sends
 * on its own, outside the locks, so one busy chat holds up neither the others nor the updates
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
     * the user's own accept and discard; [sending] lets one sender at a time go through the unsent
     * messages in order
     */
    private class Chat(val record: SecretChatRecord) {
        val lock = Mutex()
        val sending = Mutex()
        val scheduled = AtomicBoolean(false)

        /** resend requests answered in the last minute, under [lock] */
        val resends = ArrayDeque<Resend>()
    }

    private val random = SecureRandomSource()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    // adding and removing chats; also held over requestEncryption until its chat is added. never taken under a chat's lock
    private val chatsLock = Mutex()
    private val byId = ConcurrentHashMap<Int, Chat>()
    private val published = ConcurrentHashMap<Int, SecretChat>()
    @Volatile private var dh: DhParams? = null
    @Volatile private var loaded = false
    private val chatsFlow = MutableStateFlow<List<SecretChat>>(emptyList())

    // messages resent for resend requests in the last minute, over all chats: (time, count)
    private val resentEverywhere = ArrayDeque<Pair<Long, Int>>()

    /** every known chat, discarded ones included until [delete] */
    public val chats: StateFlow<List<SecretChat>> = chatsFlow.asStateFlow()

    /** chat [chatId], or null if unknown */
    public fun chat(chatId: Int): SecretChat? = chatsFlow.value.firstOrNull { it.id == chatId }

    /**
     * loads the stored chats, gives [onEvent] what it did not take before and sends what failed to
     * go out. with [updates] it follows its batches, pushed and from `updates.getDifference`: call
     * this before [UpdatesManager.start]. a log out (the client's `AuthorizationChanged` to no user)
     * clears the chats, their keys died with the authorization
     */
    public suspend fun start(updates: UpdatesManager? = null) {
        chatsLock.withLock {
            check(!loaded) { "already started" }
            for ((id, bytes) in storage.load()) {
                val record = try {
                    SecretChatRecord.decode(bytes)
                } catch (_: TlDecodeException) {
                    log("chat $id: unreadable stored state")
                    continue
                }
                byId[record.id] = Chat(record)
                published[record.id] = record.toChat()
            }
            chatsFlow.value = published.values.sortedBy { it.id }
            loaded = true
        }
        if (updates != null) {
            scope.launch(start = CoroutineStart.UNDISPATCHED) {
                updates.events.collect { event ->
                    if (event !is UpdateEvent.Batch) return@collect
                    // one batch that fails must not end the collector, and with it secret chats for the process
                    try {
                        handle(event.updates)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        log("a batch of updates failed: ${e::class.simpleName} ${e.message}")
                    }
                }
            }
        }
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            client.events.collect { if (it is ClientEvent.AuthorizationChanged && it.userId == null) clear() }
        }
        for (chat in byId.values.sortedBy { it.record.id }) {
            val unsent = chat.lock.withLock {
                val record = chat.record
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
            Chat(record).also { byId[record.id] = it }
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
     * the other side too with [deleteHistory]. its keys and kept messages are wiped and stored so
     * first, then the server is told; if that fails (offline, a server error) it is told again in
     * the background while this object runs. it stays in [chats] as [SecretChatState.Discarded]
     * until [delete]
     */
    public suspend fun discard(chatId: Int, deleteHistory: Boolean = false) {
        val chat = known(chatId) ?: return
        chat.lock.withLock {
            if (chat.record.state == SecretChatState.Discarded) return
            discarded(chat, deleteHistory)
        }
        try {
            client.invoke(DiscardEncryption(deleteHistory = deleteHistory, chatId = chatId))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (e is RpcException && e.errorMessage in CLOSED_ERRORS) return
            log("chat $chatId: discardEncryption failed, tried again later: ${e.message}")
            tellServerDiscarded(chatId, deleteHistory)
        }
    }

    // the server hears of a chat discarded here in the background, [immediately] or after a failed try, with a growing pause
    private fun tellServerDiscarded(chatId: Int, deleteHistory: Boolean, immediately: Boolean = false) {
        scope.launch {
            var pause = DISCARD_RETRY_MILLIS
            repeat(DISCARD_RETRIES) { attempt ->
                if (attempt > 0 || !immediately) {
                    delay(pause)
                    pause *= 2
                }
                try {
                    client.invoke(DiscardEncryption(deleteHistory = deleteHistory, chatId = chatId))
                    return@launch
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (e is RpcException && e.errorMessage in CLOSED_ERRORS) return@launch
                    log("chat $chatId: discardEncryption failed: ${e.message}")
                }
            }
        }
    }

    /** forgets chat [chatId] here, discarding it first if it is still open */
    public suspend fun delete(chatId: Int) {
        discard(chatId)
        chatsLock.withLock { byId[chatId]?.let { forgetLocked(it) } }
    }

    /** removes [chat] here and from the storage, its keys wiped; under [chatsLock] */
    private suspend fun forgetLocked(chat: Chat) {
        val id = chat.record.id
        if (byId[id] !== chat) return
        byId.remove(id)
        published.remove(id)
        chat.lock.withLock { chat.record.wipe() }
        storage.delete(id)
        chatsFlow.update { list -> list.filter { it.id != id } }
    }

    // past MAX_DISCARDED discarded chats the oldest are forgotten, so closed chats do not pile up as records and files
    private fun pruneDiscarded() {
        scope.launch {
            chatsLock.withLock {
                val discarded = byId.values.filter { it.record.state == SecretChatState.Discarded }
                if (discarded.size <= MAX_DISCARDED) return@withLock
                discarded.sortedWith(compareBy({ it.record.date }, { it.record.id })).take(discarded.size - MAX_DISCARDED).forEach { forgetLocked(it) }
            }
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

    /** sends the messages of every chat that failed to go out before, in order; throws the first failure */
    public suspend fun flush() {
        check(loaded) { "call start() first" }
        for (chat in byId.values.sortedBy { it.record.id }) {
            if (chat.lock.withLock { chat.record.state } == SecretChatState.Ready) deliverAll(chat, null)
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
                chat.lock.withLock { if (chat.record.state != SecretChatState.Discarded) discarded(chat, update.historyDeleted) }
            }
            else -> Unit
        }
    }

    /**
     * a request of the other side becomes a chat waiting for [accept], unless [MAX_REQUESTED_PER_USER]
     * of its user wait already or its `g_a` is longer than the 2048-bit `p` it must be below; past
     * [MAX_REQUESTED] waiting the oldest is declined,
     * https://core.telegram.org/api/end-to-end#sending-a-request
     */
    private suspend fun requested(request: EncryptedChatRequested) {
        if (request.adminId == client.userId) return
        if (request.gA.size > MAX_G_A_BYTES) return log("chat ${request.id}: request with a g_a of ${request.gA.size} bytes dropped")
        val chat = chatsLock.withLock {
            if (byId.containsKey(request.id)) return
            val waiting = byId.values.filter { it.record.state == SecretChatState.Requested }
            if (waiting.count { it.record.peerUserId == request.adminId } >= MAX_REQUESTED_PER_USER) {
                return log("chat ${request.id}: request dropped, $MAX_REQUESTED_PER_USER of user ${request.adminId} wait to be accepted")
            }
            // the oldest waiting request gives way: requests of a few users cannot keep out everyone else's
            if (waiting.size >= MAX_REQUESTED) waiting.minWith(compareBy({ it.record.date }, { it.record.id })).let { oldest ->
                log("chat ${oldest.record.id}: request declined, $MAX_REQUESTED wait to be accepted")
                forgetLocked(oldest)
                tellServerDiscarded(oldest.record.id, deleteHistory = false, immediately = true)
            }
            val record = SecretChatRecord(
                id = request.id, accessHash = request.accessHash, peerUserId = request.adminId, creator = false,
                state = SecretChatState.Requested, date = request.date, gA = request.gA,
            )
            Chat(record).also { byId[record.id] = it }
        }
        chat.lock.withLock { save(chat) }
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
    }

    private suspend fun discarded(chat: Chat, historyDeleted: Boolean) {
        val record = chat.record
        record.wipe()
        record.state = SecretChatState.Discarded
        record.historyDeleted = historyDeleted
        save(chat)
        emit(SecretChatEvent.ChatDiscarded(record.id, historyDeleted))
        pruneDiscarded()
    }

    /** ends the chat after a failed security check or a broken limit, as the docs require; the server hears of it in the background */
    private suspend fun abort(chat: Chat, reason: String) {
        val id = chat.record.id
        log("chat $id: aborted, $reason")
        discarded(chat, false)
        scope.launch {
            try {
                client.invoke(DiscardEncryption(chatId = id))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log("chat $id: discardEncryption failed: ${e.message}")
            }
        }
    }

    // sending

    /** the parity of this side's out_seq_no: 1 for the creator, https://core.telegram.org/api/end-to-end/seq_no */
    private fun SecretChatRecord.xOut() = if (creator) 1 else 0

    /**
     * gives [message] the next sequence numbers, encrypts it with the key in use and keeps it until
     * the other side confirms it; the oldest sent ones go past [MAX_UNCONFIRMED] or
     * [MAX_UNCONFIRMED_BYTES]. under the chat's lock
     */
    private suspend fun enqueue(chat: Chat, message: TypeDecryptedMessage, file: TypeInputEncryptedFile?, silent: Boolean, persist: Boolean = true): Outgoing {
        val record = chat.record
        val seq = record.outSeq++
        val x = record.xOut()
        val layer = DecryptedMessageLayer(random.bytes(RANDOM_BYTES), record.layer, 2 * record.inSeq + 1 - x, 2 * seq + x, message)
        val randomId = when (message) {
            is DecryptedMessage -> message.randomId
            is DecryptedMessageService -> message.randomId
            else -> random.nextLong()
        }
        val outgoing = Outgoing(seq, randomId, layer.toByteArray(), message is DecryptedMessageService, silent, file?.toByteArray() ?: ByteArray(0), sent = false)
        outgoing.encrypted = SecretChatCrypto.encrypt(record.key, outgoing.payload, record.creator, random)
        record.keyUses++
        record.outgoing += outgoing
        var bytes = record.outgoing.sumOf { it.payload.size + it.file.size }
        while (record.outgoing.size > MAX_UNCONFIRMED || bytes > MAX_UNCONFIRMED_BYTES) {
            val oldest = record.outgoing.firstOrNull { it.sent } ?: break
            record.outgoing.remove(oldest)
            bytes -= oldest.payload.size + oldest.file.size
        }
        if (persist) save(chat)
        return outgoing
    }

    private suspend fun sendService(chatId: Int, action: (SecretChatRecord) -> TypeDecryptedMessageAction) {
        val chat = ready(chatId)
        val outgoing = chat.lock.withLock { enqueue(chat, DecryptedMessageService(random.nextLong(), action(checkReady(chat))), null, false) }
        deliverAll(chat, outgoing)
        chat.lock.withLock { rekeyIfDue(chat) }
    }

    /** like [sendService] while handling updates: it goes out in the background, a failed send waits for the next one */
    private suspend fun sendServiceQuietly(chat: Chat, action: TypeDecryptedMessageAction, persist: Boolean = true) {
        // what the other side makes this side answer cannot pile up while sends lag behind
        if (chat.record.outgoing.count { !it.sent } >= MAX_UNSENT) return abort(chat, "more than $MAX_UNSENT messages wait to be sent")
        enqueue(chat, DecryptedMessageService(random.nextLong(), action), null, false, persist)
        // the send takes the chat's lock, which the caller holds until it stored the record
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

    /** sends every unsent message of [chat] in order, the chat's lock released over each call; returns the answer for [target] */
    private suspend fun deliverAll(chat: Chat, target: Outgoing?): TypeSentEncryptedMessage? = chat.sending.withLock {
        var answer: TypeSentEncryptedMessage? = null
        // the sent marks are stored every SAVE_EVERY_SENT messages and at the end, not after each one;
        // a message sent again after a crash is a duplicate the other side drops by its seq_no
        var unsaved = 0
        try {
            while (true) {
                val (outgoing, request) = chat.lock.withLock { next(chat) } ?: break
                val result = try {
                    client.invoke(request)
                } catch (e: RpcException) {
                    if (e.errorMessage in CLOSED_ERRORS) chat.lock.withLock { if (chat.record.state != SecretChatState.Discarded) discarded(chat, false) }
                    if (e.errorMessage != RANDOM_ID_DUPLICATE) throw e
                    // sent before a crash, its mark was not stored yet
                    null
                }
                chat.lock.withLock {
                    outgoing.sent = true
                    unsaved++
                    // a resend refers to the stored file instead of the uploaded parts
                    val stored = ((result as? SentEncryptedFile)?.file as? EncryptedFile)
                    if (stored != null) outgoing.file = InputEncryptedFile(stored.id, stored.accessHash).toByteArray()
                    if (stored != null || outgoing === target || unsaved >= SAVE_EVERY_SENT) {
                        save(chat)
                        unsaved = 0
                    }
                }
                if (outgoing === target) answer = result
            }
        } finally {
            if (unsaved > 0) withContext(NonCancellable) { chat.lock.withLock { save(chat) } }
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
     * [MAX_RESEND] messages a minute are dropped, so the other side cannot keep this side sending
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
        // the limit per chat times many chats is still too much for one account
        val withinBudget = synchronized(resentEverywhere) {
            while (resentEverywhere.isNotEmpty() && now - resentEverywhere.first().first >= RESEND_WINDOW_MILLIS) resentEverywhere.removeFirst()
            (resentEverywhere.sumOf { it.second } + count <= MAX_RESEND_ALL_CHATS).also { if (it) resentEverywhere.addLast(now to count.toInt()) }
        }
        if (!withinBudget) return log("chat ${record.id}: resend of $from..$to over the limit of all chats, dropped")
        chat.resends += Resend(now, from, to)
        wanted.forEach {
            it.sent = false
            it.encrypted = null
        }
        save(chat)
        schedule(chat)
    }

    // receiving

    private suspend fun receive(message: TypeEncryptedMessage) {
        val (chatId, date, bytes, file) = when (message) {
            is EncryptedMessage -> Received(message.chatId, message.date, message.bytes, message.file)
            is EncryptedMessageService -> Received(message.chatId, message.date, message.bytes, null)
        }
        val chat = byId[chatId] ?: return log("chat $chatId: message for an unknown chat dropped")
        chat.lock.withLock { receive(chat, date, bytes, file) }
    }

    private suspend fun receive(chat: Chat, date: Int, bytes: ByteArray, file: TypeEncryptedFile?) {
        val record = chat.record
        val chatId = record.id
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
        sequence(chat, layer, date, fileBytes)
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
     * https://core.telegram.org/api/end-to-end/seq_no
     */
    private suspend fun sequence(chat: Chat, layer: DecryptedMessageLayer, date: Int, file: ByteArray) {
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
        // a message that decodes may still not encode, e.g. text whose bad utf-8 grows past the tl limit
        val payload = try {
            layer.toByteArray()
        } catch (_: IllegalArgumentException) {
            return log("chat ${record.id}: message $seq that does not encode again dropped")
        }
        if (seq > record.inSeq) {
            // a gap nobody fills ends the chat instead of growing it, as telegram's apps do
            if (seq - record.inSeq > MAX_GAP) return abort(chat, "a gap of ${seq - record.inSeq} messages")
            val bytes = record.held.sumOf { it.payload.size + it.file.size } + payload.size + file.size
            // messages in order that only wait for the app (its onEvent failed) are no gap and get a larger limit
            val heldSeqs = record.held.mapTo(HashSet()) { it.seq }
            val gap = (record.inSeq until seq).any { it !in heldSeqs }
            when {
                gap && (record.held.size >= MAX_HELD || bytes > MAX_HELD_BYTES) -> return abort(chat, "${record.held.size + 1} messages held after a gap")
                !gap && (record.held.size >= MAX_UNDELIVERED || bytes > MAX_UNDELIVERED_BYTES) ->
                    return abort(chat, "${record.held.size + 1} messages the app did not take")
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

    // re-keying, https://core.telegram.org/api/end-to-end/pfs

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
        // stored in one write with the request it sends: a crash in between must not leave a re-keying nobody asked for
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
                else -> endRekey(chat)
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
        // one write with the answer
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
            endRekey(chat)
            return sendServiceQuietly(chat, DecryptedMessageActionAbortKey(action.exchangeId))
        }
        val fingerprint = SecretChatCrypto.keyFingerprint(key)
        if (fingerprint != action.keyFingerprint) {
            key.fill(0)
            log("chat ${record.id}: re-keying fingerprint mismatch")
            endRekey(chat)
            return sendServiceQuietly(chat, DecryptedMessageActionAbortKey(action.exchangeId))
        }
        // the commit is the last message under the old key (encrypted as it is queued), everything after it uses the new one.
        // both are stored in one write: a commit stored without the switch would leave the chat on a key the other side dropped
        sendServiceQuietly(chat, DecryptedMessageActionCommitKey(action.exchangeId, fingerprint), persist = false)
        switchKey(chat, key)
    }

    private suspend fun commitKey(chat: Chat, action: DecryptedMessageActionCommitKey) {
        val record = chat.record
        val current = record.rekey
        if (current == null || current.stage != Rekey.ACCEPTED || current.exchangeId != action.exchangeId) return
        if (current.fingerprint != action.keyFingerprint) return abort(chat, "re-keying commit names another key")
        switchKey(chat, current.key)
        if (record.held.isEmpty()) forgetOldKey(record)
        // the other side drops the old key once something arrives under the new one
        sendServiceQuietly(chat, DecryptedMessageActionNoop)
    }

    /** the new [key] takes over, the old one stays until no message can need it */
    private suspend fun switchKey(chat: Chat, key: ByteArray) {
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
        save(chat)
        log("chat ${record.id}: re-keyed")
    }

    private suspend fun endRekey(chat: Chat) {
        val record = chat.record
        record.rekey?.let { it.exponent.fill(0); it.key.fill(0) }
        record.rekey = null
        save(chat)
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

        /** sent messages kept for resends; a resend request for more is not answered */
        const val MAX_RESEND = 500

        /** sent messages the other side has not confirmed that are kept, the oldest sent ones go first */
        const val MAX_UNCONFIRMED = MAX_RESEND

        /** bytes of those messages */
        const val MAX_UNCONFIRMED_BYTES = 512 * 1024

        /** resend requests a chat answers in [RESEND_WINDOW_MILLIS] */
        const val MAX_RESENDS_PER_MINUTE = 5

        /** messages resent a minute for the resend requests of all chats together */
        const val MAX_RESEND_ALL_CHATS = MAX_RESEND

        /** unsent messages a chat keeps; a reply to the other side past it aborts the chat */
        const val MAX_UNSENT = MAX_RESEND + 100

        /** sent messages between two writes of a chat's record while its queue goes out */
        const val SAVE_EVERY_SENT = 32

        /** the error of a send whose random_id the server already has */
        const val RANDOM_ID_DUPLICATE = "RANDOM_ID_DUPLICATE"

        /** the window of the resend limits; a range answered within it is not answered again */
        const val RESEND_WINDOW_MILLIS = 60_000L

        /** messages missing before a received one that are asked for; more abort the chat */
        const val MAX_GAP = 1000

        /** messages held after a gap; one more aborts the chat (telegram's android app aborts at 5) */
        const val MAX_HELD = 32

        /** bytes of those messages */
        const val MAX_HELD_BYTES = 512 * 1024

        /** requests of other users waiting for [accept]; more are dropped */
        const val MAX_REQUESTED = 16

        /** requests of one user that wait to be accepted; another one of that user is dropped */
        const val MAX_REQUESTED_PER_USER = 2

        /** discarded chats kept until [delete]; past it the oldest discarded one is forgotten */
        const val MAX_DISCARDED = 100

        /** messages in order a chat keeps while the app's onEvent fails on them */
        const val MAX_UNDELIVERED = 1000

        /** bytes of [MAX_UNDELIVERED] */
        const val MAX_UNDELIVERED_BYTES = 8 * 1024 * 1024

        /** tries of a `messages.discardEncryption` that failed, after 5 s, 10 s, ... */
        const val DISCARD_RETRIES = 6
        const val DISCARD_RETRY_MILLIS = 5_000L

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
