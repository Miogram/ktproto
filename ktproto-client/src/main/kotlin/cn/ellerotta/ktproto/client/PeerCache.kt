package cn.ellerotta.ktproto.client

import cn.ellerotta.ktproto.api.types.Channel
import cn.ellerotta.ktproto.api.types.ChannelForbidden
import cn.ellerotta.ktproto.api.types.Community
import cn.ellerotta.ktproto.api.types.CommunityForbidden
import cn.ellerotta.ktproto.api.types.InputChannel
import cn.ellerotta.ktproto.api.types.InputChannelFromMessage
import cn.ellerotta.ktproto.api.types.InputPeerChannel
import cn.ellerotta.ktproto.api.types.InputPeerChannelFromMessage
import cn.ellerotta.ktproto.api.types.InputPeerChat
import cn.ellerotta.ktproto.api.types.InputPeerSelf
import cn.ellerotta.ktproto.api.types.InputPeerUser
import cn.ellerotta.ktproto.api.types.InputPeerUserFromMessage
import cn.ellerotta.ktproto.api.types.InputUser
import cn.ellerotta.ktproto.api.types.InputUserFromMessage
import cn.ellerotta.ktproto.api.types.InputUserSelf
import cn.ellerotta.ktproto.api.types.Message
import cn.ellerotta.ktproto.api.types.MessageActionChatAddUser
import cn.ellerotta.ktproto.api.types.MessageActionChatCreate
import cn.ellerotta.ktproto.api.types.MessageActionChatDeleteUser
import cn.ellerotta.ktproto.api.types.MessageEntityMentionName
import cn.ellerotta.ktproto.api.types.MessageMediaContact
import cn.ellerotta.ktproto.api.types.MessageReplyHeader
import cn.ellerotta.ktproto.api.types.MessageService
import cn.ellerotta.ktproto.api.types.PeerChannel
import cn.ellerotta.ktproto.api.types.PeerChat
import cn.ellerotta.ktproto.api.types.PeerUser
import cn.ellerotta.ktproto.api.types.TypeChat
import cn.ellerotta.ktproto.api.types.TypeInputChannel
import cn.ellerotta.ktproto.api.types.TypeInputPeer
import cn.ellerotta.ktproto.api.types.TypeInputUser
import cn.ellerotta.ktproto.api.types.TypeMessage
import cn.ellerotta.ktproto.api.types.TypePeer
import cn.ellerotta.ktproto.api.types.TypeUpdate
import cn.ellerotta.ktproto.api.types.TypeUser
import cn.ellerotta.ktproto.api.types.UpdateEditChannelMessage
import cn.ellerotta.ktproto.api.types.UpdateEditMessage
import cn.ellerotta.ktproto.api.types.UpdateNewChannelMessage
import cn.ellerotta.ktproto.api.types.UpdateNewMessage
import cn.ellerotta.ktproto.api.types.Updates
import cn.ellerotta.ktproto.api.types.UpdatesCombined
import cn.ellerotta.ktproto.api.types.User
import cn.ellerotta.ktproto.api.types.WithChats
import cn.ellerotta.ktproto.api.types.WithMessages
import cn.ellerotta.ktproto.api.types.WithUsers
import cn.ellerotta.ktproto.api.types.auth.Authorization
import cn.ellerotta.ktproto.tl.TlDecodeException
import cn.ellerotta.ktproto.tl.TlFunction
import cn.ellerotta.ktproto.tl.TlReader
import cn.ellerotta.ktproto.tl.TlWriter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel as SignalChannel
import kotlinx.coroutines.delay
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import javax.crypto.SecretKey

