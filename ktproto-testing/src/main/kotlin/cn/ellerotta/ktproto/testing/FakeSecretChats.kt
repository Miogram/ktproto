package cn.ellerotta.ktproto.testing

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
import cn.ellerotta.ktproto.api.types.EncryptedFileEmpty
import cn.ellerotta.ktproto.api.types.EncryptedMessage
import cn.ellerotta.ktproto.api.types.EncryptedMessageService
import cn.ellerotta.ktproto.api.types.InputEncryptedChat
import cn.ellerotta.ktproto.api.types.InputEncryptedFile
import cn.ellerotta.ktproto.api.types.InputEncryptedFileBigUploaded
import cn.ellerotta.ktproto.api.types.InputEncryptedFileEmpty
import cn.ellerotta.ktproto.api.types.InputEncryptedFileLocation
import cn.ellerotta.ktproto.api.types.InputEncryptedFileUploaded
import cn.ellerotta.ktproto.api.types.InputUser
import cn.ellerotta.ktproto.api.types.TypeEncryptedFile
import cn.ellerotta.ktproto.api.types.TypeEncryptedMessage
import cn.ellerotta.ktproto.api.types.TypeUpdate
import cn.ellerotta.ktproto.api.types.UpdateEncryptedChatTyping
import cn.ellerotta.ktproto.api.types.UpdateEncryptedMessagesRead
import cn.ellerotta.ktproto.api.types.UpdateEncryption
import cn.ellerotta.ktproto.api.types.UpdateNewEncryptedMessage
import cn.ellerotta.ktproto.api.types.Updates
import cn.ellerotta.ktproto.api.types.messages.DhConfig
import cn.ellerotta.ktproto.api.types.messages.DhConfigNotModified
import cn.ellerotta.ktproto.api.types.messages.SentEncryptedFile
import cn.ellerotta.ktproto.api.types.messages.SentEncryptedMessage
import cn.ellerotta.ktproto.api.types.storage.FilePartial
import cn.ellerotta.ktproto.api.types.upload.File
import cn.ellerotta.ktproto.crypto.DhChecks
import cn.ellerotta.ktproto.crypto.toFixedBytes
import cn.ellerotta.ktproto.tl.TlWriter
import kotlinx.coroutines.delay
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.random.Random

/**
 * the server side of secret chats, https://core.telegram.org/api/end-to-end, for the accounts of a
 * [FakeCluster]: `messages.getDhConfig` (the known safe prime with g = 3), requesting, accepting
 * and discarding chats, `messages.sendEncrypted`, `sendEncryptedService` and `sendEncryptedFile`
 * (uploaded parts become a stored file, an `inputEncryptedFile` forwards one, `upload.getFile` of an
 * `inputEncryptedFileLocation` serves it) relayed to the other side as
 * `updateNewEncryptedMessage` with the qts of its account, typing, read history and
 * `messages.receivedQueue`. like telegram the server never sees a key: it passes `g_a`, `g_b`, the
 * key fingerprint and the encrypted bytes along. updates go to the connections of the other
 * account's keys; what no connection takes waits for its `updates.getDifference`, which also lists
 * the encrypted messages after the qts it passes. errors as on telegram: `CHAT_ID_INVALID`,
 * `ENCRYPTION_DECLINED`, `ENCRYPTION_ALREADY_ACCEPTED`, `ENCRYPTION_ALREADY_DECLINED`,
 * `USER_ID_INVALID`, `DH_G_A_INVALID`
 */
