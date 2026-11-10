package cn.ellerotta.ktproto.testing

import cn.ellerotta.ktproto.api.types.EncryptedChat
import cn.ellerotta.ktproto.api.types.EncryptedChatDiscarded
import cn.ellerotta.ktproto.api.types.EncryptedChatRequested
import cn.ellerotta.ktproto.api.types.EncryptedChatWaiting
import cn.ellerotta.ktproto.api.types.EncryptedFile
import cn.ellerotta.ktproto.api.types.EncryptedMessage
import cn.ellerotta.ktproto.api.types.EncryptedMessageService
import cn.ellerotta.ktproto.api.types.InputEncryptedChat
import cn.ellerotta.ktproto.api.types.TypeEncryptedFile
import cn.ellerotta.ktproto.api.types.TypeUpdate
import cn.ellerotta.ktproto.api.types.UpdateEncryption
import cn.ellerotta.ktproto.api.types.UpdateNewEncryptedMessage
import cn.ellerotta.ktproto.crypto.AesIge
import cn.ellerotta.ktproto.crypto.SecretChatCrypto
import cn.ellerotta.ktproto.crypto.SecretChatDh
import cn.ellerotta.ktproto.crypto.SecretFileCrypto
import cn.ellerotta.ktproto.crypto.SecureRandomSource
import cn.ellerotta.ktproto.secret.LAYER
import cn.ellerotta.ktproto.secret.types.DecryptedMessage
import cn.ellerotta.ktproto.secret.types.DecryptedMessageActionAbortKey
import cn.ellerotta.ktproto.secret.types.DecryptedMessageActionAcceptKey
import cn.ellerotta.ktproto.secret.types.DecryptedMessageActionCommitKey
import cn.ellerotta.ktproto.secret.types.DecryptedMessageActionNoop
import cn.ellerotta.ktproto.secret.types.DecryptedMessageActionNotifyLayer
import cn.ellerotta.ktproto.secret.types.DecryptedMessageActionRequestKey
import cn.ellerotta.ktproto.secret.types.DecryptedMessageActionResend
import cn.ellerotta.ktproto.secret.types.DecryptedMessageLayer
import cn.ellerotta.ktproto.secret.types.DecryptedMessageService
import cn.ellerotta.ktproto.secret.types.TypeDecryptedMessage
import cn.ellerotta.ktproto.secret.types.TypeDecryptedMessageAction
import cn.ellerotta.ktproto.secret.types.TypeDecryptedMessageMedia
import cn.ellerotta.ktproto.secret.types.TypeMessageEntity
import cn.ellerotta.ktproto.tl.TlDecodeException
import cn.ellerotta.ktproto.tl.decode
import cn.ellerotta.ktproto.tl.toByteArray
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import java.util.concurrent.CopyOnWriteArrayList

/**
 * a simulated secret chat client of user [userId] on a [FakeCluster], without a connection: the
 * other side for tests of an app that runs only one client. it speaks the protocol of
 * https://core.telegram.org/api/end-to-end on its own (a second implementation next to
 * `SecretChats`): it requests chats ([requestChat]), accepts or declines requests
 * ([awaitRequest], [accept], [decline], or [autoAccept]), announces layer 144, sends text, media,
 * files and service actions ([sendText], [sendMessage], [sendFile], [sendAction]), shows what the
 * client sent, decrypted ([received], [next]), answers resend requests, holds messages after a
 * gap and asks for the missing ones, and re-keys ([rekey], and answers the client's re-keying).
 * [updates] lists the other updates it got, such as typing and read history. [skip] loses
 * messages for good and [confirms] off never confirms the client's, for tests of a hostile other side
 */
public class FakeSecretPeer internal constructor(private val server: FakeSecretChats, public val userId: Long) {
    private enum class State { Waiting, Requested, Ready, Discarded }