/**
 * the access hashes of the users and channels the account has seen, to build `InputPeer`,
 * `InputUser` and `InputChannel` values without keeping a map in the app, see
 * https://core.telegram.org/api/peers
 *
 * it learns from every result of the home dc that has `users`, `chats` or `messages`, from
 * [updates] when given (otherwise from the pushed updates), and from [remember]. a
 * [min](https://core.telegram.org/api/min) user or channel never replaces a full access hash; a
 * peer only known as min is addressed through a message that names it (sender, forward, mention
 * by name and the rest: `inputPeerUserFromMessage`, `inputPeerChannelFromMessage`), or not at all;
 * a min user's photo downloads with its min access hash ([photoPeer]). the cache belongs to
 * the logged in account: it is cleared when the user logs out or another user logs in, and saved
 * to [storage] at most once a second and on [close]. [updates] counts a short message from a user
 * or channel kept here with its full access hash as complete, also right after a cold start
 *
 * ```
 * val peers = PeerCache(client, FilePeerStorage(file), updatesManager)
 * peers.start() // before updatesManager.start()
 * val peer = peers.inputPeer(dialog.peer) ?: return
 * ```
 */
public class PeerCache(
    private val client: TelegramClient,
    private val storage: PeerStorage = InMemoryPeerStorage(),
    private val updates: UpdatesManager? = null,
) {
    /** a user or channel; [min] while only min constructors were seen */
    private class Entry(val channel: Boolean, val id: Long) {
        var accessHash: Long? = null
        var minHash = false
        var min = true
        var phone: String? = null
        var usernames: List<String> = emptyList()
        var context: Context? = null

        val fullHash: Long? get() = accessHash?.takeIf { !minHash }
    }

    /** message [msgId] in chat [peer] that mentions a peer */
    private data class Context(val peer: TypePeer, val msgId: Int)

    private val lock = Any()
    private val users = Peers()
    private val channels = Peers()
    private val byUsername = HashMap<String, Entry>()
    private val byPhone = HashMap<String, Entry>()
    private var owner: Long? = null

    /**
     * users or channels, at most [MAX_PEERS] each: the one used longest ago goes, with its usernames and phone,
     * so a server that names ever new peers cannot grow the cache, saved whole, without bound
     */
    private inner class Peers : LinkedHashMap<Long, Entry>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, Entry>): Boolean {
            if (size <= MAX_PEERS) return false
            val entry = eldest.value
            entry.phone?.let { if (byPhone[it] === entry) byPhone.remove(it) }
            entry.usernames.forEach { if (byUsername[it] === entry) byUsername.remove(it) }
            changed = true
            return true
        }
    }

    private var version = 0L
    private var savedVersion = 0L
    private var changed = false

    private val dirty = SignalChannel<Unit>(SignalChannel.CONFLATED)
    private val listener: (TlFunction<*>, Any?) -> Unit = { _, result -> learn(result) }
    private var scope: CoroutineScope? = null

    /**
     * loads the saved peers and starts learning; start it before the [UpdatesManager] so no
     * update is missed. what [PeerStorage.load] throws is thrown here with nothing started, so a
     * later call loads the peers again instead of an empty cache replacing them
     */
    public suspend fun start() {
        check(scope == null) { "already started" }
        val saved = storage.load()?.let(::decode)
        synchronized(lock) {
            if (saved != null) restore(saved)
        }
        val started = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        scope = started
        client.resultListeners += listener
        started.launch(start = CoroutineStart.UNDISPATCHED) {
            client.events.collect { if (it is ClientEvent.AuthorizationChanged) loggedIn(it.userId) }
        }
        val manager = updates
        if (manager != null) {
            manager.knownPeer = ::knows
            started.launch(start = CoroutineStart.UNDISPATCHED) { manager.events.collect { learn(it) } }
        } else {
            started.launch(start = CoroutineStart.UNDISPATCHED) { client.updates().collect { learn(it) } }
        }
        started.launch {
            while (true) {
                dirty.receive()
                var wait = SAVE_INTERVAL
                while (!saved()) {
                    delay(wait)
                    wait = minOf(wait * 2, MAX_SAVE_RETRY)
                }
                delay(SAVE_INTERVAL)
            }
        }
    }

    /** stops learning and saves the peers */
    public suspend fun close() {
        client.resultListeners -= listener
        updates?.knownPeer = null
        val started = scope ?: return
        started.coroutineContext.job.cancelAndJoin()
        if (synchronized(lock) { version != savedVersion }) saved()
    }

    // a storage that takes no write now (a full disk, a busy key store) keeps the peers saved before; they are learned from the
    // answers all the same and saved again later, never the end of the cache
    private suspend fun saved(): Boolean = try {
        persist()
        true
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        client.config.logger?.log("the peers could not be saved: $e")
        false
    }

    /** whether [peer], a user or channel, is kept with its full access hash and not only from min constructors */
    internal fun knows(peer: TypePeer): Boolean = synchronized(lock) {
        val entry = when (peer) {
            is PeerUser -> users[peer.userId]
            is PeerChannel -> channels[peer.channelId]
            is PeerChat -> null
        }
        entry != null && !entry.min && entry.fullHash != null
    }

    /** the input peer of [peer]: `inputPeerSelf` for the own user, null if no usable access hash is known */
    public fun inputPeer(peer: TypePeer): TypeInputPeer? = synchronized(lock) {
        val self = currentOwner() ?: return null
        inputPeer(peer, self)
    }

    /** the input user of [userId]: `inputUserSelf` for the own user, null if no usable access hash is known */
    public fun inputUser(userId: Long): TypeInputUser? = synchronized(lock) {
        val self = currentOwner() ?: return null
        if (userId == self) return InputUserSelf
        val entry = users[userId] ?: return null
        entry.fullHash?.let { return InputUser(userId, it) }
        val context = entry.context ?: return null
        directPeer(context.peer, self)?.let { InputUserFromMessage(it, context.msgId, userId) }
    }

    /** the input channel of [channelId], null if no usable access hash is known */
    public fun inputChannel(channelId: Long): TypeInputChannel? = synchronized(lock) {
        val self = currentOwner() ?: return null
        val entry = channels[channelId] ?: return null
        entry.fullHash?.let { return InputChannel(channelId, it) }
        val context = entry.context ?: return null
        directPeer(context.peer, self)?.let { InputChannelFromMessage(it, context.msgId, channelId) }
    }

    /**
     * the input peer to download [peer]'s profile photo with (`inputPeerPhotoFileLocation`): a
     * user known only as min by its own min access hash, which telegram accepts there and nowhere
     * else (https://core.telegram.org/constructor/user), else
     * [inputPeer]; null if neither is known
     */
    public fun photoPeer(peer: TypePeer): TypeInputPeer? = synchronized(lock) {
        val self = currentOwner() ?: return null
        val min = (peer as? PeerUser)?.takeIf { it.userId != self }?.let { users[it.userId] }?.takeIf { it.fullHash == null }
        min?.accessHash?.let { InputPeerUser(min.id, it) } ?: inputPeer(peer, self)
    }

    private fun inputPeer(peer: TypePeer, self: Long): TypeInputPeer? = when (peer) {
        is PeerChat -> InputPeerChat(peer.chatId)
        is PeerUser -> userPeer(peer.userId, self)
        is PeerChannel -> channelPeer(peer.channelId)
    }

    /** the user or channel with the active [username] (case-insensitive, `@` optional), as seen in a full constructor */
    public fun inputPeerByUsername(username: String): TypeInputPeer? = synchronized(lock) {
        val self = currentOwner() ?: return null
        val entry = byUsername[normalizeUsername(username)] ?: return null
        if (entry.channel) channelPeer(entry.id) else userPeer(entry.id, self)
    }

    /** the user with [phone] (digits only are compared), as seen in a full constructor */
    public fun inputUserByPhone(phone: String): TypeInputUser? {
        val id = synchronized(lock) {
            if (currentOwner() == null) return null
            byPhone[normalizePhone(phone)]?.id ?: return null
        }
        return inputUser(id)
    }

    /**
     * adds peers the cache cannot see by itself, e.g. results of a client other than the one it
     * follows; [messages] tell where min peers were seen. ignored while logged out
     */
    public fun remember(users: List<TypeUser>, chats: List<TypeChat>, messages: List<TypeMessage> = emptyList()) {
        val self = client.userId ?: return
        update(self) {
            users.forEach(::rememberUser)
            chats.forEach(::rememberChat)
            messages.forEach(::rememberContext)
        }
    }

    /**
     * the account the cache answers for; a different logged in user means the entries are not
     * theirs. a cache that has no owner yet (nothing saved, no result learned since the client
     * read its session) holds no entries and answers for the logged in user, so the own chat works
     * before the first result arrives
     */
    private fun currentOwner(): Long? {
        val current = client.userId
        return when {
            owner == null -> current
            current != null && current != owner -> null
            else -> owner
        }
    }

    private fun learn(value: Any?) {
        val self = client.userId ?: return
        // a join, an invite and a payment wrap their updates
        carriedUpdates(value)?.let { return learn(it) }
        when (value) {
            is UpdateEvent.Batch -> update(self) {
                value.users.forEach(::rememberUser)
                value.chats.forEach(::rememberChat)
                value.updates.forEach(::rememberUpdate)
            }
            is UpdateEvent.ChannelResync -> update(self) {
                value.users.forEach(::rememberUser)
                value.chats.forEach(::rememberChat)
                value.messages.forEach(::rememberContext)
            }
            is Authorization -> update(self) { rememberUser(value.user) }
            is List<*> -> update(self) {
                value.forEach { item ->
                    if (item is TypeUser) rememberUser(item)
                    if (item is TypeChat) rememberChat(item)
                }
            }
            else -> update(self) {
                (value as? WithUsers)?.users?.forEach(::rememberUser)
                (value as? WithChats)?.chats?.forEach(::rememberChat)
                (value as? WithMessages)?.messages?.forEach(::rememberContext)
                (value as? Updates)?.updates?.forEach(::rememberUpdate)
                (value as? UpdatesCombined)?.updates?.forEach(::rememberUpdate)
            }
        }
    }

    private fun loggedIn(userId: Long?) {
        synchronized(lock) {
            if (userId != null && userId == owner) return
            reset(userId)
            changed = true
            markChanged()
        }
    }

    /** runs [block] for account [self] under the lock and schedules a save if anything changed */
    private inline fun update(self: Long, block: () -> Unit) {
        synchronized(lock) {
            if (self != owner) {
                reset(self)
                changed = true
            }
            block()
            markChanged()
        }
    }

    private fun markChanged() {
        if (!changed) return
        changed = false
        version += 1
        dirty.trySend(Unit)
    }

    private fun reset(newOwner: Long?) {
        users.clear()
        channels.clear()
        byUsername.clear()
        byPhone.clear()
        owner = newOwner
    }

    private fun userPeer(userId: Long, self: Long): TypeInputPeer? {
        if (userId == self) return InputPeerSelf
        val entry = users[userId] ?: return null
        entry.fullHash?.let { return InputPeerUser(userId, it) }
        val context = entry.context ?: return null
        return directPeer(context.peer, self)?.let { InputPeerUserFromMessage(it, context.msgId, userId) }
    }

    private fun channelPeer(channelId: Long): TypeInputPeer? {
        val entry = channels[channelId] ?: return null
        entry.fullHash?.let { return InputPeerChannel(channelId, it) }
        val self = owner ?: return null
        val context = entry.context ?: return null
        return directPeer(context.peer, self)?.let { InputPeerChannelFromMessage(it, context.msgId, channelId) }
    }

    /** the input peer of a chat a message was seen in, only with a full access hash */
    private fun directPeer(peer: TypePeer, self: Long): TypeInputPeer? = when (peer) {
        is PeerChat -> InputPeerChat(peer.chatId)
        is PeerUser -> if (peer.userId == self) InputPeerSelf else users[peer.userId]?.fullHash?.let { InputPeerUser(peer.userId, it) }
        is PeerChannel -> channels[peer.channelId]?.fullHash?.let { InputPeerChannel(peer.channelId, it) }
    }

    private fun rememberUser(user: TypeUser) {
        if (user !is User) return
        val entry = users.getOrPut(user.id) { changed = true; Entry(channel = false, id = user.id) }
        // https://core.telegram.org/constructor/user: a min access hash only replaces a min one or none
        val phone = user.phone
        val minHash = user.min && (phone == null || phone.isNotEmpty())
        user.accessHash?.let { hash -> if (!minHash || entry.accessHash == null || entry.minHash) setHash(entry, hash, minHash) }
        if (!user.min || entry.min) {
            setMin(entry, user.min)
            setPhone(entry, user.phone?.let(::normalizePhone)?.ifEmpty { null })
            setUsernames(entry, usernamesOf(user.username, user.usernames?.filter { it.active }?.map { it.username }))
        }
    }

    private fun rememberChat(chat: TypeChat) {
        when (chat) {
            is Channel -> {
                val entry = channels.getOrPut(chat.id) { changed = true; Entry(channel = true, id = chat.id) }
                chat.accessHash?.let { hash -> if (!chat.min || entry.accessHash == null || entry.minHash) setHash(entry, hash, chat.min) }
                if (!chat.min || entry.min) {
                    setMin(entry, chat.min)
                    setUsernames(entry, usernamesOf(chat.username, chat.usernames?.filter { it.active }?.map { it.username }))
                }
            }
            is ChannelForbidden -> {
                val entry = channels.getOrPut(chat.id) { changed = true; Entry(channel = true, id = chat.id) }
                setHash(entry, chat.accessHash, minHash = false)
                setMin(entry, false)
            }
            // communities are addressed as InputChannel with their id (communities.*, inputNotifyCommunity)
            is Community -> {
                val entry = channels.getOrPut(chat.id) { changed = true; Entry(channel = true, id = chat.id) }
                chat.accessHash?.let { hash -> if (!chat.min || entry.accessHash == null || entry.minHash) setHash(entry, hash, chat.min) }
                if (!chat.min || entry.min) setMin(entry, chat.min)
            }
            is CommunityForbidden -> {
                val entry = channels.getOrPut(chat.id) { changed = true; Entry(channel = true, id = chat.id) }
                chat.accessHash?.let { setHash(entry, it, minHash = false) }
                setMin(entry, false)
            }
            else -> Unit
        }
    }

    private fun rememberUpdate(update: TypeUpdate) {
        when (update) {
            is UpdateNewMessage -> rememberContext(update.message)
            is UpdateNewChannelMessage -> rememberContext(update.message)
            is UpdateEditMessage -> rememberContext(update.message)
            is UpdateEditChannelMessage -> rememberContext(update.message)
            else -> Unit
        }
    }

    /**
     * remembers where peers without a full access hash were seen, see https://core.telegram.org/api/min:
     * every peer the message names: sender, via bot, forward and reply sources, mentioned users
     */
    private fun rememberContext(message: TypeMessage) {
        val (id, chat) = when (message) {
            is Message -> message.id to message.peerId
            is MessageService -> message.id to message.peerId
            else -> return
        }
        for (peer in mentioned(message)) {
            if (peer == chat) continue
            val entry = when (peer) {
                is PeerUser -> users[peer.userId]
                is PeerChannel -> channels[peer.channelId]
                else -> null
            } ?: continue
            if (entry.fullHash != null) continue
            val context = Context(chat, id)
            if (entry.context != context) {
                entry.context = context
                changed = true
            }
        }
    }

    /**
     * the peers [message] names: its sender, the forward's origin, the bot it came via, the replied
     * chat and the origin of a reply from another chat, users mentioned by name, a shared contact and
     * the users a service message adds or removes
     */
    private fun mentioned(message: TypeMessage): List<TypePeer> = buildList {
        when (message) {
            is Message -> {
                message.fromId?.let(::add)
                message.fwdFrom?.fromId?.let(::add)
                message.viaBotId?.let { add(PeerUser(it)) }
                (message.replyTo as? MessageReplyHeader)?.let { reply ->
                    reply.replyToPeerId?.let(::add)
                    reply.replyFrom?.fromId?.let(::add)
                }
                message.entities?.forEach { if (it is MessageEntityMentionName) add(PeerUser(it.userId)) }
                (message.media as? MessageMediaContact)?.userId?.takeIf { it != 0L }?.let { add(PeerUser(it)) }
            }
            is MessageService -> {
                message.fromId?.let(::add)
                when (val action = message.action) {
                    is MessageActionChatCreate -> action.users.forEach { add(PeerUser(it)) }
                    is MessageActionChatAddUser -> action.users.forEach { add(PeerUser(it)) }
                    is MessageActionChatDeleteUser -> add(PeerUser(action.userId))
                    else -> Unit
                }
            }
            else -> Unit
        }
    }

    private fun setHash(entry: Entry, hash: Long, minHash: Boolean) {
        if (entry.accessHash == hash && entry.minHash == minHash) return
        entry.accessHash = hash
        entry.minHash = minHash
        if (!minHash) entry.context = null
        changed = true
    }

    private fun setMin(entry: Entry, min: Boolean) {
        if (entry.min == min) return
        entry.min = min
        changed = true
    }

    private fun setPhone(entry: Entry, phone: String?) {
        if (entry.phone == phone) return
        entry.phone?.let { if (byPhone[it] === entry) byPhone.remove(it) }
        entry.phone = phone
        phone?.let { byPhone[it] = entry }
        changed = true
    }

    private fun setUsernames(entry: Entry, usernames: List<String>) {
        if (entry.usernames == usernames) return
        entry.usernames.forEach { if (byUsername[it] === entry) byUsername.remove(it) }
        entry.usernames = usernames
        usernames.forEach { byUsername[it] = entry }
        changed = true
    }

    private fun usernamesOf(main: String?, active: List<String>?): List<String> =
        (listOfNotNull(main) + active.orEmpty()).map(::normalizeUsername).filter { it.isNotEmpty() }.distinct()

    private fun normalizeUsername(username: String) = username.removePrefix("@").lowercase()

    private fun normalizePhone(phone: String) = phone.filter { it.isDigit() }

    private suspend fun persist() {
        val (bytes, saving) = synchronized(lock) { (if (owner == null) null else encode()) to version }
        if (bytes == null) storage.clear() else storage.save(bytes)
        synchronized(lock) { if (saving > savedVersion) savedVersion = saving }
    }

    private fun encode(): ByteArray {
        val w = TlWriter()
        w.writeInt(FORMAT_VERSION)
        w.writeLong(owner ?: 0L)
        w.writeBareVector((users.values + channels.values).toList()) { entry ->
            var flags = 0
            if (entry.channel) flags = flags or CHANNEL
            if (entry.accessHash != null) flags = flags or HAS_HASH
            if (entry.minHash) flags = flags or MIN_HASH
            if (entry.min) flags = flags or MIN
            if (entry.phone != null) flags = flags or HAS_PHONE
            if (entry.context != null) flags = flags or HAS_CONTEXT
            writeInt(flags)
            writeLong(entry.id)
            entry.accessHash?.let { writeLong(it) }
            entry.phone?.let { writeString(it) }
            writeBareVector(entry.usernames) { writeString(it) }
            entry.context?.let { context ->
                val (kind, id) = when (val peer = context.peer) {
                    is PeerUser -> PEER_USER to peer.userId
                    is PeerChat -> PEER_CHAT to peer.chatId
                    is PeerChannel -> PEER_CHANNEL to peer.channelId
                }
                writeInt(kind)
                writeLong(id)
                writeInt(context.msgId)
            }
        }
        return w.toByteArray()
    }

    private class Saved(val owner: Long, val entries: List<Entry>)

    private fun decode(bytes: ByteArray): Saved? = try {
        val r = TlReader(bytes)
        if (r.readInt() != FORMAT_VERSION) throw TlDecodeException("unsupported peer cache version")
        val owner = r.readLong()
        val entries = r.readBareVector {
            val flags = readInt()
            Entry(channel = flags and CHANNEL != 0, id = readLong()).apply {
                if (flags and HAS_HASH != 0) accessHash = readLong()
                minHash = flags and MIN_HASH != 0
                min = flags and MIN != 0
                if (flags and HAS_PHONE != 0) phone = readString()
                usernames = readBareVector { readString() }
                if (flags and HAS_CONTEXT != 0) {
                    val kind = readInt()
                    val peerId = readLong()
                    val peer = when (kind) {
                        PEER_USER -> PeerUser(peerId)
                        PEER_CHAT -> PeerChat(peerId)
                        PEER_CHANNEL -> PeerChannel(peerId)
                        else -> throw TlDecodeException("unknown peer kind $kind")
                    }
                    context = Context(peer, readInt())
                }
            }
        }
        if (r.remaining != 0) throw TlDecodeException("trailing bytes in the peer cache")
        Saved(owner, entries)
    } catch (_: TlDecodeException) {
        null
    }

    private fun restore(saved: Saved) {
        reset(saved.owner)
        for (entry in saved.entries) {
            (if (entry.channel) channels else users)[entry.id] = entry
            entry.usernames.forEach { byUsername[it] = entry }
            entry.phone?.let { byPhone[it] = entry }
        }
        savedVersion = version
    }

    private companion object {
        const val FORMAT_VERSION = 1
        const val SAVE_INTERVAL = 1_000L

        // the longest wait before peers the storage refused are saved again
        const val MAX_SAVE_RETRY = 60_000L

        // far more than an account sees in practice: 2 to 4 mib saved
        const val MAX_PEERS = 50_000

        const val CHANNEL = 1
        const val HAS_HASH = 2
        const val MIN_HASH = 4
        const val MIN = 8
        const val HAS_PHONE = 16
        const val HAS_CONTEXT = 32
        const val PEER_USER = 0
        const val PEER_CHAT = 1
        const val PEER_CHANNEL = 2
    }
}