public class FakeSecretChats internal constructor(
    private val servers: List<FakeTelegramServer>,
    private val account: (authKeyId: Long) -> Long?,
    private val keysOf: (userId: Long) -> Set<Long>,
    private val uploaded: (fileId: Long, parts: Int) -> ByteArray?,
) : QtsBox {
    private enum class State { Waiting, Ready, Discarded }

    private class Chat(
        val id: Int,
        val accessHash: Long,
        val adminId: Long,
        val participantId: Long,
        val date: Int,
        val gA: ByteArray,
    ) {
        @Volatile var state = State.Waiting
        @Volatile var historyDeleted = false
    }

    private class Box {
        var qts = 0
        val messages = ArrayList<Pair<Int, TypeEncryptedMessage>>()
        val missed = ArrayList<TypeUpdate>()
    }

    private class StoredFile(val file: EncryptedFile, val bytes: ByteArray)

    private val peers = ConcurrentHashMap<Long, FakeSecretPeer>()

    /**
     * user [userId] as a simulated secret chat client without a connection, for tests of an app
     * that runs one client: it requests, accepts, sends and reads like a second account would,
     * see [FakeSecretPeer]
     */
    public fun peer(userId: Long): FakeSecretPeer = peers.getOrPut(userId) { FakeSecretPeer(this, userId) }

    internal fun close() {
        peers.values.forEach { it.close() }
    }

    private val lock = Any()
    private val chats = HashMap<Int, Chat>()
    private val files = HashMap<Long, StoredFile>()
    private val boxes = HashMap<Long, Box>()
    private val random = Random(7)

    /** `g` of `messages.getDhConfig` */
    public val g: Int = 3

    /** `p` of `messages.getDhConfig`, the published safe prime */
    public val prime: ByteArray = DhChecks.KNOWN_SAFE_PRIME.toFixedBytes(256)

    /** `version` of `messages.getDhConfig`; a request with it gets `messages.dhConfigNotModified` */
    @Volatile public var dhVersion: Int = 1

    /** `p` sent instead of [prime] while set, for tests of the client's checks */
    @Volatile public var dhPrimeOverride: ByteArray? = null

    /** the `max_qts` of every `messages.receivedQueue`, in order */
    public val receivedQueues: MutableList<Int> = CopyOnWriteArrayList()

    /** every encrypted message relayed, in order: chat id, sender and the bytes as sent */
    public val relayed: MutableList<Relayed> = CopyOnWriteArrayList()

    /** an encrypted message the server relayed from [fromUserId] in chat [chatId] */
    public class Relayed(public val chatId: Int, public val fromUserId: Long, public val randomId: Long, public val bytes: ByteArray, public val service: Boolean)

    /** encrypted messages to drop instead of relaying while it returns true, for tests of gaps */
    @Volatile public var dropRelay: (Relayed) -> Boolean = { false }

    /** milliseconds the server takes before relaying and answering an encrypted message, for tests of a slow chat */
    @Volatile public var sendDelayMillis: (Relayed) -> Long = { 0L }

    /**
     * the chat id the next `messages.requestEncryption` answers with, as a lying server would: no
     * chat is made and nobody hears of it; cleared once used
     */
    @Volatile public var requestAnswerChatId: Int? = null

    private fun now() = (System.currentTimeMillis() / 1000).toInt()

    /** the chat ids the server knows */
    public fun chatIds(): List<Int> = synchronized(lock) { chats.keys.sorted() }

    /** true if chat [chatId] is discarded */
    public fun isDiscarded(chatId: Int): Boolean = synchronized(lock) { chats[chatId]?.state == State.Discarded }

    /** the encrypted bytes of the stored file [fileId], as uploaded */
    public fun fileBytes(fileId: Long): ByteArray? = synchronized(lock) { files[fileId]?.bytes?.copyOf() }

    /** stores [bytes] as an encrypted file on dc [dcId], as `messages.sendEncryptedFile` does with uploaded parts */
    public fun storeFile(bytes: ByteArray, keyFingerprint: Int, dcId: Int): EncryptedFile = synchronized(lock) {
        var id: Long
        do id = random.nextLong(1, Long.MAX_VALUE) while (files.containsKey(id))
        EncryptedFile(id, random.nextLong(), bytes.size.toLong(), dcId, keyFingerprint).also { files[id] = StoredFile(it, bytes.copyOf()) }
    }

    /** the qts of user [userId]'s box */
    public fun qtsOf(userId: Long): Int = synchronized(lock) { boxes[userId]?.qts ?: 0 }

    /** encrypted messages waiting for user [userId], not acknowledged yet */
    public fun pending(userId: Long): Int = synchronized(lock) { boxes[userId]?.messages?.size ?: 0 }

    override fun qts(authKeyId: Long): Int = account(authKeyId)?.let { qtsOf(it) } ?: 0

    override fun since(authKeyId: Long, qts: Int): Triple<List<TypeEncryptedMessage>, List<TypeUpdate>, Int> {
        val user = account(authKeyId) ?: return Triple(emptyList(), emptyList(), 0)
        return synchronized(lock) {
            val box = boxes.getOrPut(user) { Box() }
            box.messages.removeAll { it.first <= qts }
            val missed = box.missed.toList()
            box.missed.clear()
            Triple(box.messages.map { it.second }, missed, box.qts)
        }
    }

    /** the other member of [chat] */
    private fun Chat.other(userId: Long) = if (userId == adminId) participantId else adminId

    /** an update for user [userId] at once on its connections, or for its next difference; a simulated peer takes it directly */
    private suspend fun deliver(userId: Long, update: TypeUpdate) {
        peers[userId]?.let { return it.take(update) }
        val pushed = Updates(listOf(update), emptyList(), emptyList(), now(), 0)
        val keys = keysOf(userId)
        var reached = 0
        for (server in servers) reached += server.pushTo(keys, pushed)
        // chat changes also wait for the next difference, a push into a closing connection is lost
        if (update is UpdateEncryption || (reached == 0 && update !is UpdateNewEncryptedMessage)) {
            synchronized(lock) { boxes.getOrPut(userId) { Box() }.missed += update }
        }
    }

    /** relays [message] to user [userId] with the next qts of its box */
    private suspend fun relay(userId: Long, message: TypeEncryptedMessage) {
        peers[userId]?.let { return it.take(UpdateNewEncryptedMessage(message, 0)) }
        val qts = synchronized(lock) {
            val box = boxes.getOrPut(userId) { Box() }
            box.qts += 1
            box.messages += box.qts to message
            box.qts
        }
        deliver(userId, UpdateNewEncryptedMessage(message, qts))
    }

    /** relays [item] once more to the other side of its chat, with a new qts, as a server repeating itself would */
    public suspend fun relayAgain(item: Relayed) {
        val chat = synchronized(lock) { chats.getValue(item.chatId) }
        val date = now()
        val message = if (item.service) EncryptedMessageService(item.randomId, chat.id, date, item.bytes) else EncryptedMessage(item.randomId, chat.id, date, item.bytes, EncryptedFileEmpty)
        relay(chat.other(item.fromUserId), message)
    }

    private fun raw(write: TlWriter.() -> Unit) = FakeAnswer.Raw(TlWriter().apply(write).toByteArray())

    /** the chat [peer] names for [user], null if it does not exist for it (`CHAT_ID_INVALID`) */
    private fun chatOf(peer: InputEncryptedChat, user: Long): Chat? = synchronized(lock) {
        chats[peer.chatId]?.takeIf { it.accessHash == peer.accessHash && (user == it.adminId || user == it.participantId) }
    }

    internal fun install(server: FakeTelegramServer) {
        val rpc = server.rpc
        rpc.on(GetDhConfig.CONSTRUCTOR_ID) { request ->
            val call = GetDhConfig.decode(request)
            account(authKeyId) ?: return@on FakeAnswer.Error(401, "AUTH_KEY_UNREGISTERED")
            val randomBytes = random.nextBytes(call.randomLength.coerceIn(0, 256))
            if (call.version == dhVersion && dhPrimeOverride == null) return@on FakeAnswer.Result(DhConfigNotModified(randomBytes))
            FakeAnswer.Result(DhConfig(g, dhPrimeOverride ?: prime, dhVersion, randomBytes))
        }
        rpc.on(RequestEncryption.CONSTRUCTOR_ID) { request ->
            val call = RequestEncryption.decode(request)
            val admin = account(authKeyId) ?: return@on FakeAnswer.Error(401, "AUTH_KEY_UNREGISTERED")
            val participant = (call.userId as? InputUser)?.userId ?: return@on FakeAnswer.Error(400, "USER_ID_INVALID")
            requestAs(admin, participant, call.gA)
        }
        rpc.on(AcceptEncryption.CONSTRUCTOR_ID) { request ->
            val call = AcceptEncryption.decode(request)
            val user = account(authKeyId) ?: return@on FakeAnswer.Error(401, "AUTH_KEY_UNREGISTERED")
            acceptAs(user, call.peer, call.gB, call.keyFingerprint)
        }
        rpc.on(DiscardEncryption.CONSTRUCTOR_ID) { request ->
            val call = DiscardEncryption.decode(request)
            val user = account(authKeyId) ?: return@on FakeAnswer.Error(401, "AUTH_KEY_UNREGISTERED")
            discardAs(user, call.chatId, call.deleteHistory)
        }
        rpc.on(SendEncrypted.CONSTRUCTOR_ID) { request ->
            val call = SendEncrypted.decode(request)
            send(call.peer, call.randomId, call.data, service = false)
        }
        rpc.on(SendEncryptedService.CONSTRUCTOR_ID) { request ->
            val call = SendEncryptedService.decode(request)
            send(call.peer, call.randomId, call.data, service = true)
        }
        rpc.on(SendEncryptedFile.CONSTRUCTOR_ID) { request ->
            val call = SendEncryptedFile.decode(request)
            val file = when (val input = call.file) {
                is InputEncryptedFileEmpty -> null
                is InputEncryptedFile -> synchronized(lock) { files[input.id]?.file?.takeIf { it.accessHash == input.accessHash } }
                    ?: return@on FakeAnswer.Error(400, "FILE_ID_INVALID")
                is InputEncryptedFileUploaded -> {
                    val bytes = uploaded(input.id, input.parts) ?: return@on FakeAnswer.Error(400, "FILE_PARTS_INVALID")
                    if (md5Hex(bytes) != input.md5Checksum) return@on FakeAnswer.Error(400, "MD5_CHECKSUM_INVALID")
                    if (bytes.size % 16 != 0) return@on FakeAnswer.Error(400, "FILE_PARTS_INVALID")
                    storeFile(bytes, input.keyFingerprint, server.dcId)
                }
                is InputEncryptedFileBigUploaded -> {
                    val bytes = uploaded(input.id, input.parts) ?: return@on FakeAnswer.Error(400, "FILE_PARTS_INVALID")
                    if (bytes.size % 16 != 0) return@on FakeAnswer.Error(400, "FILE_PARTS_INVALID")
                    storeFile(bytes, input.keyFingerprint, server.dcId)
                }
            }
            send(call.peer, call.randomId, call.data, service = false, file)
        }
        rpc.on(SetEncryptedTyping.CONSTRUCTOR_ID) { request ->
            val call = SetEncryptedTyping.decode(request)
            val user = account(authKeyId) ?: return@on FakeAnswer.Error(401, "AUTH_KEY_UNREGISTERED")
            typingAs(user, call.peer, call.typing)
        }
        rpc.on(ReadEncryptedHistory.CONSTRUCTOR_ID) { request ->
            val call = ReadEncryptedHistory.decode(request)
            val user = account(authKeyId) ?: return@on FakeAnswer.Error(401, "AUTH_KEY_UNREGISTERED")
            readAs(user, call.peer, call.maxDate)
        }
        rpc.on(ReceivedQueue.CONSTRUCTOR_ID) { request ->
            val call = ReceivedQueue.decode(request)
            val user = account(authKeyId) ?: return@on FakeAnswer.Error(401, "AUTH_KEY_UNREGISTERED")
            receivedQueues += call.maxQts
            val acknowledged = synchronized(lock) {
                val box = boxes.getOrPut(user) { Box() }
                val done = box.messages.filter { it.first <= call.maxQts }
                box.messages.removeAll(done)
                done.map { (it.second as? EncryptedMessage)?.randomId ?: (it.second as EncryptedMessageService).randomId }
            }
            raw { writeVector(acknowledged) { writeLong(it) } }
        }
    }

    /** relays an encrypted message of the caller in [peer]'s chat to the other side */
    private suspend fun FakeCall.send(peer: InputEncryptedChat, randomId: Long, data: ByteArray, service: Boolean, file: TypeEncryptedFile? = null): FakeAnswer {
        val user = account(authKeyId) ?: return FakeAnswer.Error(401, "AUTH_KEY_UNREGISTERED")
        return sendAs(user, peer, randomId, data, service, file)
    }

    // what the rpc handlers do for a user, shared with the simulated peers

    internal suspend fun requestAs(admin: Long, participant: Long, gA: ByteArray): FakeAnswer {
        if (participant == admin) return FakeAnswer.Error(400, "USER_ID_INVALID")
        if (gA.size != 256) return FakeAnswer.Error(400, "DH_G_A_INVALID")
        requestAnswerChatId?.let { id ->
            requestAnswerChatId = null
            return FakeAnswer.Result(EncryptedChatWaiting(id, synchronized(lock) { random.nextLong() }, now(), admin, participant))
        }
        return FakeAnswer.Result(request(admin, participant, gA))
    }

    /**
     * sends user [participant] an `encryptedChatRequested` of user [admin] with [gA] as given,
     * without the checks of `messages.requestEncryption`, as a hostile server could; returns the chat id
     */
    public suspend fun forgeRequest(admin: Long, participant: Long, gA: ByteArray): Int = request(admin, participant, gA).id

    private suspend fun request(admin: Long, participant: Long, gA: ByteArray): EncryptedChatWaiting {
        val chat = synchronized(lock) {
            var id: Int
            do id = random.nextInt(1, Int.MAX_VALUE) while (chats.containsKey(id))
            Chat(id, random.nextLong(), admin, participant, now(), gA).also { chats[id] = it }
        }
        deliver(participant, UpdateEncryption(EncryptedChatRequested(id = chat.id, accessHash = chat.accessHash, date = chat.date, adminId = admin, participantId = participant, gA = chat.gA), now()))
        return EncryptedChatWaiting(chat.id, chat.accessHash, chat.date, admin, participant)
    }

    internal suspend fun acceptAs(user: Long, peer: InputEncryptedChat, gB: ByteArray, keyFingerprint: Long): FakeAnswer {
        val chat = chatOf(peer, user) ?: return CHAT_ID_INVALID
        val error = synchronized(lock) {
            when {
                user != chat.participantId -> CHAT_ID_INVALID
                chat.state == State.Ready -> FakeAnswer.Error(400, "ENCRYPTION_ALREADY_ACCEPTED")
                chat.state == State.Discarded -> FakeAnswer.Error(400, "ENCRYPTION_ALREADY_DECLINED")
                gB.size != 256 -> FakeAnswer.Error(400, "DH_G_B_INVALID")
                else -> {
                    chat.state = State.Ready
                    null
                }
            }
        }
        if (error != null) return error
        deliver(chat.adminId, UpdateEncryption(EncryptedChat(chat.id, chat.accessHash, chat.date, chat.adminId, chat.participantId, gB, keyFingerprint), now()))
        return FakeAnswer.Result(EncryptedChat(chat.id, chat.accessHash, chat.date, chat.adminId, chat.participantId, chat.gA, keyFingerprint))
    }

    internal suspend fun discardAs(user: Long, chatId: Int, deleteHistory: Boolean): FakeAnswer {
        val chat = synchronized(lock) { chats[chatId]?.takeIf { user == it.adminId || user == it.participantId } } ?: return CHAT_ID_INVALID
        val wasOpen = synchronized(lock) {
            (chat.state != State.Discarded).also {
                chat.state = State.Discarded
                chat.historyDeleted = deleteHistory
            }
        }
        if (!wasOpen) return FakeAnswer.Error(400, "ENCRYPTION_ALREADY_DECLINED")
        deliver(chat.other(user), UpdateEncryption(EncryptedChatDiscarded(historyDeleted = deleteHistory, id = chat.id), now()))
        return raw { writeBool(true) }
    }

    internal suspend fun typingAs(user: Long, peer: InputEncryptedChat, typing: Boolean): FakeAnswer {
        val chat = chatOf(peer, user) ?: return CHAT_ID_INVALID
        if (typing) deliver(chat.other(user), UpdateEncryptedChatTyping(chat.id))
        return raw { writeBool(true) }
    }

    internal suspend fun readAs(user: Long, peer: InputEncryptedChat, maxDate: Int): FakeAnswer {
        val chat = chatOf(peer, user) ?: return CHAT_ID_INVALID
        deliver(chat.other(user), UpdateEncryptedMessagesRead(chat.id, maxDate, now()))
        return raw { writeBool(true) }
    }

    internal suspend fun sendAs(user: Long, peer: InputEncryptedChat, randomId: Long, data: ByteArray, service: Boolean, file: TypeEncryptedFile?): FakeAnswer {
        val chat = chatOf(peer, user) ?: return CHAT_ID_INVALID
        when (chat.state) {
            State.Discarded -> return FakeAnswer.Error(400, "ENCRYPTION_DECLINED")
            State.Waiting -> return CHAT_ID_INVALID
            State.Ready -> Unit
        }
        if (data.isEmpty() || data.size % 16 != 8) return FakeAnswer.Error(400, "DATA_INVALID")
        val date = now()
        val item = Relayed(chat.id, user, randomId, data, service)
        sendDelayMillis(item).takeIf { it > 0 }?.let { delay(it) }
        relayed += item
        if (!dropRelay(item)) {
            val message = if (service) EncryptedMessageService(randomId, chat.id, date, data) else EncryptedMessage(randomId, chat.id, date, data, file ?: EncryptedFileEmpty)
            relay(chat.other(user), message)
        }
        return FakeAnswer.Result(if (file != null) SentEncryptedFile(date, file) else SentEncryptedMessage(date))
    }

    /** `upload.getFile` of an `inputEncryptedFileLocation`, with the rules of other files */
    internal fun FakeCall.download(location: InputEncryptedFileLocation, offset: Long, limit: Int, precise: Boolean): FakeAnswer {
        account(authKeyId) ?: return FakeAnswer.Error(401, "AUTH_KEY_UNREGISTERED")
        val stored = synchronized(lock) { files[location.id]?.takeIf { it.file.accessHash == location.accessHash } }
            ?: return FakeAnswer.Error(400, "LOCATION_INVALID")
        if (server.dcId != stored.file.dcId) return FakeAnswer.Error(303, "FILE_MIGRATE_${stored.file.dcId}")
        fileRangeError(offset, limit, precise)?.let { return FakeAnswer.Error(400, it) }
        val start = minOf(offset, stored.bytes.size.toLong()).toInt()
        val end = minOf(start + limit, stored.bytes.size)
        return FakeAnswer.Result(File(type = FilePartial, mtime = 0, bytes = stored.bytes.copyOfRange(start, end)))
    }

    private fun md5Hex(bytes: ByteArray) = MessageDigest.getInstance("MD5").digest(bytes).joinToString("") { "%02x".format(it) }

    private companion object {
        val CHAT_ID_INVALID = FakeAnswer.Error(400, "CHAT_ID_INVALID")
    }
}