    private class Chat(val id: Int, val accessHash: Long, val otherUserId: Long, val creator: Boolean) {
        var state = State.Waiting
        var exponent = ByteArray(0)
        var gA = ByteArray(0)
        var key = ByteArray(0)
        var oldKey = ByteArray(0)
        var peerLayer = 46
        var inSeq = 0
        var outSeq = 0
        val sent = HashMap<Int, Sent>()
        val held = sortedMapOf<Int, Held>()
        var asked = -1
        /** the in_seq_no of its last message while [confirms] is off */
        var confirmedIn = 0
        var rekeyId = 0L
        var rekeyStage = 0
        var rekeyExponent = ByteArray(0)
        var rekeyKey = ByteArray(0)

        val peer get() = InputEncryptedChat(id, accessHash)
    }

    private class Sent(val randomId: Long, val payload: ByteArray, val service: Boolean)

    private class Held(val layer: DecryptedMessageLayer, val date: Int, val file: TypeEncryptedFile?)

    /** a message the client sent, decrypted: a `decryptedMessage` or a `decryptedMessageService` */
    public class Received(
        public val chatId: Int,
        public val randomId: Long,
        public val date: Int,
        public val message: TypeDecryptedMessage,
        public val file: TypeEncryptedFile?,
    ) {
        /** the text of a `decryptedMessage`, null for a service message */
        public val text: String? get() = (message as? DecryptedMessage)?.message

        /** the action of a `decryptedMessageService`, null otherwise */
        public val action: TypeDecryptedMessageAction? get() = (message as? DecryptedMessageService)?.action
    }

    private val lock = Mutex()
    private val chats = HashMap<Int, Chat>()
    private val random = SecureRandomSource()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val inbox = Channel<TypeUpdate>(Channel.UNLIMITED)
    private val arrivals = Channel<Received>(Channel.UNLIMITED)
    private val requests = Channel<Int>(Channel.UNLIMITED)

    /** every message the client sent and this peer decrypted, in order */
    public val received: MutableList<Received> = CopyOnWriteArrayList()

    /** the updates other than chats and messages, such as `updateEncryptedChatTyping` and `updateEncryptedMessagesRead` */
    public val updates: MutableList<TypeUpdate> = CopyOnWriteArrayList()

    /** accept every incoming request at once */
    @Volatile public var autoAccept: Boolean = false

    /**
     * false: the in_seq_no of this peer's messages stays where it was, so the client is never told
     * that its messages arrived and keeps them all for resends, as a hostile other side would
     */
    @Volatile public var confirms: Boolean = true

    init {
        scope.launch { for (update in inbox) lock.withLock { handle(update) } }
    }

    internal fun take(update: TypeUpdate) {
        inbox.trySend(update)
    }

    internal fun close() {
        scope.cancel()
    }

    private fun chat(chatId: Int): Chat = chats[chatId] ?: throw IllegalArgumentException("chat $chatId is unknown to user $userId")

    private fun ready(chatId: Int): Chat = chat(chatId).also { check(it.state == State.Ready) { "chat $chatId is not ready" } }

    /** true if chat [chatId] has its key */
    public suspend fun isReady(chatId: Int): Boolean = lock.withLock { chats[chatId]?.state == State.Ready }

    /** true if chat [chatId] was discarded by either side */
    public suspend fun isDiscarded(chatId: Int): Boolean = lock.withLock { chats[chatId]?.state == State.Discarded }

    /** the fingerprint of the key in use in chat [chatId] */
    public suspend fun keyFingerprint(chatId: Int): Long = lock.withLock { SecretChatCrypto.keyFingerprint(ready(chatId).key) }

    /** the layer the client announced in chat [chatId] */
    public suspend fun peerLayer(chatId: Int): Int = lock.withLock { chat(chatId).peerLayer }