/** persists the binary form of a [PeerCache]; implementations must be safe to call from any thread */
public interface PeerStorage {
    /** returns the stored bytes or null; throws if stored bytes cannot be read now but may be later (a busy key store) */
    public suspend fun load(): ByteArray?

    /** stores [bytes], replacing the previous ones */
    public suspend fun save(bytes: ByteArray)

    /** removes the stored bytes */
    public suspend fun clear()
}

/** keeps the peer cache in memory only */
public class InMemoryPeerStorage : PeerStorage {
    @Volatile private var bytes: ByteArray? = null

    override suspend fun load(): ByteArray? = bytes

    override suspend fun save(bytes: ByteArray) {
        this.bytes = bytes
    }

    override suspend fun clear() {
        bytes = null
    }
}

/** stores the peer cache in [file] in plaintext, written atomically; it holds access hashes, usernames and phone numbers */
public class FilePeerStorage(file: File) : PeerStorage {
    private val writer = AtomicFile(file)

    override suspend fun load(): ByteArray? = withContext(Dispatchers.IO) { writer.read() }

    override suspend fun save(bytes: ByteArray): Unit = writer.write(bytes)

    override suspend fun clear(): Unit = writer.delete()
}

/**
 * stores the peer cache in [file] encrypted with aes-256-gcm, its own key wrapped by [key], in the
 * format of [EncryptedSessionStorage]; a file that can never decrypt loads as an empty cache, any
 * other failure of the key is thrown and leaves the file, one of an older format is sealed again
 */
public class EncryptedPeerStorage(file: File, key: () -> SecretKey) : PeerStorage {
    private val writer = AtomicFile(file)
    private val envelope = GcmEnvelope(file.name, key)

    override suspend fun load(): ByteArray? = withContext(Dispatchers.IO) {
        val bytes = writer.read() ?: return@withContext null
        envelope.openReadable(bytes)?.also { if (!envelope.isCurrent(bytes)) writer.write(envelope.seal(it)) }
    }

    override suspend fun save(bytes: ByteArray): Unit = writer.write(envelope.seal(bytes))

    override suspend fun clear(): Unit = writer.delete()
}
