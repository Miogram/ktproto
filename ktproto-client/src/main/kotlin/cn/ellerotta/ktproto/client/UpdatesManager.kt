package cn.ellerotta.ktproto.client

import cn.ellerotta.ktproto.api.functions.channels.DeleteMessages as DeleteChannelMessages
import cn.ellerotta.ktproto.api.functions.channels.DeleteParticipantHistory
import cn.ellerotta.ktproto.api.functions.messages.DeleteMessages
import cn.ellerotta.ktproto.api.functions.messages.DeleteTopicHistory
import cn.ellerotta.ktproto.api.functions.messages.ReadMentions
import cn.ellerotta.ktproto.api.functions.messages.ReadPollVotes
import cn.ellerotta.ktproto.api.functions.messages.ReadReactions
import cn.ellerotta.ktproto.api.functions.messages.SendMessage
import cn.ellerotta.ktproto.api.functions.messages.UnpinAllMessages
import cn.ellerotta.ktproto.api.functions.updates.GetChannelDifference
import cn.ellerotta.ktproto.api.functions.updates.GetDifference
import cn.ellerotta.ktproto.api.functions.updates.GetState
import cn.ellerotta.ktproto.api.types.Channel
import cn.ellerotta.ktproto.api.types.ChannelMessagesFilterEmpty
import cn.ellerotta.ktproto.api.types.Dialog
import cn.ellerotta.ktproto.api.types.InputChannel
import cn.ellerotta.ktproto.api.types.InputChannelFromMessage
import cn.ellerotta.ktproto.api.types.InputMessageEntityMentionName
import cn.ellerotta.ktproto.api.types.InputPeerChat
import cn.ellerotta.ktproto.api.types.InputPeerChannel
import cn.ellerotta.ktproto.api.types.InputPeerChannelFromMessage
import cn.ellerotta.ktproto.api.types.InputPeerSelf
import cn.ellerotta.ktproto.api.types.InputPeerUser
import cn.ellerotta.ktproto.api.types.InputPeerUserFromMessage
import cn.ellerotta.ktproto.api.types.InputReplyToMessage
import cn.ellerotta.ktproto.api.types.InputUser
import cn.ellerotta.ktproto.api.types.InputUserFromMessage
import cn.ellerotta.ktproto.api.types.InputUserSelf
import cn.ellerotta.ktproto.api.types.Message
import cn.ellerotta.ktproto.api.types.MessageEmpty
import cn.ellerotta.ktproto.api.types.MessageEntityMentionName
import cn.ellerotta.ktproto.api.types.MessageReplyHeader
import cn.ellerotta.ktproto.api.types.MessageService
import cn.ellerotta.ktproto.api.types.PeerChannel
import cn.ellerotta.ktproto.api.types.PeerChat
import cn.ellerotta.ktproto.api.types.PeerUser
import cn.ellerotta.ktproto.api.types.TypeChat
import cn.ellerotta.ktproto.api.types.TypeInputChannel
import cn.ellerotta.ktproto.api.types.TypeInputPeer
import cn.ellerotta.ktproto.api.types.TypeMessage
import cn.ellerotta.ktproto.api.types.TypeMessageEntity
import cn.ellerotta.ktproto.api.types.TypePeer
import cn.ellerotta.ktproto.api.types.TypeUpdate
import cn.ellerotta.ktproto.api.types.TypeUpdates
import cn.ellerotta.ktproto.api.types.TypeUser
import cn.ellerotta.ktproto.api.types.UpdateBotBusinessConnect
import cn.ellerotta.ktproto.api.types.UpdateBotChatBoost
import cn.ellerotta.ktproto.api.types.UpdateBotChatInviteRequester
import cn.ellerotta.ktproto.api.types.UpdateBotDeleteBusinessMessage
import cn.ellerotta.ktproto.api.types.UpdateBotEditBusinessMessage
import cn.ellerotta.ktproto.api.types.UpdateBotGuestChatQuery
import cn.ellerotta.ktproto.api.types.UpdateBotMessageReaction
import cn.ellerotta.ktproto.api.types.UpdateBotMessageReactions
import cn.ellerotta.ktproto.api.types.UpdateBotNewBusinessMessage
import cn.ellerotta.ktproto.api.types.UpdateBotPurchasedPaidMedia
import cn.ellerotta.ktproto.api.types.UpdateBotStarsSubscription
import cn.ellerotta.ktproto.api.types.UpdateBotStopped
import cn.ellerotta.ktproto.api.types.UpdateBotSubscriptionExpire
import cn.ellerotta.ktproto.api.types.UpdateChannelParticipant
import cn.ellerotta.ktproto.api.types.UpdateChannelTooLong
import cn.ellerotta.ktproto.api.types.UpdateChannelWebPage
import cn.ellerotta.ktproto.api.types.UpdateChatParticipant
import cn.ellerotta.ktproto.api.types.UpdateDcOptions
import cn.ellerotta.ktproto.api.types.UpdateDeleteChannelMessages
import cn.ellerotta.ktproto.api.types.UpdateDeleteMessages
import cn.ellerotta.ktproto.api.types.UpdateEditChannelMessage
import cn.ellerotta.ktproto.api.types.UpdateEditMessage
import cn.ellerotta.ktproto.api.types.UpdateFolderPeers
import cn.ellerotta.ktproto.api.types.UpdateManagedBot
import cn.ellerotta.ktproto.api.types.UpdateMessagePollVote
import cn.ellerotta.ktproto.api.types.UpdateMessageWidgetData
import cn.ellerotta.ktproto.api.types.UpdateNewChannelMessage
import cn.ellerotta.ktproto.api.types.UpdateNewEncryptedMessage
import cn.ellerotta.ktproto.api.types.UpdateNewMessage
import cn.ellerotta.ktproto.api.types.UpdatePinnedChannelMessages
import cn.ellerotta.ktproto.api.types.UpdatePinnedMessages
import cn.ellerotta.ktproto.api.types.UpdatePtsChanged
import cn.ellerotta.ktproto.api.types.UpdateReadHistoryInbox
import cn.ellerotta.ktproto.api.types.UpdateReadHistoryOutbox
import cn.ellerotta.ktproto.api.types.UpdateReadMessagesContents
import cn.ellerotta.ktproto.api.types.UpdateShort
import cn.ellerotta.ktproto.api.types.UpdateShortChatMessage
import cn.ellerotta.ktproto.api.types.UpdateShortMessage
import cn.ellerotta.ktproto.api.types.UpdateShortSentMessage
import cn.ellerotta.ktproto.api.types.UpdateWebPage
import cn.ellerotta.ktproto.api.types.Updates
import cn.ellerotta.ktproto.api.types.UpdatesCombined
import cn.ellerotta.ktproto.api.types.UpdatesTooLong
import cn.ellerotta.ktproto.api.types.WithChats
import cn.ellerotta.ktproto.api.types.WithUsers
import cn.ellerotta.ktproto.api.types.messages.AffectedFoundMessages
import cn.ellerotta.ktproto.api.types.messages.AffectedHistory
import cn.ellerotta.ktproto.api.types.messages.AffectedMessages
import cn.ellerotta.ktproto.api.types.messages.ChatInviteJoinResultOk
import cn.ellerotta.ktproto.api.types.messages.InvitedUsers
import cn.ellerotta.ktproto.api.types.payments.PaymentResult
import cn.ellerotta.ktproto.api.types.updates.ChannelDifference
import cn.ellerotta.ktproto.api.types.updates.ChannelDifferenceEmpty
import cn.ellerotta.ktproto.api.types.updates.ChannelDifferenceTooLong
import cn.ellerotta.ktproto.api.types.updates.Difference
import cn.ellerotta.ktproto.api.types.updates.DifferenceEmpty
import cn.ellerotta.ktproto.api.types.updates.DifferenceSlice
import cn.ellerotta.ktproto.api.types.updates.DifferenceTooLong
import cn.ellerotta.ktproto.api.types.updates.State
import cn.ellerotta.ktproto.session.FloodWaitException
import cn.ellerotta.ktproto.session.RpcException
import cn.ellerotta.ktproto.tl.TlFunction
import cn.ellerotta.ktproto.traced
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel as Inbox
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.onTimeout
import kotlinx.coroutines.selects.select
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random