    /** asks user [toUserId] (the app's account) for a chat; returns its id. it is ready once the client accepts */
    public suspend fun requestChat(toUserId: Long): Int = lock.withLock {
        val (a, gA) = SecretChatDh.newExponent(server.g, server.prime, ByteArray(0), random)
        // the chat exists before the client hears of it, so its acceptance finds it
        val answer = server.requestAs(userId, toUserId, gA)
        val waiting = (answer as? FakeAnswer.Result)?.value as? EncryptedChatWaiting ?: throw IllegalStateException("requestEncryption failed: $answer")
        chats[waiting.id] = Chat(waiting.id, waiting.accessHash, toUserId, creator = true).also { it.exponent = a }
        waiting.id
    }

    /** the id of the next chat the client asked this peer for */
    public suspend fun awaitRequest(timeoutMillis: Long = 10_000): Int = withTimeout(timeoutMillis) { requests.receive() }

    /** accepts the client's request [chatId] */
    public suspend fun accept(chatId: Int): Unit = lock.withLock { acceptLocked(chat(chatId)) }

    /** declines the client's request [chatId] */
    public suspend fun decline(chatId: Int) {
        discard(chatId)
    }

    /** closes chat [chatId] for both sides */
    public suspend fun discard(chatId: Int, deleteHistory: Boolean = false): Unit = lock.withLock {
        val chat = chat(chatId)
        server.discardAs(userId, chatId, deleteHistory)
        chat.state = State.Discarded
    }

    /** waits until chat [chatId] is ready */
    public suspend fun awaitReady(chatId: Int, timeoutMillis: Long = 10_000) {
        withTimeout(timeoutMillis) { while (!isReady(chatId)) kotlinx.coroutines.delay(10) }
    }

    /** sends [text] to chat [chatId]; returns its random id */
    public suspend fun sendText(chatId: Int, text: String, entities: List<TypeMessageEntity> = emptyList(), ttlSeconds: Int = 0, replyToRandomId: Long? = null): Long {
        val randomId = random.nextLong()
        sendMessage(chatId, DecryptedMessage(randomId = randomId, ttl = ttlSeconds, message = text, entities = entities.ifEmpty { null }, replyToRandomId = replyToRandomId))
        return randomId
    }

    /** sends [message] (with [file], a stored encrypted file, for media) to chat [chatId] */
    public suspend fun sendMessage(chatId: Int, message: DecryptedMessage, file: EncryptedFile? = null): Unit = lock.withLock {
        send(ready(chatId), message, service = false, file = file)
    }

    /**
     * sends [bytes] as a file of chat [chatId]: encrypted with a new key and iv and stored on the
     * server as `messages.sendEncryptedFile` would, with the media [media] builds from the key, iv
     * and size; returns the message's random id
     */
    public suspend fun sendFile(chatId: Int, bytes: ByteArray, media: (key: ByteArray, iv: ByteArray, size: Long) -> TypeDecryptedMessageMedia, text: String = ""): Long {
        val key = random.bytes(32)
        val iv = random.bytes(32)
        val padded = bytes.copyOf(SecretFileCrypto.paddedSize(bytes.size.toLong()).toInt())
        val file = server.storeFile(AesIge.encrypt(padded, key, iv), SecretFileCrypto.fingerprint(key, iv), DEFAULT_DC)
        val randomId = random.nextLong()
        sendMessage(chatId, DecryptedMessage(randomId = randomId, ttl = 0, message = text, media = media(key, iv, bytes.size.toLong())), file)
        return randomId
    }

    /** sends the service [action] to chat [chatId] (ttl, read, delete, screenshot, typing ...); returns its random id */
    public suspend fun sendAction(chatId: Int, action: TypeDecryptedMessageAction): Long = lock.withLock {
        val randomId = random.nextLong()
        send(ready(chatId), DecryptedMessageService(randomId, action), service = true, file = null)
        randomId
    }

    /** shows the client that this peer types (`updateEncryptedChatTyping`) */
    public suspend fun setTyping(chatId: Int) {
        val chat = lock.withLock { ready(chatId) }
        server.typingAs(userId, chat.peer, true)
    }

