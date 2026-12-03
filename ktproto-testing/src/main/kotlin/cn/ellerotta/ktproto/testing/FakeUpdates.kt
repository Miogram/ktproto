package cn.ellerotta.ktproto.testing

import cn.ellerotta.ktproto.api.functions.channels.DeleteMessages as DeleteChannelMessages
import cn.ellerotta.ktproto.api.functions.channels.JoinChannel
import cn.ellerotta.ktproto.api.functions.messages.GetDialogs
import cn.ellerotta.ktproto.api.functions.messages.GetHistory
import cn.ellerotta.ktproto.api.functions.messages.ImportChatInvite
import cn.ellerotta.ktproto.api.functions.messages.ReadHistory
import cn.ellerotta.ktproto.api.functions.messages.SendMessage
import cn.ellerotta.ktproto.api.functions.updates.GetChannelDifference
import cn.ellerotta.ktproto.api.functions.updates.GetDifference
import cn.ellerotta.ktproto.api.functions.updates.GetState
import cn.ellerotta.ktproto.api.types.Channel
import cn.ellerotta.ktproto.api.types.ChatPhotoEmpty
import cn.ellerotta.ktproto.api.types.Dialog
import cn.ellerotta.ktproto.api.types.InputChannel
import cn.ellerotta.ktproto.api.types.InputPeerChannel
import cn.ellerotta.ktproto.api.types.InputPeerChannelFromMessage
import cn.ellerotta.ktproto.api.types.InputPeerChat
import cn.ellerotta.ktproto.api.types.InputPeerSelf
import cn.ellerotta.ktproto.api.types.InputPeerUser
import cn.ellerotta.ktproto.api.types.InputPeerUserFromMessage
import cn.ellerotta.ktproto.api.types.Message
import cn.ellerotta.ktproto.api.types.MessageActionChatAddUser
import cn.ellerotta.ktproto.api.types.MessageEntityMentionName
import cn.ellerotta.ktproto.api.types.MessageService
import cn.ellerotta.ktproto.api.types.PeerChannel
import cn.ellerotta.ktproto.api.types.PeerChat
import cn.ellerotta.ktproto.api.types.PeerNotifySettings
import cn.ellerotta.ktproto.api.types.PeerUser
import cn.ellerotta.ktproto.api.types.TypeEncryptedMessage
import cn.ellerotta.ktproto.api.types.TypeInputPeer
import cn.ellerotta.ktproto.api.types.TypeMessageEntity
import cn.ellerotta.ktproto.api.types.TypePeer
import cn.ellerotta.ktproto.api.types.TypeUpdate
import cn.ellerotta.ktproto.api.types.TypeUpdates
import cn.ellerotta.ktproto.api.types.UpdateChannel
import cn.ellerotta.ktproto.api.types.UpdateChannelTooLong
import cn.ellerotta.ktproto.api.types.UpdateDeleteChannelMessages
import cn.ellerotta.ktproto.api.types.UpdateDeleteMessages
import cn.ellerotta.ktproto.api.types.UpdateEditChannelMessage
import cn.ellerotta.ktproto.api.types.UpdateEditMessage
import cn.ellerotta.ktproto.api.types.UpdateNewChannelMessage
import cn.ellerotta.ktproto.api.types.UpdateNewMessage
import cn.ellerotta.ktproto.api.types.UpdatePtsChanged
import cn.ellerotta.ktproto.api.types.UpdateReadHistoryInbox
import cn.ellerotta.ktproto.api.types.UpdateShort
import cn.ellerotta.ktproto.api.types.UpdateShortMessage
import cn.ellerotta.ktproto.api.types.UpdateShortSentMessage
import cn.ellerotta.ktproto.api.types.Updates
import cn.ellerotta.ktproto.api.types.UpdatesTooLong
import cn.ellerotta.ktproto.api.types.User
import cn.ellerotta.ktproto.api.types.messages.AffectedMessages
import cn.ellerotta.ktproto.api.types.messages.ChatInviteJoinResultOk
import cn.ellerotta.ktproto.api.types.messages.ChatInviteJoinResultWebView
import cn.ellerotta.ktproto.api.types.messages.Dialogs
import cn.ellerotta.ktproto.api.types.messages.Messages
import cn.ellerotta.ktproto.api.types.messages.TypeChatInviteJoinResult
import cn.ellerotta.ktproto.api.types.updates.ChannelDifference
import cn.ellerotta.ktproto.api.types.updates.ChannelDifferenceEmpty
import cn.ellerotta.ktproto.api.types.updates.ChannelDifferenceTooLong
import cn.ellerotta.ktproto.api.types.updates.Difference
import cn.ellerotta.ktproto.api.types.updates.DifferenceEmpty
import cn.ellerotta.ktproto.api.types.updates.DifferenceSlice
import cn.ellerotta.ktproto.api.types.updates.DifferenceTooLong
import cn.ellerotta.ktproto.api.types.updates.State
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.delay