/** what an [UpdatesManager] delivers */
public sealed interface UpdateEvent {
    /**
     * updates in the order to apply them, each one exactly once, with the users and chats they
     * mention. messages fetched by a difference arrive as `updateNewMessage`,
     * `updateNewChannelMessage` or `updateNewEncryptedMessage` with pts 0
     */
    public class Batch(
        public val updates: List<TypeUpdate>,
        public val users: List<TypeUser>,
        public val chats: List<TypeChat>,
    ) : UpdateEvent {
        override fun toString(): String = "Batch(${updates.joinToString { it::class.simpleName.orEmpty() }})"
    }

    /**
     * telegram cannot say what changed (`updates.differenceTooLong`, a lost state, or `updatePtsChanged`, after which the
     * state is taken anew from `updates.getState`): reload the dialogs. it comes before the state that skips the gap is saved
     */
    public data object Resync : UpdateEvent

    /**
     * the manager lost channel [channelId]'s pts, so the updates after it may be missing: the channel is too far behind
     * (`updates.channelDifferenceTooLong`), telegram refused its pts (`PERSISTENT_TIMESTAMP_INVALID`) or the channel itself
     * (400, 403, 406), it had a gap without an access hash to fetch it, it was the oldest past the 10 000 channels kept, or
     * `updateChannelTooLong` named it while the manager had no pts of it. reload its dialog and history and hand the dialog's
     * pts to [UpdatesManager.rememberChannel]; [messages] are the newest, if any. one event for each loss
     */
    public class ChannelResync(
        public val channelId: Long,
        public val messages: List<TypeMessage>,
        public val users: List<TypeUser>,
        public val chats: List<TypeChat>,
    ) : UpdateEvent {
        override fun toString(): String = "ChannelResync($channelId)"
    }
}

/**
 * keeps the account in the update sequence, see https://core.telegram.org/api/updates
 *
 * checks the pts, qts and seq of every update pushed by the home dc and of every rpc result that
 * moves them (`Updates`, `messages.affectedMessages` and friends), drops duplicates, waits
 * [gapTimeoutMillis] (1 s) for missing updates and then fills the gap with `updates.getDifference` or
 * `updates.getChannelDifference`. it also catches up on start, after the server started a new
 * session and after a reconnect of the home dc (which also makes the new connection the one
 * telegram sends updates to). every [stateCheckMillis] plus a random fifth of it (5 min plus
 * 0 to 60 s by default), while logged in and connected, it asks `updates.getState` and fetches the
 * difference only when the server's pts, qts or seq is ahead. the state goes to [storage], at most once a second and only
 * after every durable consumer ([addDurableConsumer]) took the events before it, so a stored state is never ahead of what
 * an app wrote; the manager is the storage's one writer
 *
 * each `updates.getDifference` takes its `pts_total_limit` from [ptsTotalLimit], asked with true until the catch up after the
 * start got through (1000 suits mobile data, 5000 wifi), null for telegram's own. a
 * `differenceTooLong` right after another waits before the next request, 1 s doubling to 60 s. a short message counts as
 * complete when every user it names, mentions by name included, came
 * with an update or result or is kept by the [PeerCache] started with this manager
 *
 * the updates of a result are delivered like pushed ones: the sends that answer `Updates`
 * (`messages.sendMedia`, `messages.forwardMessages`, ...) bring their `updateNewMessage`, an
 * `updateShortSentMessage` answer to `messages.sendMessage` becomes the `updateNewMessage` of the
 * message built from the request, and the `messages.affectedMessages` answer to `messages.deleteMessages` or
 * `channels.deleteMessages` becomes the `updateDeleteMessages` or `updateDeleteChannelMessages` of the request's ids with the
 * answer's pts and pts_count (0 too), since telegram sends this session nothing else about them
 *
 * a state is saved only after the events of everything it covers were handed on: the saves follow those events in the
 * writer's order, so a durable consumer always took them first
 *
 * collect [events] before calling [start]. channels are learned from the `chats` of updates;
 * channels the app knows from elsewhere (dialogs) can be added with [rememberChannel]. every loss of a channel's pts is
 * one [UpdateEvent.ChannelResync]: its dialog, reloaded, brings the pts for [rememberChannel]
 */