    /** marks the client's messages up to [maxDate] as read (`updateEncryptedMessagesRead`) */
    public suspend fun readHistory(chatId: Int, maxDate: Int) {
        val chat = lock.withLock { ready(chatId) }
        server.readAs(userId, chat.peer, maxDate)
    }

    /** starts re-keying chat [chatId] with `decryptedMessageActionRequestKey` */
    public suspend fun rekey(chatId: Int): Unit = lock.withLock {
        val chat = ready(chatId)
        check(chat.rekeyStage == 0) { "a re-keying is running" }
        startRekey(chat)
    }

    /**
     * loses this peer's next [count] messages in chat [chatId] for good: its sequence moves past
     * them and they are not kept for a resend, as messages a server dropped, for tests of gaps
     */
    public suspend fun skip(chatId: Int, count: Int): Unit = lock.withLock {
        ready(chatId).outSeq += count
    }

    /** the next message of the client that passes [filter] */
    public suspend fun next(timeoutMillis: Long = 10_000, filter: (Received) -> Boolean = { it.text != null }): Received = withTimeout(timeoutMillis) {
        var message = arrivals.receive()
        while (!filter(message)) message = arrivals.receive()
        message
    }

    /** the file of [message] decrypted with the key and iv of its media, cut to [size] */
    public fun downloadFile(file: EncryptedFile, key: ByteArray, iv: ByteArray, size: Long): ByteArray {
        check(SecretFileCrypto.fingerprint(key, iv) == file.keyFingerprint) { "the key does not match the file" }
        val bytes = server.fileBytes(file.id) ?: throw IllegalStateException("file ${file.id} is not stored")
        return AesIge.decrypt(bytes, key, iv).copyOf(size.toInt())
    }

    // protocol

    private suspend fun handle(update: TypeUpdate) {
        when (update) {
            is UpdateEncryption -> when (val chat = update.chat) {
                is EncryptedChatRequested -> {
                    if (chats.containsKey(chat.id)) return
                    chats[chat.id] = Chat(chat.id, chat.accessHash, chat.adminId, creator = false).also {
                        it.state = State.Requested
                        it.gA = chat.gA
                    }
                    requests.trySend(chat.id)
                    if (autoAccept) acceptLocked(chats.getValue(chat.id))
                }
                is EncryptedChat -> {
                    val own = chats[chat.id] ?: return
                    if (own.state != State.Waiting) return
                    val key = SecretChatDh.sharedKey(chat.gAOrB, own.exponent, server.prime)
                    check(SecretChatCrypto.keyFingerprint(key) == chat.keyFingerprint) { "the client's key fingerprint differs" }
                    ready(own, key)
                }
                is EncryptedChatDiscarded -> chats[chat.id]?.state = State.Discarded
                else -> Unit
            }
            is UpdateNewEncryptedMessage -> receive(update)
            else -> updates += update
        }
    }

    private suspend fun acceptLocked(chat: Chat) {
        check(chat.state == State.Requested) { "chat ${chat.id} is not a request" }
        val (b, gB) = SecretChatDh.newExponent(server.g, server.prime, ByteArray(0), random)
        val key = SecretChatDh.sharedKey(chat.gA, b, server.prime)
        val answer = server.acceptAs(userId, chat.peer, gB, SecretChatCrypto.keyFingerprint(key))
        check((answer as? FakeAnswer.Result)?.value is EncryptedChat) { "acceptEncryption failed: $answer" }
        ready(chat, key)
    }

    private suspend fun ready(chat: Chat, key: ByteArray) {
        chat.key = key
        chat.state = State.Ready
        send(chat, DecryptedMessageService(random.nextLong(), DecryptedMessageActionNotifyLayer(LAYER)), service = true, file = null)
    }

    private val Chat.xOut get() = if (creator) 1 else 0