/**
 * the server side of https://core.telegram.org/api/updates for the account of a [FakeCluster]:
 * a common box with pts, qts and seq, and channels with their own pts. [message],
 * [channelMessage] and [deleteMessages] change the boxes and push the change to every connected
 * client; with `push = false` the client only learns about it through `updates.getDifference` or
 * `updates.getChannelDifference`, which is how tests make gaps. keys whose authorization was
 * revoked get their `401` error; other keys are not checked, so tests can read the boxes without a login
 */
public class FakeUpdates internal constructor(
    private val servers: List<FakeTelegramServer>,
    private val revoked: (authKeyId: Long) -> String? = { null },
    private val account: (authKeyId: Long) -> Long? = { null },
) {
    private class Event(val pts: Int, val count: Int, val update: TypeUpdate, val message: Message?)

    private class FakeChannel(val id: Long, val accessHash: Long, val title: String, val megagroup: Boolean = false) {
        var pts = 1
        val events = mutableListOf<Event>()
    }

    private val lock = Any()
    private val events = mutableListOf<Event>()
    private val channels = HashMap<Long, FakeChannel>()
    private val tooLongChannels = mutableListOf<UpdateChannelTooLong>()
    private var nextMessageId = 1

    /** pts of the common box */
    public var pts: Int = 1
        private set

    /** qts of the common box, for keys without a qts box of their own */
    public var qts: Int = 0
        private set

    /** the qts box of each key: the secret chats' encrypted messages, set by [FakeCluster] */
    internal var qtsBox: QtsBox? = null

    /** seq of the `updates` containers pushed so far */
    public var seq: Int = 0
        private set

    /** at most this many events per `updates.getDifference`, more make an `updates.differenceSlice` */
    @Volatile public var sliceSize: Int = 100

    /** a client further behind than this gets `updates.differenceTooLong` */
    @Volatile public var tooLongAfter: Int = 1000

    /** the `timeout` in seconds every channel difference carries, null for none */
    @Volatile public var channelDifferenceTimeout: Int? = null

    /** how long each `updates.getDifference` answer waits, for a slow catch up */
    @Volatile public var differenceDelayMillis: Long = 0

    /** how long each `updates.getChannelDifference` answer waits, for a slow channel catch up */
    @Volatile public var channelDifferenceDelayMillis: Long = 0

    /** every `updates.getDifference` request as `pts`, in order */
    public val differenceRequests: MutableList<Int> = CopyOnWriteArrayList()

    /** the `pts_total_limit` of every `updates.getDifference` request, null when it had none, in order */
    public val differenceTotalLimits: MutableList<Int?> = CopyOnWriteArrayList()

    /** when each `updates.getDifference` request came (`System.nanoTime` in ms), in order */
    public val differenceTimes: MutableList<Long> = CopyOnWriteArrayList()

    /** the next this many `updates.getDifference` requests get `updates.differenceTooLong`, whatever their pts */
    public val tooLongAnswers: AtomicInteger = AtomicInteger()

    /** errors `updates.getChannelDifference` of a channel gets while they are set, such as `500 PERSISTENT_TIMESTAMP_OUTDATED` */
    public val channelErrors: MutableMap<Long, FakeAnswer.Error> = ConcurrentHashMap()

    /** how many `updates.getState` requests were answered */
    public val stateRequests: AtomicInteger = AtomicInteger()

    /** every `updates.getChannelDifference` request as `channel id to pts`, in order */
    public val channelDifferenceRequests: MutableList<Pair<Long, Int>> = CopyOnWriteArrayList()

    /** when each `updates.getChannelDifference` request came as `channel id to System.nanoTime in ms`, in order */
    public val channelDifferenceTimes: MutableList<Pair<Long, Long>> = CopyOnWriteArrayList()

    /** invite link hashes `messages.importChatInvite` accepts, with the channel each joins */
    public val invites: MutableMap<String, Long> = ConcurrentHashMap()

    /** channels whose joins a guard bot checks first, with the bot's id: joins answer `messages.chatInviteJoinResultWebView` */
    public val joinGuards: MutableMap<Long, Long> = ConcurrentHashMap()

    private fun now() = (System.currentTimeMillis() / 1000).toInt()

    /** a user the fake messages come from, as a contact with a username and a phone number */
    public fun user(id: Long): User = User(id = id, accessHash = id * 3, firstName = "User", lastName = "$id", username = "user$id", phone = "4470000$id", contact = true)

    /**
     * user [id] as a [min](https://core.telegram.org/api/min) constructor, the way group members
     * arrive: its access hash only works for profile photos, the server rejects it everywhere else
     */
    public fun minUser(id: Long): User = User(min = true, id = id, accessHash = id * 5, firstName = "User")

    /** creates channel [id], known to clients through the `chats` of its updates */
    public fun channel(id: Long, title: String = "Channel $id"): Channel = synchronized(lock) {
        channels.getOrPut(id) { FakeChannel(id, id * 11, title) }.let(::channelOf)
    }

    /** pts of channel [id] */
    public fun channelPts(id: Long): Int = synchronized(lock) { channels.getValue(id).pts }

    private fun channelOf(channel: FakeChannel) = Channel(
        id = channel.id, accessHash = channel.accessHash, title = channel.title, photo = ChatPhotoEmpty, date = 0,
        broadcast = !channel.megagroup, megagroup = channel.megagroup,
    )

    /**
     * a new private message from [fromId] with [entities]; pushed as `updateShortMessage`, or as an `updates`
     * container with the next seq when [container] is set
     */
    public suspend fun message(fromId: Long, text: String, push: Boolean = true, container: Boolean = false, entities: List<TypeMessageEntity>? = null): Message {
        val (message, pushed) = synchronized(lock) {
            pts += 1
            val message = Message(id = nextMessageId++, fromId = PeerUser(fromId), peerId = PeerUser(fromId), date = now(), message = text, entities = entities)
            events += Event(pts, 1, UpdateNewMessage(message, pts, 1), message)
            val pushed: TypeUpdates = if (container) {
                seq += 1
                Updates(listOf(UpdateNewMessage(message, pts, 1)), listOf(user(fromId)), emptyList(), message.date, seq)
            } else {
                UpdateShortMessage(id = message.id, userId = fromId, message = text, pts = pts, ptsCount = 1, date = message.date, entities = entities)
            }
            message to pushed
        }
        last = pushed
        if (push) push(pushed)
        return message
    }

    /** deletes [ids] for the account, a common pts event without a message */
    public suspend fun deleteMessages(ids: List<Int>, push: Boolean = true) {
        val update = synchronized(lock) {
            pts += ids.size
            UpdateDeleteMessages(ids, pts, ids.size).also { events += Event(pts, ids.size, it, null) }
        }
        val pushed = UpdateShort(update, now())
        last = pushed
        if (push) push(pushed)
    }

    /**
     * [message] edited, a common pts event (`updateEditMessage`) that `updates.getDifference` lists
     * among its other updates; pushed in an `updates` container with [users], without a seq
     */
    public suspend fun editMessage(message: Message, users: List<User> = emptyList(), push: Boolean = true) {
        val pushed = synchronized(lock) {
            pts += 1
            val update = UpdateEditMessage(message, pts, 1)
            events += Event(pts, 1, update, null)
            Updates(listOf(update), users, emptyList(), now(), 0)
        }
        last = pushed
        if (push) push(pushed)
    }

    /** a new post in channel [channelId] (created on demand), pushed with the channel in `chats` */
    public suspend fun channelMessage(channelId: Long, text: String, push: Boolean = true): Message {
        val (message, pushed) = synchronized(lock) {
            val channel = channels.getOrPut(channelId) { FakeChannel(channelId, channelId * 11, "Channel $channelId") }
            channel.pts += 1
            val message = Message(id = channel.pts, peerId = PeerChannel(channelId), date = now(), message = text, post = true)
            channel.events += Event(channel.pts, 1, UpdateNewChannelMessage(message, channel.pts, 1), message)
            message to Updates(listOf(UpdateNewChannelMessage(message, channel.pts, 1)), emptyList(), listOf(channelOf(channel)), message.date, 0)
        }
        last = pushed
        if (push) push(pushed)
        return message
    }

    /** creates supergroup [id] (a megagroup channel) */
    public fun megagroup(id: Long, title: String = "Group $id"): Channel = synchronized(lock) {
        channels.getOrPut(id) { FakeChannel(id, id * 11, title, megagroup = true) }.let(::channelOf)
    }

    /**
     * a message from user [fromId] in supergroup [channelId] (created on demand) that mentions the
     * users [mentions] by name (`messageEntityMentionName`); pushed with the group in `chats` and
     * the sender and the mentioned users as [minUser]s, like telegram does for members
     */
    public suspend fun groupMessage(channelId: Long, fromId: Long, text: String, push: Boolean = true, mentions: List<Long> = emptyList()): Message {
        val (message, pushed) = synchronized(lock) {
            val channel = channels.getOrPut(channelId) { FakeChannel(channelId, channelId * 11, "Group $channelId", megagroup = true) }
            channel.pts += 1
            val entities = mentions.map { MessageEntityMentionName(0, text.length, it) }.ifEmpty { null }
            val message = Message(id = channel.pts, fromId = PeerUser(fromId), peerId = PeerChannel(channelId), date = now(), message = text, entities = entities)
            channel.events += Event(channel.pts, 1, UpdateNewChannelMessage(message, channel.pts, 1), message)
            message to Updates(listOf(UpdateNewChannelMessage(message, channel.pts, 1)), (listOf(fromId) + mentions).distinct().map(::minUser), listOf(channelOf(channel)), message.date, 0)
        }
        last = pushed
        if (push) push(pushed)
        return message
    }

    /**
     * [message] of channel or supergroup [channelId] edited to [text] (`updateEditChannelMessage`, the channel's next pts, listed
     * among the other updates of `updates.getChannelDifference`), pushed with the channel in `chats`
     */
    public suspend fun editChannelMessage(channelId: Long, message: Message, text: String, push: Boolean = true): Message {
        val (edited, pushed) = synchronized(lock) {
            val channel = channels.getValue(channelId)
            channel.pts += 1
            val edited = Message(
                out = message.out, post = message.post, id = message.id, fromId = message.fromId, peerId = message.peerId, date = message.date,
                message = text, editDate = now(),
            )
            val update = UpdateEditChannelMessage(edited, channel.pts, 1)
            channel.events += Event(channel.pts, 1, update, null)
            edited to Updates(listOf(update), listOfNotNull((message.fromId as? PeerUser)?.userId?.let(::minUser)), listOf(channelOf(channel)), now(), 0)
        }
        last = pushed
        if (push) push(pushed)
        return edited
    }

    /** messages [ids] of channel or supergroup [channelId] deleted (`updateDeleteChannelMessages`, as many pts as ids) */
    public suspend fun deleteChannelMessages(channelId: Long, ids: List<Int>, push: Boolean = true) {
        val pushed = synchronized(lock) {
            val channel = channels.getValue(channelId)
            channel.pts += ids.size
            val update = UpdateDeleteChannelMessages(channelId, ids, channel.pts, ids.size)
            channel.events += Event(channel.pts, ids.size, update, null)
            UpdateShort(update, now())
        }
        last = pushed
        if (push) push(pushed)
    }

    /**
     * tells clients to fetch channel [channelId] themselves from [pts] (`updateChannelTooLong`):
     * pushed, or with `push = false` in the `other_updates` of the next `updates.getDifference`
     * together with the channel, as telegram does for channels that need catching up
     */
    public suspend fun channelTooLong(channelId: Long, pts: Int? = channelPts(channelId), push: Boolean = true) {
        val update = UpdateChannelTooLong(channelId, pts)
        if (push) push(UpdateShort(update, now())) else synchronized(lock) { tooLongChannels += update }
    }

    /** moves the common pts forward by [by] and pushes `updatePtsChanged`, after which clients must call `updates.getState` */
    public suspend fun ptsChanged(by: Int = 100) {
        synchronized(lock) { pts += by }
        push(UpdateShort(UpdatePtsChanged, now()))
    }

    /** asks clients to call `updates.getDifference` (`updatesTooLong`) */
    public suspend fun tooLong() {
        push(UpdatesTooLong)
    }

    /**
     * own [message] sent through a call another fake answers, such as `messages.sendMedia`: the
     * next common pts event, which `updates.getDifference` lists. returns its pts for the call's
     * answer, where telegram puts it; nothing is pushed
     */
    public fun sent(message: Message): Int = synchronized(lock) {
        pts += 1
        events += Event(pts, 1, UpdateNewMessage(message, pts, 1), message)
        pts
    }

    /** what [message], [deleteMessages] or [channelMessage] pushed last, or would have pushed */
    @Volatile public var last: TypeUpdates? = null
        private set

    /** pushes [updates] as they are, for duplicates and odd orders */
    public suspend fun push(updates: TypeUpdates) {
        servers.forEach { it.push(updates) }
    }

    internal fun install(server: FakeTelegramServer) {
        val rpc = server.rpc
        fun on(constructorId: Int, handler: FakeRpcHandler.Handler) = rpc.on(constructorId) { request ->
            revoked(authKeyId)?.let { revocation(it) } ?: with(handler) { handle(request) }
        }
        on(GetState.CONSTRUCTOR_ID) {
            stateRequests.incrementAndGet()
            FakeAnswer.Result(synchronized(lock) { state(authKeyId) })
        }
        on(GetDifference.CONSTRUCTOR_ID) { request ->
            val call = GetDifference.decode(request)
            if (differenceDelayMillis > 0) delay(differenceDelayMillis)
            FakeAnswer.Result(difference(call, authKeyId))
        }
        on(GetChannelDifference.CONSTRUCTOR_ID) { request ->
            val call = GetChannelDifference.decode(request)
            if (channelDifferenceDelayMillis > 0) delay(channelDifferenceDelayMillis)
            channelDifference(call)
        }
        on(SendMessage.CONSTRUCTOR_ID) { request ->
            val call = SendMessage.decode(request)
            val sent = synchronized(lock) {
                pts += 1
                val message = Message(out = true, id = nextMessageId++, peerId = peerOf(call.peer), date = now(), message = call.message)
                events += Event(pts, 1, UpdateNewMessage(message, pts, 1), message)
                UpdateShortSentMessage(out = true, id = message.id, pts = pts, ptsCount = 1, date = message.date)
            }
            FakeAnswer.Result(sent)
        }
        on(ReadHistory.CONSTRUCTOR_ID) { request ->
            val call = ReadHistory.decode(request)
            val affected = synchronized(lock) {
                pts += 1
                events += Event(pts, 1, UpdateReadHistoryInbox(peer = peerOf(call.peer), maxId = call.maxId, stillUnreadCount = 0, pts = pts, ptsCount = 1), null)
                AffectedMessages(pts, 1)
            }
            FakeAnswer.Result(affected)
        }
        // the pts of a channel's affectedMessages belongs to the channel's box (https://core.telegram.org/api/updates)
        on(DeleteChannelMessages.CONSTRUCTOR_ID) { request ->
            val call = DeleteChannelMessages.decode(request)
            synchronized(lock) {
                val input = call.channel as? InputChannel
                val channel = input?.let { channels[it.channelId] }?.takeIf { it.accessHash == input.accessHash }
                    ?: return@on FakeAnswer.Error(400, "CHANNEL_INVALID")
                channel.pts += call.id.size
                channel.events += Event(channel.pts, call.id.size, UpdateDeleteChannelMessages(channel.id, call.id, channel.pts, call.id.size), null)
                FakeAnswer.Result(AffectedMessages(channel.pts, call.id.size))
            }
        }
        // since layer 229 both joins answer messages.ChatInviteJoinResult
        on(JoinChannel.CONSTRUCTOR_ID) { request ->
            val input = JoinChannel.decode(request).channel as? InputChannel
            val known = synchronized(lock) { input?.let { channels[it.channelId] }?.takeIf { it.accessHash == input.accessHash } }
                ?: return@on FakeAnswer.Error(400, "CHANNEL_INVALID")
            FakeAnswer.Result(join(known.id, account(authKeyId)))
        }
        on(ImportChatInvite.CONSTRUCTOR_ID) { request ->
            val channelId = invites[ImportChatInvite.decode(request).hash] ?: return@on FakeAnswer.Error(400, "INVITE_HASH_INVALID")
            FakeAnswer.Result(join(channelId, account(authKeyId)))
        }
        rpc.on(GetDialogs.CONSTRUCTOR_ID) { FakeAnswer.Result(synchronized(lock) { dialogs() }) }
        rpc.on(GetHistory.CONSTRUCTOR_ID) { request -> synchronized(lock) { history(GetHistory.decode(request)) } }
    }

    /**
     * the answer to a join of [channelId]: the web view of its guard bot when [joinGuards] has one,
     * otherwise `updateChannel` with the channel and, in a supergroup, the service message of the
     * join as the channel's next pts event
     */
    private fun join(channelId: Long, self: Long?): TypeChatInviteJoinResult {
        val bot = joinGuards[channelId]
        if (bot != null) return ChatInviteJoinResultWebView(botId = bot, queryId = channelId * 13, users = listOf(user(bot)))
        return synchronized(lock) {
            val channel = channels.getValue(channelId)
            val updates = mutableListOf<TypeUpdate>(UpdateChannel(channelId))
            if (channel.megagroup && self != null) {
                channel.pts += 1
                val joined = MessageService(id = channel.pts, fromId = PeerUser(self), peerId = PeerChannel(channelId), date = now(), action = MessageActionChatAddUser(listOf(self)))
                val update = UpdateNewChannelMessage(joined, channel.pts, 1)
                channel.events += Event(channel.pts, 1, update, null)
                updates += update
            }
            ChatInviteJoinResultOk(Updates(updates, emptyList(), listOf(channelOf(channel)), now(), 0))
        }
    }

    /** every chat with its newest message: private chats with full users, channels and groups with min senders */
    private fun dialogs(): Dialogs {
        val newest = LinkedHashMap<TypePeer, Message>()
        events.mapNotNull { it.message }.filter { (it.peerId as? PeerUser)?.userId != 0L }.forEach { newest[it.peerId] = it }
        channels.values.forEach { channel -> channel.events.lastOrNull()?.message?.let { newest[PeerChannel(channel.id)] = it } }
        val dialogs = newest.map { (peer, message) ->
            Dialog(
                peer = peer, topMessage = message.id, readInboxMaxId = 0, readOutboxMaxId = 0, unreadCount = 0,
                unreadMentionsCount = 0, unreadReactionsCount = 0, unreadPollVotesCount = 0, notifySettings = PeerNotifySettings(),
                pts = (peer as? PeerChannel)?.let { channels.getValue(it.channelId).pts },
            )
        }
        val privateUsers = newest.keys.mapNotNull { (it as? PeerUser)?.userId }.toSet()
        val senders = newest.values.mapNotNull { (it.fromId as? PeerUser)?.userId }.filter { it !in privateUsers }.toSet()
        val users = privateUsers.map(::user) + senders.map(::minUser)
        return Dialogs(dialogs = dialogs, messages = newest.values.toList(), chats = channels.values.map(::channelOf), users = users)
    }

    /** the messages of a chat, newest first; the peer must carry a valid access hash or message context */
    private fun history(request: GetHistory): FakeAnswer {
        val chat = chatOf(request.peer) ?: return FakeAnswer.Error(400, if (isChannel(request.peer)) "CHANNEL_INVALID" else "PEER_ID_INVALID")
        val messages = messagesIn(chat).takeLast(request.limit).reversed()
        val users = messages.mapNotNull { (it.fromId as? PeerUser)?.userId }.distinct().map(::user)
        val chats = (chat as? PeerChannel)?.let { listOf(channelOf(channels.getValue(it.channelId))) }.orEmpty()
        return FakeAnswer.Result(Messages(messages, emptyList(), chats, users))
    }

    private fun isChannel(peer: TypeInputPeer) = peer is InputPeerChannel || peer is InputPeerChannelFromMessage

    /** the chat [peer] stands for, or null if its access hash or message context is not valid */
    private fun chatOf(peer: TypeInputPeer): TypePeer? = when (peer) {
        is InputPeerSelf -> PeerUser(0)
        is InputPeerChat -> PeerChat(peer.chatId)
        is InputPeerUser -> PeerUser(peer.userId).takeIf { peer.accessHash == peer.userId * 3 }
        is InputPeerChannel -> PeerChannel(peer.channelId).takeIf { channels[peer.channelId]?.accessHash == peer.accessHash }
        is InputPeerUserFromMessage -> PeerUser(peer.userId).takeIf { seen(peer.peer, peer.msgId, it) }
        is InputPeerChannelFromMessage -> PeerChannel(peer.channelId).takeIf { seen(peer.peer, peer.msgId, it) && peer.channelId in channels }
        else -> null
    }

    /** true if message [msgId] of chat [where] was sent or forwarded by [who], see https://core.telegram.org/api/min */
    private fun seen(where: TypeInputPeer, msgId: Int, who: TypePeer): Boolean {
        val chat = chatOf(where) ?: return false
        val message = messagesIn(chat).firstOrNull { it.id == msgId } ?: return false
        return message.fromId == who || message.fwdFrom?.fromId == who ||
            message.entities.orEmpty().any { it is MessageEntityMentionName && PeerUser(it.userId) == who }
    }

    private fun messagesIn(chat: TypePeer): List<Message> = when (chat) {
        is PeerChannel -> channels[chat.channelId]?.events.orEmpty().mapNotNull { it.message }
        else -> events.mapNotNull { it.message }.filter { it.peerId == chat }
    }

    private fun peerOf(peer: TypeInputPeer): TypePeer = when (peer) {
        is InputPeerUser -> PeerUser(peer.userId)
        is InputPeerChat -> PeerChat(peer.chatId)
        is InputPeerSelf -> PeerUser(0)
        else -> PeerUser(0)
    }

    private fun qtsOf(authKeyId: Long) = qtsBox?.qts(authKeyId) ?: qts

    private fun state(authKeyId: Long) = State(pts = pts, qts = qtsOf(authKeyId), date = now(), seq = seq, unreadCount = 0)

    private fun difference(request: GetDifference, authKeyId: Long) = synchronized(lock) {
        differenceRequests += request.pts
        differenceTotalLimits += request.ptsTotalLimit
        differenceTimes += System.nanoTime() / 1_000_000
        val missing = events.filter { it.pts > request.pts }
        // the qts passed acknowledges the encrypted messages up to it, https://core.telegram.org/api/end-to-end#working-with-an-update-box;
        // the state's qts comes from the same snapshot, else a message relayed in between would be counted but not sent
        val box = qtsBox?.since(authKeyId, request.qts)
        val encrypted = box?.first.orEmpty()
        val secretUpdates = box?.second.orEmpty()
        val qtsNow = box?.third ?: qts
        when {
            tooLongAnswers.getAndUpdate { if (it > 0) it - 1 else 0 } > 0 -> DifferenceTooLong(pts)
            missing.isEmpty() && tooLongChannels.isEmpty() && encrypted.isEmpty() && secretUpdates.isEmpty() -> DifferenceEmpty(date = now(), seq = seq)
            // https://core.telegram.org/method/updates.getDifference: further behind than pts_total_limit is too long
            pts - request.pts > minOf(request.ptsTotalLimit ?: Int.MAX_VALUE, tooLongAfter) -> DifferenceTooLong(pts)
            else -> {
                val slice = missing.take(sliceSize)
                val messages = slice.mapNotNull { it.message }
                val others = slice.filter { it.message == null }.map { it.update }
                val users = messages.mapNotNull { (it.fromId as? PeerUser)?.userId }.distinct().map(::user)
                if (slice.size == missing.size) {
                    val tooLong = tooLongChannels.toList()
                    tooLongChannels.clear()
                    val chats = tooLong.mapNotNull { channels[it.channelId] }.map(::channelOf)
                    Difference(
                        newMessages = messages, newEncryptedMessages = encrypted, otherUpdates = others + tooLong + secretUpdates, chats = chats, users = users,
                        state = State(pts = pts, qts = qtsNow, date = now(), seq = seq, unreadCount = 0),
                    )
                } else {
                    val intermediate = State(pts = slice.last().pts, qts = qtsNow, date = now(), seq = seq, unreadCount = 0)
                    DifferenceSlice(
                        newMessages = messages, newEncryptedMessages = encrypted, otherUpdates = others + secretUpdates, chats = emptyList(), users = users,
                        intermediateState = intermediate,
                    )
                }
            }
        }
    }

    private fun channelDifference(request: GetChannelDifference): FakeAnswer = synchronized(lock) {
        val input = request.channel as? InputChannel ?: return FakeAnswer.Error(400, "CHANNEL_INVALID")
        val channel = channels[input.channelId]?.takeIf { it.accessHash == input.accessHash }
            ?: return FakeAnswer.Error(400, "CHANNEL_INVALID")
        channelDifferenceRequests += channel.id to request.pts
        channelDifferenceTimes += channel.id to System.nanoTime() / 1_000_000
        channelErrors[channel.id]?.let { return it }
        // a pts the channel never reached
        if (request.pts > channel.pts) return FakeAnswer.Error(400, "PERSISTENT_TIMESTAMP_INVALID")
        val missing = channel.events.filter { it.pts > request.pts }
        val answer = when {
            missing.isEmpty() -> ChannelDifferenceEmpty(final = true, pts = channel.pts, timeout = channelDifferenceTimeout)
            channel.pts - request.pts > tooLongAfter -> ChannelDifferenceTooLong(
                final = true,
                timeout = channelDifferenceTimeout,
                dialog = Dialog(
                    peer = PeerChannel(channel.id), topMessage = channel.pts, readInboxMaxId = 0, readOutboxMaxId = 0,
                    unreadCount = 0, unreadMentionsCount = 0, unreadReactionsCount = 0, unreadPollVotesCount = 0,
                    notifySettings = PeerNotifySettings(), pts = channel.pts,
                ),
                messages = missing.takeLast(1).mapNotNull { it.message },
                chats = listOf(channelOf(channel)),
                users = emptyList(),
            )
            else -> {
                val slice = missing.take(minOf(request.limit, sliceSize))
                ChannelDifference(
                    final = slice.size == missing.size,
                    timeout = channelDifferenceTimeout,
                    pts = slice.last().pts,
                    newMessages = slice.mapNotNull { it.message },
                    otherUpdates = slice.filter { it.message == null }.map { it.update },
                    chats = listOf(channelOf(channel)),
                    users = emptyList(),
                )
            }
        }
        FakeAnswer.Result(answer)
    }
}

/** the qts box of each key, where encrypted messages wait until they are acknowledged */
internal interface QtsBox {
    /** the qts of the account of [authKeyId] */
    fun qts(authKeyId: Long): Int

    /**
     * the encrypted messages after [qts], the secret chat updates no push reached and the box's qts
     * they lead to, taken in one step for `updates.getDifference` (a message relayed meanwhile is in
     * both or in neither); the messages up to [qts] count as acknowledged
     */
    fun since(authKeyId: Long, qts: Int): Triple<List<TypeEncryptedMessage>, List<TypeUpdate>, Int>
}