public class UpdatesManager(
    private val client: TelegramClient,
    private val storage: UpdateStateStorage = InMemoryUpdateStateStorage(),
    private val gapTimeoutMillis: Long = 1_000,
    private val stateCheckMillis: Long = 5 * 60_000L,
    private val channelDifferenceLimit: Int = 100,
    private val channelPollMillis: Long = 1_000,
    private val ptsTotalLimit: (firstCatchUp: Boolean) -> Int? = { null },
) {
    private sealed interface Input {
        // as received: decoded by the manager, so the receiving side only queues it
        class Push(val bytes: ByteArray) : Input
        // channel is the channel whose box an affected* result moves, null for the common box
        class Result(val value: Any, val channel: Long?) : Input
        data object Gap : Input
        class Login(val userId: Long?) : Input
        class Remember(val channelId: Long, val accessHash: Long?, val pts: Int?) : Input
        class Poll(val channelId: Long, val open: Boolean) : Input
        // users and chats of a result, so short updates naming them are complete
        class Seen(val users: List<TypeUser>, val chats: List<TypeChat>) : Input
    }

    private class Entry(val update: TypeUpdate?, val box: Long, val pts: Int, val count: Int, val users: List<TypeUser>, val chats: List<TypeChat>)

    private class Container(val updates: List<TypeUpdate>, val users: List<TypeUser>, val chats: List<TypeChat>, val date: Int, val seqStart: Int, val seq: Int)

    private val inbox = Inbox<Input>(Inbox.UNLIMITED)

    // pushes in the inbox: past MAX_QUEUED_PUSHES more are dropped and one gap fetches what they held, so a server that
    // pushes faster than they are handled (during a long getDifference, say) cannot grow the inbox without bound
    private val queuedPushes = AtomicInteger()
    private val pushesDropped = AtomicBoolean()

    private fun received(input: Input): Input = input.also { if (it is Input.Push) queuedPushes.decrementAndGet() }

    private val eventFlow = MutableSharedFlow<UpdateEvent>(extraBufferCapacity = 1024)
    private val stateFlow = MutableStateFlow<UpdateState?>(null)
    private val catchingUpFlow = MutableStateFlow(false)
    private val caughtUpFlow = MutableStateFlow(false)
    private val channelsCatchingUpFlow = MutableStateFlow<Set<Long>>(emptySet())
    // pushes and answers both come on the receiving side, in the order they were received: an answer's updates are never
    // applied after a push that came behind it (journal 0219)
    private val pushListener: (ByteArray) -> Unit = { bytes ->
        if (queuedPushes.incrementAndGet() <= MAX_QUEUED_PUSHES) {
            inbox.trySend(Input.Push(bytes))
        } else {
            queuedPushes.decrementAndGet()
            if (pushesDropped.compareAndSet(false, true)) inbox.trySend(Input.Gap)
        }
    }

    private val listener: (TlFunction<*>, Any?) -> Unit = { function, value ->
        val result = when {
            // updateShortSentMessage carries what the server added, the rest of the message is the request's
            value is UpdateShortSentMessage && function is SendMessage -> sentMessage(function, value, client.userId) ?: value
            value is AffectedMessages -> deletedMessages(function, value) ?: value
            else -> carriedUpdates(value) ?: value
        }
        if (result is TypeUpdates || result is TypeUpdate || result is AffectedMessages || result is AffectedHistory || result is AffectedFoundMessages) {
            inbox.trySend(Input.Result(result, affectedChannel(function)))
        } else if (result is WithUsers || result is WithChats) {
            inbox.trySend(Input.Seen((result as? WithUsers)?.users.orEmpty(), (result as? WithChats)?.chats.orEmpty()))
        }
    }
    private var scope: CoroutineScope? = null

    // what the writer does, in order: hand an event to the durable consumers and then to [events], save or drop the state
    private sealed interface Write {
        class Deliver(val event: UpdateEvent) : Write
        class Save(val state: UpdateState) : Write
        // a log out: the stored state goes
        data object Clear : Write
        // a new login: the state shown goes, the stored one stays until the new login's replaces it
        data object Forget : Write
    }

    // as many as the events' buffer: a writer that falls behind holds the actor up, it never grows without bound
    private val writes = Inbox<Write>(WRITE_QUEUE)
    private val consumers = mutableListOf<suspend (UpdateEvent) -> Unit>()

    // events handed to the writer that not every durable consumer took yet
    private val unwritten = AtomicInteger()

    // a durable consumer threw: no state is saved for the rest of the run, the next start fetches from the last one saved
    @Volatile
    private var writeFailed = false

    /**
     * adds [consumer] as a durable one, e.g. an app's database writer: it gets every event in order before [events] does, and
     * the state is saved only once every durable consumer returned for every event before it. a process that dies while one
     * writes fetches those updates again on its next start instead of resuming past them. one that throws stops the saves
     * until [close], so the next start fetches again from the last state saved. it runs on the manager's writer and holds
     * up the events after it: it must not wait for the manager. call before [start]
     */
    public fun addDurableConsumer(consumer: suspend (UpdateEvent) -> Unit) {
        check(scope == null) { "already started" }
        consumers += consumer
    }

    // counted in TelegramClient.updateFollowers until close
    @Volatile
    private var following = false

    /** updates and resync requests, in order, each after every durable consumer ([addDurableConsumer]) took it */
    public val events: SharedFlow<UpdateEvent> = eventFlow.asSharedFlow()

    /** the state as last saved, null before the first `updates.getState` or after a log out */
    public val state: StateFlow<UpdateState?> = stateFlow.asStateFlow()

    /**
     * true while the account-wide catch up runs: `updates.getDifference` (all its slices) or the
     * `updates.getState` of a lost state; not channel differences and not the periodic state check
     */
    public val catchingUp: StateFlow<Boolean> = catchingUpFlow.asStateFlow()

    /**
     * true once this run fetched the account's difference (or the state of a lost one) and while no account-wide catch up
     * is due or running; false before the first, during each later one, and after a log out or a new login until its state
     * is fetched. unlike [catchingUp] false, it tells "caught up" from "not started yet"
     */
    public val caughtUp: StateFlow<Boolean> = caughtUpFlow.asStateFlow()

    /**
     * the channels whose `updates.getChannelDifference` fetches what they missed, running or waiting for its turn: a gap in
     * their updates (`updateChannelTooLong`, a pts hole past [gapTimeoutMillis]) and the first poll of an open channel, after
     * [openChannel] and after a reconnect; not the later polls of an open channel. a channel whose difference failed stays
     * until its retry gets through
     */
    public val channelsCatchingUp: StateFlow<Set<Long>> = channelsCatchingUpFlow.asStateFlow()

    // owned by the actor coroutine
    private var known = false
    private var loggedIn = false
    private var pts = 0
    private var qts = 0
    private var date = 0
    private var seq = 0
    // channels by id, at most MAX_CHANNELS, the first added going first: a server that names ever new channels cannot grow
    // the state, saved whole, without bound. the one let go of lost its pts like a forgotten one
    private val channels = object : LinkedHashMap<Long, ChannelUpdateState>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, ChannelUpdateState>): Boolean {
            if (size <= MAX_CHANNELS) return false
            lost(eldest.key)
            return true
        }
    }
    private val accessHashes = object : LinkedHashMap<Long, Long>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, Long>): Boolean = size > MAX_CHANNELS
    }
    private val pending = HashMap<Long, MutableList<Entry>>()
    private val pendingSeq = mutableListOf<Container>()
    private val deadlines = HashMap<Long, Long>()
    private val early = mutableListOf<Input>()
    private val channelsBehind = LinkedHashSet<Long>()
    private val channelRetryAt = HashMap<Long, Long>()
    private val channelBackoff = HashMap<Long, Long>()
    private val opened = LinkedHashSet<Long>() // open channels in the order they were opened
    private val polled = HashMap<Long, Long>() // polled channel -> next poll time, [Long.MAX_VALUE] while a poll runs
    private val catchUps = LinkedHashSet<Long>() // channels behind, as [channelsCatchingUp] shows them
    private var needState = false
    private var needDifference = false
    private var retryAt = 0L
    private var backoff = MIN_BACKOFF
    private var needCheck = false

    // the last state check found the local state ahead of the server's
    private var aheadAtLastCheck = false

    // the catch up after the start got through: later differences ask [ptsTotalLimit] with false
    private var caughtUpOnce = false

    // `updates.differenceTooLong` answers in a row, each after the first waiting longer before the next request
    private var tooLongInRow = 0

    private var checkAt = 0L
    private var dirty = false
    private var lastSave = 0L
    private val outUpdates = mutableListOf<TypeUpdate>()
    // ids of the users and chats seen with updates and results
    private val seenUsers = HashSet<Long>()
    private val seenChats = HashSet<Long>()
    private val outUsers = LinkedHashMap<Long, TypeUser>()
    private val outChats = LinkedHashMap<Long, TypeChat>()
    // channels whose pts is lost or was never here (updateChannelTooLong), each a ChannelResync after the batch they came in
    private val outResyncs = LinkedHashSet<Long>()

    // the common box skipped what lay between (differenceTooLong, updatePtsChanged, a lost state): a Resync after the batch
    private var outResync = false

    /** starts following updates in the background; not on a client without updates ([ClientConfig.receiveUpdates]) */
    public fun start() {
        check(client.config.receiveUpdates) { "the client receives no updates (ClientConfig.receiveUpdates is false)" }
        check(scope == null) { "already started" }
        val started = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        scope = started
        client.resultListeners += listener
        client.pushListeners += pushListener
        client.updateFollowers.incrementAndGet()
        following = true
        started.launch { write() }
        started.launch(start = CoroutineStart.UNDISPATCHED) {
            client.events.collect { event ->
                when (event) {
                    ClientEvent.UpdatesGap -> inbox.send(Input.Gap)
                    is ClientEvent.AuthorizationChanged -> inbox.send(Input.Login(event.userId))
                    else -> Unit
                }
            }
        }
        started.launch { run() }
    }

    /** adds a channel known from elsewhere, e.g. `dialog.pts` and the access hash from `messages.getDialogs` */
    public fun rememberChannel(channelId: Long, accessHash: Long?, pts: Int?) {
        inbox.trySend(Input.Remember(channelId, accessHash, pts))
    }

    /**
     * polls channel [channelId] with `updates.getChannelDifference` while it is open: again after
     * the `timeout` telegram returns, or after `channelPollMillis` (1 s) without one; big channels do
     * not push every post. only the first 10 open channels are polled, an eleventh waits
     * until one of them is closed. a channel without a known pts and access hash waits until an
     * update or [rememberChannel] brings them. call [closeChannel] when the chat is left
     *
     * see https://core.telegram.org/api/updates#subscribing-to-updates-of-channels-supergroups
     */
    public fun openChannel(channelId: Long) {
        inbox.trySend(Input.Poll(channelId, open = true))
    }

    /** stops polling channel [channelId] */
    public fun closeChannel(channelId: Long) {
        inbox.trySend(Input.Poll(channelId, open = false))
    }

    /**
     * stops following updates and saves the state, unless an event before it did not reach every durable consumer: the next
     * start fetches it again
     */
    public suspend fun close() {
        client.resultListeners -= listener
        client.pushListeners -= pushListener
        val started = scope ?: return
        if (!following) return
        following = false
        client.updateFollowers.decrementAndGet()
        started.coroutineContext.job.cancelAndJoin()
        catchingUpFlow.value = false
        caughtUpFlow.value = false
        channelsCatchingUpFlow.value = emptySet()
        // the actor may have stopped after it applied updates and before it handed them on: the state covers them
        if (!known || !loggedIn || writeFailed || !handedOn()) return
        val last = snapshot()
        if (last == stateFlow.value) return
        if (stored("saved") { storage.save(last) }) stateFlow.value = last
    }

    private fun now() = System.nanoTime() / 1_000_000

    /**
     * whether a user is logged in and the stored state; a storage that cannot read now (a busy key store) is asked again
     * with backoff, never taken for no state, which would start from `updates.getState` and skip what the stored one misses
     */
    private suspend fun loadSaved(): UpdateState? {
        var wait = MIN_BACKOFF
        while (true) {
            try {
                // the client may not have loaded its stored session yet: an app starts the manager at launch
                loggedIn = client.loadedUserId() != null
                return storage.load()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                delay(wait)
                wait = minOf(wait * 2, MAX_BACKOFF)
            }
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private suspend fun run() {
        val saved = loadSaved()
        when {
            !loggedIn -> if (saved != null) writes.send(Write.Clear)
            saved != null -> {
                restore(saved)
                needDifference = true
            }
            else -> needState = true
        }
        scheduleCheck()
        while (true) {
            work()
            flush()
            if (dirty && now() - lastSave >= SAVE_INTERVAL) {
                if (known && loggedIn) save() else dirty = false
            }
            schedulePolls()
            val wait = nextWakeUp() - now()
            val input = if (wait <= 0) {
                inbox.tryReceive().getOrNull()
            } else {
                select {
                    inbox.onReceive { it }
                    onTimeout(wait) { null }
                }
            }
            if (input != null) handle(received(input))
            expire()
            flush()
        }
    }

    private fun nextWakeUp(): Long {
        var at = checkAt
        deadlines.values.minOrNull()?.let { at = minOf(at, it) }
        if (known) polled.values.minOrNull()?.let { at = minOf(at, it) }
        if (loggedIn && (needState || needDifference || needCheck)) at = minOf(at, retryAt)
        if (loggedIn && !needState && !needDifference) channelsBehind.minOfOrNull { channelRetryAt[it] ?: 0L }?.let { at = minOf(at, it) }
        if (dirty) at = minOf(at, lastSave + SAVE_INTERVAL)
        return at
    }

    private fun expire() {
        val time = now()
        if (time >= checkAt) {
            // disconnected or already catching up: the reconnect or the difference covers it
            if (loggedIn && known && !needState && !needDifference && client.state.value == ClientState.Ready) needCheck = true
            scheduleCheck()
        }
        if (known) {
            polled.filterValues { it <= time }.keys.forEach { id ->
                polled[id] = Long.MAX_VALUE
                channelsBehind += id
            }
        }
        val due = deadlines.filterValues { it <= time }.keys
        for (box in due) {
            deadlines.remove(box)
            if (box > 0) {
                channelsBehind += box
                catchUp(box)
            } else {
                needDifference = true
            }
        }
    }

    private suspend fun handle(input: Input) {
        when (input) {
            is Input.Push, is Input.Result -> {
                if (!loggedIn) return
                if (!known) {
                    if (early.size < MAX_EARLY) early += input
                    return
                }
                if (input is Input.Push) {
                    val updates = client.decodeUpdates(input.bytes) ?: return
                    traced("ktproto:updatesApply") { process(updates, "push") }
                } else {
                    traced("ktproto:updatesApply") { (input as Input.Result).let { processResult(it.value, it.channel) } }
                }
            }
            Input.Gap -> {
                pushesDropped.set(false)
                if (known) {
                    needDifference = true
                    // pushes of an open channel lost with the old connection: its poll comes right after the common difference, not
                    // after the timeout telegram gave last (the open chat is what the user looks at)
                    polled.keys.forEach {
                        polled[it] = now()
                        catchUp(it)
                    }
                }
            }
            is Input.Login -> {
                reset()
                retryAt = 0
                loggedIn = input.userId != null
                writes.send(if (loggedIn) Write.Forget else Write.Clear)
                if (loggedIn) needState = true
            }
            is Input.Poll -> if (input.open) {
                opened += input.channelId
            } else {
                opened.remove(input.channelId)
                polled.remove(input.channelId)
                pollDropped(input.channelId)
            }
            is Input.Seen -> see(input.users, input.chats)
            is Input.Remember -> {
                input.accessHash?.let { accessHashes[input.channelId] = it }
                val current = channels[input.channelId]
                if (current == null && input.pts != null) {
                    channels[input.channelId] = ChannelUpdateState(input.pts, input.accessHash)
                    dirty = true
                } else if (current != null && input.accessHash != null && current.accessHash != input.accessHash) {
                    channels[input.channelId] = current.copy(accessHash = input.accessHash)
                    dirty = true
                }
            }
        }
    }

    private fun reset() {
        known = false
        aheadAtLastCheck = false
        pts = 0
        qts = 0
        date = 0
        seq = 0
        channels.clear()
        seenUsers.clear()
        seenChats.clear()
        outResyncs.clear()
        outResync = false
        pending.clear()
        pendingSeq.clear()
        deadlines.clear()
        early.clear()
        channelsBehind.clear()
        channelRetryAt.clear()
        channelBackoff.clear()
        polled.clear()
        catchUps.clear()
        channelsCatchingUpFlow.value = emptySet()
        needState = false
        needDifference = false
        needCheck = false
        dirty = false
        catchingUpFlow.value = false
        caughtUpFlow.value = false
    }

    private fun restore(saved: UpdateState) {
        pts = saved.pts
        qts = saved.qts
        date = saved.date
        seq = saved.seq
        channels.putAll(saved.channels)
        saved.channels.forEach { (id, channel) -> channel.accessHash?.let { accessHashes[id] = it } }
        known = true
        stateFlow.value = saved
    }

    private fun snapshot() = UpdateState(pts, qts, date, seq, channels.toMap())

    /** every event the state covers reached every durable consumer */
    private fun handedOn() = unwritten.get() == 0 && outUpdates.isEmpty() && !outResync && outResyncs.isEmpty()

    /** hands on what is pending, then the state: it goes to [storage] after every durable consumer took those events */
    private suspend fun save() {
        flush()
        writes.send(Write.Save(snapshot()))
        dirty = false
        lastSave = now()
    }

    private suspend fun emit(event: UpdateEvent) {
        unwritten.incrementAndGet()
        writes.send(Write.Deliver(event))
    }

    /** the writer: each event to every durable consumer, then to [events]; the saves in between, after the events before them */
    private suspend fun write() {
        for (write in writes) {
            when (write) {
                is Write.Deliver -> {
                    for (consumer in consumers) {
                        try {
                            consumer(write.event)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            if (!writeFailed) log { "a durable consumer failed on ${write.event}, no state is saved until the manager closes: $e" }
                            writeFailed = true
                        }
                    }
                    unwritten.decrementAndGet()
                    eventFlow.emit(write.event)
                }
                is Write.Save -> if (!writeFailed && stored("saved") { storage.save(write.state) }) stateFlow.value = write.state
                Write.Clear -> {
                    stored("cleared") { storage.clear() }
                    stateFlow.value = null
                }
                Write.Forget -> stateFlow.value = null
            }
        }
    }

    // a storage that fails now (a busy key store) keeps the state saved before it; the next save tries again
    private suspend fun stored(what: String, block: suspend () -> Unit): Boolean = try {
        block()
        true
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        log { "the state could not be $what: $e" }
        false
    }

    private suspend fun work() {
        if (!loggedIn) return
        if (now() >= retryAt) commonWork()
        if (loggedIn && !needState && !needDifference) channelWork()
    }

    private suspend fun commonWork() {
        showCatchUp(needState || needDifference)
        try {
            when {
                needState -> {
                    applyState(client.invoke(GetState))
                    known = true
                    needState = false
                    needDifference = false
                    caughtUpOnce = true
                    caughtUp()
                    save()
                    val buffered = early.toList()
                    early.clear()
                    for (input in buffered) handle(input)
                }
                needDifference -> {
                    // false: a repeated differenceTooLong waits until [retryAt]
                    if (difference()) {
                        needDifference = false
                        caughtUpOnce = true
                        caughtUp()
                    }
                    save()
                }
                needCheck -> {
                    // the state only tells whether something was missed; the difference moves it
                    val server = client.invoke(GetState)
                    needCheck = false
                    // pushes that came before the answer wait in the inbox: apply them before comparing
                    while (true) handle(received(inbox.tryReceive().getOrNull() ?: break))
                    val behind = server.pts > pts || server.qts > qts || server.seq > seq
                    // ahead of the server, every later update looks like a duplicate. a push applied above can be ahead of the
                    // answer for a moment, so only a state still ahead at the next check is wrong: the server's values and a
                    // difference from them replace it
                    val ahead = server.pts < pts || server.qts < qts || server.seq < seq
                    val wrong = ahead && aheadAtLastCheck
                    aheadAtLastCheck = ahead && !wrong
                    if (wrong && loggedIn && known && !needState) {
                        pts = minOf(pts, server.pts)
                        qts = minOf(qts, server.qts)
                        seq = minOf(seq, server.seq)
                        dirty = true
                    }
                    if (loggedIn && known && !needState && (behind || wrong)) needDifference = true else scheduleCheck()
                }
            }
            backoff = MIN_BACKOFF
        } catch (e: CancellationException) {
            throw e
        } catch (e: FloodWaitException) {
            retryAt = now() + e.seconds * 1000L
        } catch (e: RpcException) {
            when {
                // the client decides whether a 401 or a 406 AUTH_KEY_DUPLICATED ended the login and then emits AuthorizationChanged
                e.ended() -> loggedOut()
                e.errorMessage in PERSISTENT_TIMESTAMP_BROKEN -> {
                    needState = true
                    outResync = true
                }
                else -> retryLater()
            }
        } catch (_: Exception) {
            retryLater()
        } finally {
            // still behind (more to fetch, a retry after an error): the catch up goes on
            showCatchUp(loggedIn && (needState || needDifference))
        }
    }

    // caughtUp goes false before catchingUp goes true and true after it went false, so no reader sees both true
    private fun showCatchUp(running: Boolean) {
        if (running) {
            caughtUpFlow.value = false
            catchingUpFlow.value = true
        } else {
            catchingUpFlow.value = false
            caughtUpFlow.value = loggedIn && caughtUpOnce
        }
    }

    /**
     * fetches the channels that are behind, each on its own: a failing channel waits with its own
     * backoff at the end of the queue while the others and the common box go on
     */
    private suspend fun channelWork() {
        val time = now()
        for (id in channelsBehind.toList()) {
            if (!loggedIn || needState || needDifference) return
            if ((channelRetryAt[id] ?: 0L) > time) continue
            try {
                channelDifference(id)
                channelsBehind.remove(id)
                channelRetryAt.remove(id)
                channelBackoff.remove(id)
                channelCaughtUp(id)
            } catch (e: CancellationException) {
                throw e
            } catch (e: FloodWaitException) {
                retryChannel(id, e.seconds * 1000L)
            } catch (e: RpcException) {
                when {
                    e.ended() -> return loggedOut()
                    // telegram does not know the pts, or the channel cannot be read (private, banned, ...): asking again
                    // does not help
                    e.errorMessage in PERSISTENT_TIMESTAMP_BROKEN || e.code in CHANNEL_REFUSED -> forgetChannel(id)
                    // server trouble such as PERSISTENT_TIMESTAMP_OUTDATED: try again later
                    else -> retryChannel(id, null)
                }
            } catch (_: Exception) {
                retryChannel(id, null)
            }
        }
    }

    private suspend fun loggedOut() {
        reset()
        loggedIn = false
        writes.send(Write.Clear)
    }

    /** a `401`, or the `406 AUTH_KEY_DUPLICATED` telegram ends a login with, after which the client forgot the user */
    private fun RpcException.ended(): Boolean = (code == 401 || (code == 406 && errorMessage == AUTH_KEY_DUPLICATED)) && client.userId == null

    /**
     * stops following channel [id]: after a refusal, when telegram does not know its pts (`PERSISTENT_TIMESTAMP_INVALID`) or
     * when a gap cannot be fetched without an access hash; the next update or [rememberChannel] starts it again
     */
    private fun forgetChannel(id: Long) {
        if (channels.remove(id) != null) lost(id)
    }

    /**
     * channel [id]'s pts is gone (forgotten, or evicted past [MAX_CHANNELS]): what waited for it goes too, and one
     * [UpdateEvent.ChannelResync] tells the app after the batch it came in
     */
    private fun lost(id: Long) {
        channelsBehind.remove(id)
        channelRetryAt.remove(id)
        channelBackoff.remove(id)
        pending.remove(id)
        deadlines.remove(id)
        polled.remove(id)
        channelCaughtUp(id)
        outResyncs += id
        dirty = true
    }

    /** channel [id] tries again after [wait] or its own backoff, behind the other channels */
    private fun retryChannel(id: Long, wait: Long?) {
        val delay = channelBackoff[id] ?: MIN_BACKOFF
        channelRetryAt[id] = now() + (wait ?: delay)
        channelBackoff[id] = minOf(delay * 2, MAX_BACKOFF)
        channelsBehind.remove(id)
        channelsBehind.add(id)
    }

    private fun retryLater() {
        retryAt = now() + backoff
        backoff = minOf(backoff * 2, MAX_BACKOFF)
    }

    private fun caughtUp() {
        needCheck = false
        scheduleCheck()
    }

    /** the next `updates.getState`, see https://core.telegram.org/api/updates */
    private fun scheduleCheck() {
        checkAt = now() + stateCheckMillis + Random.nextLong(stateCheckMillis / STATE_CHECK_JITTER_DIVISOR + 1)
    }

    private fun applyState(state: State) {
        pts = state.pts
        qts = state.qts
        date = state.date
        seq = state.seq
        dirty = true
    }

    /** fetches the difference, all its slices; false when a `differenceTooLong` right after another made it wait */
    private suspend fun difference(): Boolean {
        pending.remove(COMMON)
        pending.remove(QTS)
        pendingSeq.clear()
        deadlines.remove(COMMON)
        deadlines.remove(QTS)
        deadlines.remove(SEQ)
        repeat(MAX_ROUNDS) {
            when (val answer = client.invoke(GetDifference(pts = pts, ptsTotalLimit = ptsTotalLimit(!caughtUpOnce), date = date, qts = qts))) {
                is DifferenceEmpty -> {
                    date = answer.date
                    seq = answer.seq
                    dirty = true
                    tooLongInRow = 0
                    return true
                }
                is Difference -> {
                    traced("ktproto:differenceApply") { deliver(answer.newMessages, answer.newEncryptedMessages, answer.otherUpdates, answer.users, answer.chats) }
                    applyState(answer.state)
                    tooLongInRow = 0
                    return true
                }
                is DifferenceSlice -> {
                    traced("ktproto:differenceApply") { deliver(answer.newMessages, answer.newEncryptedMessages, answer.otherUpdates, answer.users, answer.chats) }
                    applyState(answer.intermediateState)
                    tooLongInRow = 0
                    flush()
                }
                is DifferenceTooLong -> {
                    pts = answer.pts
                    dirty = true
                    outResync = true
                    flush()
                    if (tooLongInRow++ > 0) {
                        val wait = minOf(MIN_BACKOFF shl minOf(tooLongInRow - 2, MAX_TOO_LONG_SHIFT), MAX_BACKOFF)
                        log { "difference too long again ($tooLongInRow in a row): the next request in ${wait / 1000} s" }
                        retryAt = now() + wait
                        return false
                    }
                }
            }
        }
        return true
    }

    private fun deliver(
        messages: List<TypeMessage>,
        encrypted: List<cn.ellerotta.ktproto.api.types.TypeEncryptedMessage>,
        others: List<TypeUpdate>,
        users: List<TypeUser>,
        chats: List<TypeChat>,
    ) {
        remember(chats)
        client.config.logger?.let { logger ->
            messages.forEach { logger.log("updates: difference message ${messageRef(it)}") }
            others.forEach { logger.log("updates: difference ${describeUpdate(it)}") }
        }
        messages.forEach { accept(UpdateNewMessage(it, 0, 0), users, chats) }
        encrypted.forEach { accept(UpdateNewEncryptedMessage(it, 0), users, chats) }
        for (update in others) {
            val info = ptsInfo(update)
            when {
                update is UpdatePtsChanged -> ptsChanged()
                // telegram's way to say which channels need catching up; forwarded if it cannot be fetched
                update is UpdateChannelTooLong -> if (!channelTooLong(update)) accept(update, users, chats)
                info != null && info.box > 0 -> check(Entry(update, info.box, info.pts, info.count, users, chats))
                else -> accept(update, users, chats)
            }
        }
    }

    private suspend fun channelDifference(id: Long) {
        pending.remove(id)
        deadlines.remove(id)
        // a channel without a pts here lost it with what waited for it, and said so then
        val known = channels[id] ?: return
        // the updates that waited are gone and cannot be fetched: so is the pts
        val hash = known.accessHash ?: accessHashes[id] ?: return forgetChannel(id)
        var channelPts = known.pts
        repeat(MAX_ROUNDS) {
            val answer = client.invoke(
                GetChannelDifference(channel = InputChannel(id, hash), filter = ChannelMessagesFilterEmpty, pts = channelPts, limit = channelDifferenceLimit),
            )
            val final = when (answer) {
                is ChannelDifferenceEmpty -> {
                    log { "ch$id difference from $channelPts: empty, pts ${answer.pts}" }
                    channelPts = answer.pts
                    answer.final
                }
                is ChannelDifference -> {
                    log { "ch$id difference from $channelPts: ${answer.newMessages.size} new, ${answer.otherUpdates.size} other, pts ${answer.pts}" }
                    client.config.logger?.let { logger ->
                        answer.newMessages.forEach { logger.log("updates: ch$id difference message ${messageRef(it)}") }
                        answer.otherUpdates.forEach { logger.log("updates: ch$id difference ${describeUpdate(it)}") }
                    }
                    traced("ktproto:channelDifferenceApply") {
                        remember(answer.chats)
                        answer.newMessages.forEach { accept(UpdateNewChannelMessage(it, 0, 0), answer.users, answer.chats) }
                        answer.otherUpdates.forEach { accept(it, answer.users, answer.chats) }
                    }
                    channelPts = answer.pts
                    answer.final
                }
                is ChannelDifferenceTooLong -> {
                    log { "ch$id difference from $channelPts: too long, ${answer.messages.size} newest" }
                    remember(answer.chats)
                    flush()
                    (answer.dialog as? Dialog)?.pts?.let { channelPts = it }
                    emit(UpdateEvent.ChannelResync(id, answer.messages, answer.users, answer.chats))
                    answer.final
                }
            }
            channels[id] = ChannelUpdateState(channelPts, hash)
            dirty = true
            flush()
            if (final) return pollAgain(id, answer)
        }
        pollAgain(id, null)
    }

    /** the next poll of an open channel: after the `timeout` of the final [answer], or [channelPollMillis] without one */
    private fun pollAgain(id: Long, answer: cn.ellerotta.ktproto.api.types.updates.TypeChannelDifference?) {
        if (id !in polled) return
        val seconds = when (answer) {
            is ChannelDifferenceEmpty -> answer.timeout
            is ChannelDifference -> answer.timeout
            is ChannelDifferenceTooLong -> answer.timeout
            null -> null
        }
        polled[id] = now() + (seconds?.let { it * 1000L } ?: channelPollMillis)
    }

    /**
     * keeps the first [MAX_POLLED] open channels that can be fetched (pts and access hash known)
     * scheduled, a newly pollable one right away; the others have no poll time, so they cost nothing
     */
    private fun schedulePolls() {
        val active = opened.asSequence().take(MAX_POLLED).filter { id -> channels[id]?.let { it.accessHash ?: accessHashes[id] } != null }.toSet()
        (polled.keys - active).forEach { id ->
            polled.remove(id)
            pollDropped(id)
        }
        // a channel that just became pollable catches up with its first poll
        active.forEach { if (polled.putIfAbsent(it, now()) == null) catchUp(it) }
    }

    /** channel [id] is behind: its difference will fetch what it missed */
    private fun catchUp(id: Long) {
        if (catchUps.add(id)) channelsCatchingUpFlow.value = catchUps.toSet()
    }

    /** channel [id] fetched what it missed, or is not followed any more */
    private fun channelCaughtUp(id: Long) {
        if (catchUps.remove(id)) channelsCatchingUpFlow.value = catchUps.toSet()
    }

    /** channel [id] is no longer polled: a first poll that did not start yet will not catch it up */
    private fun pollDropped(id: Long) {
        if (id !in channelsBehind) channelCaughtUp(id)
    }

    /**
     * the common pts changed on telegram's side: it has to be fetched again and what lies between is skipped, a
     * [UpdateEvent.Resync] (https://core.telegram.org/constructor/updatePtsChanged)
     */
    private fun ptsChanged() {
        needState = true
        outResync = true
        pending.remove(COMMON)
        deadlines.remove(COMMON)
    }

    /**
     * queues the channel of [update] for `updates.getChannelDifference`; false if it cannot be fetched (no access hash). a
     * channel without a pts is not started at the update's: that is telegram's current pts, a difference from it is empty and
     * skips what the channel missed without a word. a [UpdateEvent.ChannelResync] asks the app to reload it instead, and the
     * dialog's pts ([rememberChannel]) starts it (`messages.getPeerDialogs` gives it)
     */
    private fun channelTooLong(update: UpdateChannelTooLong): Boolean {
        val id = update.channelId
        if (id !in channels) {
            log { "ch$id too long without a pts here: resync" }
            outResyncs += id
            return true
        }
        if ((channels[id]?.accessHash ?: accessHashes[id]) == null) return false
        channelsBehind += id
        catchUp(id)
        return true
    }

    private fun process(updates: TypeUpdates, from: String) {
        client.config.logger?.let { logger -> updatesLines(updates, from).forEach { logger.log("updates: $it") } }
        when (updates) {
            UpdatesTooLong -> needDifference = true
            is UpdateShort -> apply(listOf(updates.update), emptyList(), emptyList())
            is UpdateShortMessage -> short(messageOf(updates), updates.pts, updates.ptsCount)
            is UpdateShortChatMessage -> short(messageOf(updates), updates.pts, updates.ptsCount)
            is UpdateShortSentMessage -> check(Entry(null, COMMON, updates.pts, updates.ptsCount, emptyList(), emptyList()))
            is Updates -> container(Container(updates.updates, updates.users, updates.chats, updates.date, updates.seq, updates.seq))
            is UpdatesCombined -> container(Container(updates.updates, updates.users, updates.chats, updates.date, updates.seqStart, updates.seq))
        }
    }

    /** applies a result of a call; an affected* result of a call on a channel moves that channel's box */
    private fun processResult(result: Any, channel: Long?) {
        val box = channel ?: COMMON
        when (result) {
            is TypeUpdates -> process(result, "result")
            // an own delete ([deletedMessages])
            is TypeUpdate -> {
                log { "result ${describeUpdate(result)}" }
                apply(listOf(result), emptyList(), emptyList())
            }
            is AffectedMessages -> check(Entry(null, box, result.pts, result.ptsCount, emptyList(), emptyList()))
            is AffectedHistory -> check(Entry(null, box, result.pts, result.ptsCount, emptyList(), emptyList()))
            is AffectedFoundMessages -> check(Entry(null, box, result.pts, result.ptsCount, emptyList(), emptyList()))
        }
    }

    /**
     * a short message is applied only if every user and chat it names (sender, chat, forward source, via bot, mentions by
     * name) was seen before; otherwise it is incomplete and the difference brings it with them
     * (https://core.telegram.org/api/updates#recovering-gaps)
     */
    private fun short(message: Message, pts: Int, count: Int) {
        val mentioned = message.entities.orEmpty().filterIsInstance<MessageEntityMentionName>().map { PeerUser(it.userId) }
        val peers = listOfNotNull(message.fromId, message.peerId, message.fwdFrom?.fromId, message.viaBotId?.let(::PeerUser)) + mentioned
        if (peers.all(::seen)) {
            apply(listOf(UpdateNewMessage(message, pts, count)), emptyList(), emptyList())
        } else {
            needDifference = true
        }
    }

    // seen with an update or result in this run, or kept by the peer cache from before (a cold start knows its contacts)
    private fun seen(peer: TypePeer): Boolean = when (peer) {
        is PeerUser -> peer.userId == client.userId || peer.userId in seenUsers || knownPeer?.invoke(peer) == true
        is PeerChat -> peer.chatId in seenChats
        is PeerChannel -> peer.channelId in seenChats || knownPeer?.invoke(peer) == true
    }

    /** the users and channels a [PeerCache] keeps with their full access hash, set by the cache started with this manager */
    @Volatile
    internal var knownPeer: ((TypePeer) -> Boolean)? = null

    private fun see(users: List<TypeUser>, chats: List<TypeChat>) {
        if (seenUsers.size + users.size > MAX_SEEN) seenUsers.clear()
        if (seenChats.size + chats.size > MAX_SEEN) seenChats.clear()
        users.forEach { user -> userId(user)?.let(seenUsers::add) }
        chats.forEach { chat -> seenChats += chatId(chat) }
    }

    private fun container(container: Container) {
        remember(container.chats)
        see(container.users, container.chats)
        if (container.seq == 0) {
            apply(container.updates, container.users, container.chats)
            return
        }
        when {
            seq + 1 == container.seqStart -> {
                applyContainer(container)
                drainSeq()
            }
            seq + 1 > container.seqStart -> log { "seq ${container.seqStart}..${container.seq} already applied at $seq, its ${container.updates.size} updates left out" }
            else -> {
                pendingSeq += container
                deadlines.putIfAbsent(SEQ, now() + gapTimeoutMillis)
            }
        }
    }

    private fun applyContainer(container: Container) {
        apply(container.updates, container.users, container.chats)
        seq = container.seq
        date = maxOf(date, container.date)
        dirty = true
    }

    private fun drainSeq() {
        while (true) {
            pendingSeq.removeAll { seq + 1 > it.seqStart }
            val next = pendingSeq.firstOrNull { seq + 1 == it.seqStart } ?: break
            pendingSeq.remove(next)
            applyContainer(next)
        }
        if (pendingSeq.isEmpty()) deadlines.remove(SEQ)
    }

    private fun apply(updates: List<TypeUpdate>, users: List<TypeUser>, chats: List<TypeChat>) {
        for (update in updates) {
            if (update is UpdatePtsChanged) {
                ptsChanged()
                continue
            }
            if (update is UpdateChannelTooLong) {
                channelTooLong(update)
                accept(update, users, chats)
                continue
            }
            val info = ptsInfo(update)
            if (info == null) accept(update, users, chats) else check(Entry(update, info.box, info.pts, info.count, users, chats))
        }
    }

    private fun localPts(box: Long): Int? = when (box) {
        COMMON -> pts
        QTS -> qts
        else -> channels[box]?.pts
    }

    private fun setPts(box: Long, value: Int) {
        when (box) {
            COMMON -> pts = value
            QTS -> qts = value
            else -> channels[box] = ChannelUpdateState(value, channels[box]?.accessHash ?: accessHashes[box])
        }
        dirty = true
    }

    private fun check(entry: Entry) {
        val local = localPts(entry.box)
        when {
            local == null -> {
                // a channel seen for the first time: its pts starts here
                setPts(entry.box, entry.pts)
                entry.update?.let { accept(it, entry.users, entry.chats) }
            }
            local + entry.count == entry.pts -> {
                setPts(entry.box, entry.pts)
                entry.update?.let { accept(it, entry.users, entry.chats) }
                drain(entry.box)
            }
            local + entry.count > entry.pts -> log { "${boxName(entry.box)} pts ${entry.pts}/${entry.count} already applied at $local, ${entry.update?.let(::describeUpdate) ?: "a result"} left out" }
            else -> {
                log { "${boxName(entry.box)} pts ${entry.pts}/${entry.count} after a gap at $local, waits" }
                pending.getOrPut(entry.box) { mutableListOf() } += entry
                deadlines.putIfAbsent(entry.box, now() + gapTimeoutMillis)
            }
        }
    }

    private fun drain(box: Long) {
        val list = pending[box] ?: return
        while (true) {
            val local = localPts(box) ?: break
            list.removeAll { local + it.count > it.pts }
            val next = list.firstOrNull { local + it.count == it.pts } ?: break
            list.remove(next)
            setPts(box, next.pts)
            next.update?.let { accept(it, next.users, next.chats) }
        }
        if (list.isEmpty()) {
            pending.remove(box)
            deadlines.remove(box)
        }
    }

    private fun remember(chats: List<TypeChat>) {
        for (chat in chats) {
            if (chat !is Channel || chat.min) continue
            val hash = chat.accessHash ?: continue
            accessHashes[chat.id] = hash
            channels[chat.id]?.let { if (it.accessHash != hash) channels[chat.id] = it.copy(accessHash = hash) }
        }
    }

    private fun accept(update: TypeUpdate, users: List<TypeUser>, chats: List<TypeChat>) {
        see(users, chats)
        // telegram moved a dc: the client dials the new addresses next
        if (update is UpdateDcOptions) client.mergeDcOptions(update.dcOptions)
        outUpdates += update
        users.forEach { user -> userId(user)?.let { outUsers[it] = user } }
        chats.forEach { chat -> outChats[chatId(chat)] = chat }
    }

    /** hands on the updates applied, then the resyncs that came with them */
    private suspend fun flush() {
        if (outUpdates.isNotEmpty()) {
            val batch = UpdateEvent.Batch(outUpdates.toList(), outUsers.values.toList(), outChats.values.toList())
            outUpdates.clear()
            outUsers.clear()
            outChats.clear()
            emit(batch)
        }
        if (outResync) {
            outResync = false
            emit(UpdateEvent.Resync)
        }
        if (outResyncs.isEmpty()) return
        val ids = outResyncs.toList()
        outResyncs.clear()
        ids.forEach { emit(UpdateEvent.ChannelResync(it, emptyList(), emptyList(), emptyList())) }
    }

    // a line of the protocol log, if the client keeps one (journal 0194)
    private inline fun log(line: () -> String) {
        client.config.logger?.log("updates: ${line()}")
    }

    private fun messageOf(short: UpdateShortMessage) = Message(
        out = short.out,
        mentioned = short.mentioned,
        mediaUnread = short.mediaUnread,
        silent = short.silent,
        id = short.id,
        fromId = if (short.out) client.userId?.let(::PeerUser) else PeerUser(short.userId),
        peerId = PeerUser(short.userId),
        fwdFrom = short.fwdFrom,
        viaBotId = short.viaBotId,
        replyTo = short.replyTo,
        date = short.date,
        message = short.message,
        entities = short.entities,
        ttlPeriod = short.ttlPeriod,
    )

    private fun messageOf(short: UpdateShortChatMessage) = Message(
        out = short.out,
        mentioned = short.mentioned,
        mediaUnread = short.mediaUnread,
        silent = short.silent,
        id = short.id,
        fromId = PeerUser(short.fromId),
        peerId = PeerChat(short.chatId),
        fwdFrom = short.fwdFrom,
        viaBotId = short.viaBotId,
        replyTo = short.replyTo,
        date = short.date,
        message = short.message,
        entities = short.entities,
        ttlPeriod = short.ttlPeriod,
    )

    internal companion object {
        const val COMMON = 0L
        const val QTS = -1L
        const val SEQ = -2L
        private const val MIN_BACKOFF = 1_000L
        private const val MAX_BACKOFF = 60_000L
        // the wait after repeated differenceTooLong doubles from 1 s and stops at MAX_BACKOFF
        private const val MAX_TOO_LONG_SHIFT = 6
        // the state check waits its interval plus up to a fifth of it, so clients do not ask in step
        private const val STATE_CHECK_JITTER_DIVISOR = 5
        private const val SAVE_INTERVAL = 1_000L
        private const val WRITE_QUEUE = 1_024
        private const val MAX_ROUNDS = 100
        // channels short-polled at once, https://core.telegram.org/api/updates#subscribing-to-updates-of-channels-supergroups
        private const val MAX_POLLED = 10
        private const val MAX_EARLY = 1_000
        private const val MAX_SEEN = 100_000

        // far beyond the channels an account joins (500, 1000 with premium) and opens
        private const val MAX_CHANNELS = 10_000
        private const val MAX_QUEUED_PUSHES = 1_000
        private val PERSISTENT_TIMESTAMP_BROKEN = setOf("PERSISTENT_TIMESTAMP_INVALID", "PERSISTENT_TIMESTAMP_EMPTY")
        // client errors of getChannelDifference that the same call will get again: CHANNEL_PRIVATE, CHANNEL_INVALID, ...
        private val CHANNEL_REFUSED = setOf(400, 403, 406)
    }
}

/** the box an update belongs to ([UpdatesManager.COMMON], [UpdatesManager.QTS] or a channel id) with its pts and pts_count */
internal class PtsInfo(val box: Long, val pts: Int, val count: Int)

/** pts, qts or channel pts of [update], or null for updates outside the sequence */
internal fun ptsInfo(update: TypeUpdate): PtsInfo? {
    val common = UpdatesManager.COMMON
    val qts = UpdatesManager.QTS
    return when (update) {
        is UpdateNewMessage -> PtsInfo(common, update.pts, update.ptsCount)
        is UpdateDeleteMessages -> PtsInfo(common, update.pts, update.ptsCount)
        is UpdateReadHistoryInbox -> PtsInfo(common, update.pts, update.ptsCount)
        is UpdateReadHistoryOutbox -> PtsInfo(common, update.pts, update.ptsCount)
        is UpdateWebPage -> PtsInfo(common, update.pts, update.ptsCount)
        is UpdateReadMessagesContents -> PtsInfo(common, update.pts, update.ptsCount)
        is UpdateEditMessage -> PtsInfo(common, update.pts, update.ptsCount)
        is UpdateFolderPeers -> PtsInfo(common, update.pts, update.ptsCount)
        is UpdatePinnedMessages -> PtsInfo(common, update.pts, update.ptsCount)
        // the common box whatever its peer, a channel's widget too
        is UpdateMessageWidgetData -> PtsInfo(common, update.pts, update.ptsCount)
        is UpdateNewChannelMessage -> channelOf(update.message)?.let { PtsInfo(it, update.pts, update.ptsCount) }
        is UpdateEditChannelMessage -> channelOf(update.message)?.let { PtsInfo(it, update.pts, update.ptsCount) }
        is UpdateDeleteChannelMessages -> PtsInfo(update.channelId, update.pts, update.ptsCount)
        is UpdateChannelWebPage -> PtsInfo(update.channelId, update.pts, update.ptsCount)
        is UpdatePinnedChannelMessages -> PtsInfo(update.channelId, update.pts, update.ptsCount)
        is UpdateNewEncryptedMessage -> PtsInfo(qts, update.qts, 1)
        is UpdateMessagePollVote -> PtsInfo(qts, update.qts, 1)
        is UpdateChatParticipant -> PtsInfo(qts, update.qts, 1)
        is UpdateChannelParticipant -> PtsInfo(qts, update.qts, 1)
        is UpdateBotStopped -> PtsInfo(qts, update.qts, 1)
        is UpdateBotChatInviteRequester -> PtsInfo(qts, update.qts, 1)
        is UpdateBotChatBoost -> PtsInfo(qts, update.qts, 1)
        is UpdateBotMessageReaction -> PtsInfo(qts, update.qts, 1)
        is UpdateBotMessageReactions -> PtsInfo(qts, update.qts, 1)
        is UpdateBotBusinessConnect -> PtsInfo(qts, update.qts, 1)
        is UpdateBotNewBusinessMessage -> PtsInfo(qts, update.qts, 1)
        is UpdateBotEditBusinessMessage -> PtsInfo(qts, update.qts, 1)
        is UpdateBotDeleteBusinessMessage -> PtsInfo(qts, update.qts, 1)
        is UpdateBotPurchasedPaidMedia -> PtsInfo(qts, update.qts, 1)
        is UpdateManagedBot -> PtsInfo(qts, update.qts, 1)
        is UpdateBotGuestChatQuery -> PtsInfo(qts, update.qts, 1)
        is UpdateBotStarsSubscription -> PtsInfo(qts, update.qts, 1)
        is UpdateBotSubscriptionExpire -> PtsInfo(qts, update.qts, 1)
        else -> null
    }
}

/**
 * the updates a result wraps: a join (`messages.chatInviteJoinResultOk` of `messages.importChatInvite` and
 * `channels.joinChannel`), an invite (`messages.invitedUsers` of `messages.addChatUser`, `messages.createChat` and
 * `channels.inviteToChannel`) and a payment (`payments.paymentResult` of `payments.sendPaymentForm` and `payments.sendStarsForm`)
 */
internal fun carriedUpdates(value: Any?): TypeUpdates? = when (value) {
    is ChatInviteJoinResultOk -> value.updates
    is InvitedUsers -> value.updates
    is PaymentResult -> value.updates
    else -> null
}

/**
 * the channel whose box the `messages.affected*` result of [function] belongs to, or null for the
 * common box: the few methods that return one for a channel (https://core.telegram.org/api/updates)
 */
private fun affectedChannel(function: TlFunction<*>): Long? = when (function) {
    is DeleteChannelMessages -> channelIdOf(function.channel)
    is DeleteParticipantHistory -> channelIdOf(function.channel)
    is ReadMentions -> channelIdOf(function.peer)
    is ReadReactions -> channelIdOf(function.peer)
    is UnpinAllMessages -> channelIdOf(function.peer)
    is DeleteTopicHistory -> channelIdOf(function.peer)
    is ReadPollVotes -> channelIdOf(function.peer)
    else -> null
}

private fun channelIdOf(channel: TypeInputChannel): Long? = when (channel) {
    is InputChannel -> channel.channelId
    is InputChannelFromMessage -> channel.channelId
    else -> null
}

private fun channelIdOf(peer: TypeInputPeer): Long? = when (peer) {
    is InputPeerChannel -> peer.channelId
    is InputPeerChannelFromMessage -> peer.channelId
    else -> null
}

/**
 * the deletion a `messages.affectedMessages` answer to [request] stands for: `updateDeleteMessages` for
 * `messages.deleteMessages`, `updateDeleteChannelMessages` for `channels.deleteMessages`, with the request's ids and the
 * answer's pts and pts_count; null for other requests and a channel the request does not name. a pts_count of 0 (nothing
 * deleted now) still says the messages are not there. see https://core.telegram.org/method/messages.deleteMessages
 */
internal fun deletedMessages(request: TlFunction<*>, affected: AffectedMessages): TypeUpdate? = when (request) {
    is DeleteMessages -> UpdateDeleteMessages(request.id, affected.pts, affected.ptsCount)
    is DeleteChannelMessages -> channelIdOf(request.channel)?.let { UpdateDeleteChannelMessages(it, request.id, affected.pts, affected.ptsCount) }
    else -> null
}

/**
 * the own message an `updateShortSentMessage` answer to [request] stands for, as an
 * `updateNewMessage` with the answer's pts, or null when the chat cannot be told from the request
 * (a channel's send answers `updates` anyway); [self] is the logged in user. see
 * https://core.telegram.org/constructor/updateShortSentMessage
 */
internal fun sentMessage(request: SendMessage, sent: UpdateShortSentMessage, self: Long?): UpdateShort? {
    val peer = sentPeerOf(request.peer, self) ?: return null
    val reply = request.replyTo as? InputReplyToMessage
    val message = Message(
        out = true,
        silent = request.silent,
        noforwards = request.noforwards,
        invertMedia = request.invertMedia,
        id = sent.id,
        fromId = self?.let(::PeerUser),
        peerId = peer,
        replyTo = reply?.let {
            MessageReplyHeader(
                quote = it.quoteText != null,
                replyToMsgId = it.replyToMsgId,
                replyToPeerId = it.replyToPeerId?.let { other -> sentPeerOf(other, self) },
                replyToTopId = it.topMsgId,
                quoteText = it.quoteText,
                quoteEntities = it.quoteEntities,
                quoteOffset = it.quoteOffset,
            )
        },
        date = sent.date,
        message = request.message,
        media = sent.media,
        entities = sent.entities ?: request.entities?.map { sentEntity(it, self) },
        ttlPeriod = sent.ttlPeriod,
        effect = request.effect,
    )
    return UpdateShort(UpdateNewMessage(message, sent.pts, sent.ptsCount), sent.date)
}

/** the chat of a private or basic group send, null for channels */
private fun sentPeerOf(peer: TypeInputPeer, self: Long?): TypePeer? = when (peer) {
    is InputPeerSelf -> self?.let(::PeerUser)
    is InputPeerUser -> PeerUser(peer.userId)
    is InputPeerUserFromMessage -> PeerUser(peer.userId)
    is InputPeerChat -> PeerChat(peer.chatId)
    else -> null
}

/** a mention by user of the request as the message carries it */
private fun sentEntity(entity: TypeMessageEntity, self: Long?): TypeMessageEntity {
    if (entity !is InputMessageEntityMentionName) return entity
    val user = when (val input = entity.userId) {
        is InputUser -> input.userId
        is InputUserFromMessage -> input.userId
        InputUserSelf -> self
        else -> null
    } ?: return entity
    return MessageEntityMentionName(entity.offset, entity.length, user)
}

private fun channelOf(message: TypeMessage?): Long? {
    val peer = when (message) {
        is Message -> message.peerId
        is MessageService -> message.peerId
        is MessageEmpty -> message.peerId
        else -> null
    }
    return (peer as? PeerChannel)?.channelId
}

private fun userId(user: TypeUser): Long? = (user as? cn.ellerotta.ktproto.api.types.User)?.id ?: (user as? cn.ellerotta.ktproto.api.types.UserEmpty)?.id

private fun chatId(chat: TypeChat): Long = when (chat) {
    is Channel -> chat.id
    is cn.ellerotta.ktproto.api.types.Chat -> chat.id
    is cn.ellerotta.ktproto.api.types.ChatForbidden -> chat.id
    is cn.ellerotta.ktproto.api.types.ChannelForbidden -> chat.id
    is cn.ellerotta.ktproto.api.types.ChatEmpty -> chat.id
    is cn.ellerotta.ktproto.api.types.Community -> chat.id
    is cn.ellerotta.ktproto.api.types.CommunityForbidden -> chat.id
}