    private suspend fun send(chat: Chat, message: TypeDecryptedMessage, service: Boolean, file: EncryptedFile?) {
        val seq = chat.outSeq++
        val inSeq = if (confirms) chat.inSeq.also { chat.confirmedIn = it } else chat.confirmedIn
        val layer = DecryptedMessageLayer(random.bytes(31), maxOf(73, minOf(LAYER, chat.peerLayer)), 2 * inSeq + 1 - chat.xOut, 2 * seq + chat.xOut, message)
        val payload = layer.toByteArray()
        val randomId = (message as? DecryptedMessage)?.randomId ?: (message as DecryptedMessageService).randomId
        chat.sent[seq] = Sent(randomId, payload, service)
        deliver(chat, randomId, payload, service, file)
    }

    private suspend fun deliver(chat: Chat, randomId: Long, payload: ByteArray, service: Boolean, file: EncryptedFile?) {
        val data = SecretChatCrypto.encrypt(chat.key, payload, chat.creator, random)
        val answer = server.sendAs(userId, chat.peer, randomId, data, service, file)
        check(answer is FakeAnswer.Result) { "sendEncrypted failed: $answer" }
    }

    private suspend fun receive(update: UpdateNewEncryptedMessage) {
        val message = update.message
        val chatId = when (message) {
            is EncryptedMessage -> message.chatId
            is EncryptedMessageService -> message.chatId
        }
        val date = when (message) {
            is EncryptedMessage -> message.date
            is EncryptedMessageService -> message.date
        }
        val bytes = when (message) {
            is EncryptedMessage -> message.bytes
            is EncryptedMessageService -> message.bytes
        }
        val file = (message as? EncryptedMessage)?.file?.takeIf { it is EncryptedFile }
        val chat = chats[chatId]?.takeIf { it.state == State.Ready } ?: return
        val fingerprint = SecretChatCrypto.fingerprintOf(bytes) ?: return
        val key = listOf(chat.key, chat.rekeyKey, chat.oldKey).firstOrNull { it.isNotEmpty() && SecretChatCrypto.keyFingerprint(it) == fingerprint } ?: return
        val plain = SecretChatCrypto.decrypt(key, bytes, fromCreator = !chat.creator) ?: return
        // a message under the key this side accepted: the client committed it
        if (key === chat.rekeyKey) switchKey(chat, key)
        val layer = try {
            DecryptedMessageLayer.decode(plain)
        } catch (_: TlDecodeException) {
            return
        }
        if (layer.layer > chat.peerLayer) chat.peerLayer = layer.layer
        val seq = layer.outSeqNo / 2
        if (seq < chat.inSeq || chat.held.containsKey(seq)) return
        val action = (layer.message as? DecryptedMessageService)?.action
        if (action is DecryptedMessageActionResend) {
            for (raw in action.startSeqNo / 2..action.endSeqNo / 2) {
                val sent = chat.sent[raw] ?: continue
                deliver(chat, sent.randomId, sent.payload, sent.service, null)
            }
        }
        chat.held[seq] = Held(layer, date, file)
        while (true) {
            val next = chat.held.remove(chat.inSeq) ?: break
            chat.inSeq++
            process(chat, next.layer, next.date, next.file)
        }
        if (chat.held.isNotEmpty() && chat.asked != chat.inSeq) {
            chat.asked = chat.inSeq
            val x = 1 - chat.xOut
            send(chat, DecryptedMessageService(random.nextLong(), DecryptedMessageActionResend(2 * chat.inSeq + x, 2 * (chat.held.firstKey() - 1) + x)), service = true, file = null)
        }
    }

    private suspend fun process(chat: Chat, layer: DecryptedMessageLayer, date: Int, file: TypeEncryptedFile?) {
        val message = layer.message
        val randomId = (message as? DecryptedMessage)?.randomId ?: (message as? DecryptedMessageService)?.randomId ?: 0
        val received = Received(chat.id, randomId, date, message, file)
        this.received += received
        arrivals.trySend(received)
        when (val action = (message as? DecryptedMessageService)?.action) {
            is DecryptedMessageActionNotifyLayer -> if (action.layer > chat.peerLayer) chat.peerLayer = action.layer
            is DecryptedMessageActionRequestKey -> requestKey(chat, action)
            is DecryptedMessageActionAcceptKey -> acceptKey(chat, action)
            is DecryptedMessageActionCommitKey -> if (chat.rekeyStage == ACCEPTED && chat.rekeyId == action.exchangeId) {
                switchKey(chat, chat.rekeyKey)
                send(chat, DecryptedMessageService(random.nextLong(), DecryptedMessageActionNoop), service = true, file = null)
            }
            is DecryptedMessageActionAbortKey -> if (chat.rekeyId == action.exchangeId) endRekey(chat)
            else -> Unit
        }
    }

    private suspend fun startRekey(chat: Chat) {
        val (a, gA) = SecretChatDh.newExponent(server.g, server.prime, ByteArray(0), random)
        chat.rekeyId = random.nextLong()
        chat.rekeyStage = REQUESTED
        chat.rekeyExponent = a
        send(chat, DecryptedMessageService(random.nextLong(), DecryptedMessageActionRequestKey(chat.rekeyId, gA)), service = true, file = null)
    }

    private suspend fun requestKey(chat: Chat, action: DecryptedMessageActionRequestKey) {
        if (chat.rekeyStage == ACCEPTED) {
            return send(chat, DecryptedMessageService(random.nextLong(), DecryptedMessageActionAbortKey(action.exchangeId)), service = true, file = null)
        }
        if (chat.rekeyStage == REQUESTED) {
            // the smaller exchange_id gives way, https://core.telegram.org/api/end-to-end/pfs#concurrent-re-keying
            if (chat.rekeyId > action.exchangeId) return
            val equal = chat.rekeyId == action.exchangeId
            endRekey(chat)
            if (equal) return
        }
        val (b, gB) = SecretChatDh.newExponent(server.g, server.prime, ByteArray(0), random)
        val key = SecretChatDh.sharedKey(action.gA, b, server.prime)
        chat.rekeyId = action.exchangeId
        chat.rekeyStage = ACCEPTED
        chat.rekeyKey = key
        send(chat, DecryptedMessageService(random.nextLong(), DecryptedMessageActionAcceptKey(action.exchangeId, gB, SecretChatCrypto.keyFingerprint(key))), service = true, file = null)
    }

    private suspend fun acceptKey(chat: Chat, action: DecryptedMessageActionAcceptKey) {
        if (chat.rekeyStage != REQUESTED || chat.rekeyId != action.exchangeId) return
        val key = SecretChatDh.sharedKey(action.gB, chat.rekeyExponent, server.prime)
        if (SecretChatCrypto.keyFingerprint(key) != action.keyFingerprint) {
            endRekey(chat)
            return send(chat, DecryptedMessageService(random.nextLong(), DecryptedMessageActionAbortKey(action.exchangeId)), service = true, file = null)
        }
        send(chat, DecryptedMessageService(random.nextLong(), DecryptedMessageActionCommitKey(action.exchangeId, action.keyFingerprint)), service = true, file = null)
        switchKey(chat, key)
    }

    private fun switchKey(chat: Chat, key: ByteArray) {
        chat.oldKey = chat.key
        chat.key = key
        endRekey(chat)
    }

    private fun endRekey(chat: Chat) {
        chat.rekeyId = 0
        chat.rekeyStage = 0
        chat.rekeyExponent = ByteArray(0)
        chat.rekeyKey = ByteArray(0)
    }

    private companion object {
        const val REQUESTED = 1
        const val ACCEPTED = 2
        const val DEFAULT_DC = 2
    }
}
