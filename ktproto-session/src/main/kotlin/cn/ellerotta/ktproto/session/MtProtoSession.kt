package cn.ellerotta.ktproto.session

import cn.ellerotta.ktproto.InternalKtprotoApi
import cn.ellerotta.ktproto.crypto.AuthKey
import cn.ellerotta.ktproto.crypto.RandomSource
import cn.ellerotta.ktproto.mtproto.functions.GetFutureSalts
import cn.ellerotta.ktproto.mtproto.functions.Ping
import cn.ellerotta.ktproto.mtproto.functions.PingDelayDisconnect
import cn.ellerotta.ktproto.mtproto.types.BadMsgNotification
import cn.ellerotta.ktproto.mtproto.types.BindAuthKeyInner
import cn.ellerotta.ktproto.mtproto.types.BadServerSalt
import cn.ellerotta.ktproto.mtproto.types.FutureSalt
import cn.ellerotta.ktproto.mtproto.types.FutureSalts
import cn.ellerotta.ktproto.mtproto.types.MsgDetailedInfo
import cn.ellerotta.ktproto.mtproto.types.MsgNewDetailedInfo
import cn.ellerotta.ktproto.mtproto.types.MsgResendReq
import cn.ellerotta.ktproto.mtproto.types.MsgsAck
import cn.ellerotta.ktproto.mtproto.types.MsgsAllInfo
import cn.ellerotta.ktproto.mtproto.types.MsgsStateInfo
import cn.ellerotta.ktproto.mtproto.types.MsgsStateReq
import cn.ellerotta.ktproto.mtproto.types.NewSessionCreated
import cn.ellerotta.ktproto.mtproto.types.Pong
import cn.ellerotta.ktproto.mtproto.types.RpcError
import cn.ellerotta.ktproto.tl.TlConstants
import cn.ellerotta.ktproto.tl.TlDecodeException
import cn.ellerotta.ktproto.tl.TlFunction
import cn.ellerotta.ktproto.tl.TlObject
import cn.ellerotta.ktproto.tl.TlReader
import cn.ellerotta.ktproto.tl.TlWriter
import cn.ellerotta.ktproto.tl.innermost
import cn.ellerotta.ktproto.tl.toByteArray
import cn.ellerotta.ktproto.tl.unwrapGzipPacked
import cn.ellerotta.ktproto.traced
import cn.ellerotta.ktproto.transport.MtProtoTransport
import cn.ellerotta.ktproto.transport.TransportPacket
import cn.ellerotta.ktproto.transport.TransportProtocol
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/** tunables of an [MtProtoSession] */
public data class SessionConfig(
    /**
     * ping interval; no data for this long plus 10 s drops the connection
     * see https://core.telegram.org/mtproto/service_messages#ping-messages-ping-pong
     */
    val pingIntervalMillis: Long = 20_000,
    /** `disconnect_delay` of the pings: the server closes the connection when no ping follows within it */
    val pingDisconnectDelaySeconds: Int = 35,
    /**
     * a call the server took (quick ack or `msgs_ack`) on a connection that ended since is not sent again while its answer
     * may still come: the server is asked about it (`msgs_state_req`) once the next connection answers and again every this
     * long without the answer, and it goes again only when the server has not got it or its answer was lost; nothing is
     * ever sent twice on one connection
     */
    val resendAfterMillis: Long = 20_000,
    val ackDelayMillis: Long = 1_000,
    val reconnectDelayMillis: Long = 1_000,
    val maxReconnectDelayMillis: Long = 30_000,
    val fetchFutureSalts: Boolean = true,
    val maxContainerMessages: Int = 100,
    /** log whole requests and results with their fields; off by default because they hold codes, hashes, tokens and messages */
    val logRequestBodies: Boolean = false,
    /** `expires_in` of temporary keys with perfect forward secrecy, see https://core.telegram.org/api/pfs */
    val temporaryKeySeconds: Int = 86_400,
    /**
     * a call takes a ping along unless one is out already; the least wait for its pong, counted from the end of the write
     * that took them out, or from the server's quick ack of it. the wait follows the session's own round trip time
     * (`srtt + 4 rttvar`, [RoundTripTimes]), 2 s more after each stall in a row, at most [maxAnswerTimeoutMillis]. past it
     * a second connection is dialed beside a connection that still receives or worked before and the small calls move to it
     * under their msg_ids; a connection that never answered is closed
     */
    val answerTimeoutMillis: Long = 4_000,
    /** the most a call's ping waits for its pong, see [answerTimeoutMillis]; three quarters of it bound a key exchange step */
    val maxAnswerTimeoutMillis: Long = 16_000,
    /**
     * a session for file transfers: a connection that got no answer and a key exchange that timed out are followed by a
     * growing wait (1 s doubling to [maxReconnectDelayMillis]) instead of the fixed [reconnectDelayMillis] of the main
     * session, so the file sessions of a throttled dc do not all dial every second
     */
    val fileSession: Boolean = false,
    /**
     * the calls in one container come to at most this many bytes past the first call, which always goes (behind the acks and
     * the ping in front of it). file sessions keep it under one upload part, so no part's answer waits behind another part's
     * bytes on a slow uplink
     */
    val maxContainerCallBytes: Int = 1 shl 20,
    /**
     * an answer or update with a constructor this schema lacks, which telegram sends from an older layer at times, makes
     * the sessions of a key reconnect and send initConnection again at most once in this interval; within it such an
     * answer fails to decode as any other (https://core.telegram.org/api/invoking#layers)
     */
    val layerResetIntervalMillis: Long = 10 * 60_000L,
)

/**
 * a bound temporary key with its salts, taken from a session ([MtProtoSession.boundKey]) so the
 * next session of the same permanent key goes on with it instead of a new key exchange, also after
 * a restart when the client stores it
 *
 * @property handshakeDcId the dc id of `p_q_inner_data_temp_dc` it was made with: negative for media addresses
 * @property expiresAtMillis local time at which the server forgets it
 * @property renewAtMillis local time from which the next key is made ahead
 * @property bindExpiresAt `expires_at` of its binding, server time in unix seconds
 */
@InternalKtprotoApi
public class BoundTemporaryKey(
    public val key: AuthKey,
    public val handshakeDcId: Int,
    public val expiresAtMillis: Long,
    public val renewAtMillis: Long,
    public val bindExpiresAt: Int,
    public val salt: Long,
    public val futureSalts: List<FutureSalt>,
)

/** receives one line per protocol event; used for the live log of the sample app */
public fun interface ProtocolLogger {
    /** called with a human readable description of a protocol event */
    public fun log(line: String)
}

/** connection state of a session */
public enum class SessionState { Connecting, Connected, Disconnected, Closed }

/** notable session events */
public sealed interface SessionEvent {
    /**
     * the server created a new session; updates may have been lost (`new_session_created`). not
     * emitted when a [Connected] for the same connection covers it: the caller's api call after
     * [Connected] runs in the new session
     */
    public data class NewSession(val firstMessageId: Long) : SessionEvent

    /**
     * a connection after the first one is ready: the server answered on it and, with pfs, its
     * temporary key is bound; also after the client started a new session on a connection. the
     * server sends updates only to the connection that last carried an api call, so the caller
     * makes one now, see https://core.telegram.org/api/updates#subscribing-to-updates.
     * [connection] counts the connections of this session
     */
    public data class Connected(val connection: Int) : SessionEvent

    /** the server does not know the auth key any more: without pfs a second transport error -404 in a row, plaintext anyone on the path can send; with pfs `ENCRYPTED_MESSAGE_INVALID` on binding, encrypted with the temporary key (a -404 there only renews the temporary key) */
    public data object AuthKeyInvalid : SessionEvent

    /** the salts of the auth key changed; stored with the key so a restored session skips `bad_server_salt` */
    public data class SaltsChanged(val salts: ServerSalts) : SessionEvent

    /** the bound temporary key in use or its salts changed: a client that stores it skips the key exchange on its next start */
    @InternalKtprotoApi
    public class TemporaryKeyChanged(public val key: BoundTemporaryKey) : SessionEvent

    /** the server no longer knows the temporary key [keyId] made for [handshakeDcId] or its binding (-404, `AUTH_KEY_PERM_EMPTY`): a stored copy must go */
    public data class TemporaryKeyLost(val handshakeDcId: Int, val keyId: Long) : SessionEvent
}

/**
 * the salt in use and the future salts with their validity (unix seconds) from `get_future_salts`
 * see https://core.telegram.org/mtproto/service_messages#request-for-several-future-salts
 */
public data class ServerSalts(val current: Long, val future: List<FutureSalt> = emptyList())

/**
 * an encrypted MTProto 2.0 session, see https://core.telegram.org/mtproto/description
 *
 * [authKey] is the permanent key. without [temporaryKeys] messages are encrypted with it; with
 * them every connection gets a temporary key bound to it (perfect forward secrecy).
 * [connectionInit] wraps the first api call after each new or newly bound key. [resumeKey], a
 * bound temporary key of an earlier session of [authKey] ([boundKey]), saves the key exchange.
 * [dcAnswers], shared by the sessions of a dc, tells a file session whether the dc answers the others. [layerResets],
 * shared by the sessions of a client, bounds how often an answer of an older layer makes them start over.
 * [dispatcher] runs the session's coroutines; a test pins them to one thread to order them
 */
@InternalKtprotoApi
public class MtProtoSession(
    private val authKey: AuthKey,
    initialSalt: Long,
    private val messageIds: MessageIdGenerator,
    private val random: RandomSource,
    private val connect: suspend () -> MtProtoTransport,
    private val config: SessionConfig = SessionConfig(),
    private val logger: ProtocolLogger? = null,
    private val clock: Clock = Clock.System,
    initialFutureSalts: List<FutureSalt> = emptyList(),
    private val temporaryKeys: TemporaryKeys? = null,
    private val connectionInit: ConnectionInit? = null,
    resumeKey: BoundTemporaryKey? = null,
    private val dcAnswers: DcAnswers? = null,
    private val layerResets: LayerResets = LayerResets(),
    dispatcher: CoroutineDispatcher = Dispatchers.Default,
) {
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val events = Channel<Event>(Channel.UNLIMITED)

    private val stateFlow = MutableStateFlow(SessionState.Connecting)

    /** current connection state */
    public val state: StateFlow<SessionState> = stateFlow.asStateFlow()

    private val unhandledFlow = MutableSharedFlow<ByteArray>(extraBufferCapacity = 1024, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /** serialized objects pushed by the server that are not service messages, such as `Updates` */
    public val unhandled: SharedFlow<ByteArray> = unhandledFlow.asSharedFlow()

    /**
     * takes each object [unhandled] gets (pushes), on the receiving side and in the order of everything the session receives,
     * answers handed to `invoke`'s `onAnswer` included
     */
    @Volatile
    public var onUnhandled: ((ByteArray) -> Unit)? = null

    private val eventFlow = MutableSharedFlow<SessionEvent>(extraBufferCapacity = 64)

    /** notable session events */
    public val sessionEvents: SharedFlow<SessionEvent> = eventFlow.asSharedFlow()

    private val gettingThroughFlow = MutableStateFlow(true)

    /**
     * false from a call's ping that got no pong in time (or a temporary key exchange of the main session that timed out)
     * until something the session sent is answered again (a pong, a result, an ack, a quick ack): the path to the dc is
     * throttled, a black hole or its uplink stalls. pushes do not count, a downlink that works says nothing of the uplink.
     * true again once the session closes
     */
    public val gettingThrough: StateFlow<Boolean> = gettingThroughFlow.asStateFlow()

    /** how far the server's clock is ahead of this device's, in ms, as its key exchange, `bad_msg_notification`s and msg_ids set it */
    public val timeOffsetMillis: Long get() = messageIds.timeOffsetMillis


    private var sessionId: Long = random.nextLong()
    private val seqNo = SeqNoGenerator()

    init {
        // ids of the key exchange may come from a clock the server time has corrected since
        messageIds.newSession()
    }

    @Volatile
    private var serverSalt: Long = initialSalt
    private var futureSalts: List<FutureSalt> = initialFutureSalts.sortedBy { it.validSince.toLong() and 0xFFFFFFFFL }
    private var transport: MtProtoTransport? = null
    private var connectionId = 0
    private val outbox = ArrayDeque<Pending>()
    private val resendSameId = ArrayDeque<Pending>()
    private val sent = HashMap<Long, Pending>()
    // the msg_ids api calls went out under before they were sent again with new ones: telegram may
    // still answer an earlier one, which then completes the call (until it is answered or dropped)
    private val resent = HashMap<Long, Pending>()
    // with a logger: the msg_ids of the calls their callers gave up after they went out, with what they were, so a late
    // answer reads as one to a cancelled call; the oldest go past MAX_CANCELLED
    private val cancelled = object : LinkedHashMap<Long, String>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, String>): Boolean = size > MAX_CANCELLED
    }
    private val containers = LinkedHashMap<Long, List<Long>>()
    // the msgs_state_req out by the msg_ids they ask about, oldest first ([askState])
    private val stateRequests = object : LinkedHashMap<Pending, List<Long>>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Pending, List<Long>>): Boolean = size > MAX_STATE_REQUESTS
    }
    // the payloads sent with the quick ack flag on the current connection by their token, oldest first
    private val quickAcks = LinkedHashMap<Int, QuickAckWait>()
    private val pendingAcks = ArrayList<Long>()
    private var firstAckPendingAt = 0L
    private val received = RecentIds(capacity = 1000)
    // outer messages on the current connection refused as repeated (or with an even msg_id)
    private var repeats = 0
    private var lastPingAt = 0L
    private var lastReceivedAt = 0L
    private var closed = false

    // a call went out with the ping probePing beside it at probeSentAt (0: none) on a connection that had read probeBytes
    // then; probeSentAt moves on while a frame arrives, while answers to the session's own messages arrive and when the
    // server quick-acks the payloads, probeStartedAt stays for the log, probeTimeout is its wait. probeFresh: a new message
    // came on the connection since (its downlink works); probeAnswered: one of them answered something the session sent
    // (the downlink is busy with its answers, the pong comes behind them); probeHedged: a second connection was asked for
    // beside it
    private var probeSentAt = 0L
    private var probeStartedAt = 0L
    private var probeBytes = 0L
    private var probeTimeout = 0L
    private var probePing: Pending? = null
    private var probeFresh = false
    private var probeAnswered = false
    private var probeHedged = false

    // the bytes the connection had read at lastReceivedAt: more since then are a frame still arriving
    private var receivedBytes = 0L

    // the session's round trip time and the waits taken from it
    private val roundTrips = RoundTripTimes(config.answerTimeoutMillis, config.maxAnswerTimeoutMillis)

    // the server answered a quick ack in this session: payloads it did not confirm are still on their way up
    private var quickAcksSeen = false

    // the connection a second one was dialed beside: read on until it is quiet, its own calls answered or moved
    private var draining: Draining? = null

    // the connection whose small calls move to the current one once a message comes on it ([moveCalls]); 0 for none
    private var moveFrom = 0

    // calls wait in [sent] as [HELD] for the current connection to answer ([orphan], [releaseHeld])
    private var holding = false

    // calls the server took on a connection that ended wait for their answers: it is asked about them once the current
    // connection answers ([onCurrentAnswered])
    private var askOnAnswer = false

    // the payload that carried probePing, whose quick ack shows the server has it
    private var probeWait: QuickAckWait? = null

    // a message being processed answered something the session sent (a result, a pong, an ack, a notice about it)
    private var answeredSomething = false

    private var saltsRequest: Pending? = null
    private var saltsRequestedAt = 0L

    // the key messages are encrypted with: the permanent key, or with pfs the temporary one
    private var key: AuthKey = authKey

    @Volatile
    private var temporaryKeyNeeded = temporaryKeys != null

    @Volatile
    private var temporaryExpiresAtMillis = 0L

    // the handshake dc id the temporary key in use was made for, 0 before the first one
    @Volatile
    private var temporaryDcId = 0
    private var bound = temporaryKeys == null
    private var bindPending: Pending? = null
    private var bindExpiresAt = 0
    private var rebindAtMillis = 0L

    // no answer yet to a call carrying initConnection in this session: every api call carries it
    private var initNeeded = connectionInit != null

    // SessionEvent.Connected: a connection was ready before, so the next ones are reported; the
    // current connection (or new session on it) still owes its report; after the report -1 turns
    // into 0 and then into the id of the first packet sent after it
    private var hadReadyConnection = false
    private var readyReportOwed = false
    private var firstPacketAfterReport = -1L

    // without pfs: a -404 came and no new message decrypted since, so a second one means the key is lost
    private var notFoundAgainIsFatal = false
    private val forceRenewMillis = minOf(FORCE_RENEW_MILLIS, config.temporaryKeySeconds * 100L)
    private val renewAheadMillis = minOf(RENEW_AHEAD_MILLIS, config.temporaryKeySeconds * 250L)
    private val renewJitterMillis = minOf(RENEW_JITTER_MILLIS, config.temporaryKeySeconds * 1000L / 24)
    private val renewRetryMillis = minOf(RENEW_RETRY_MILLIS, config.temporaryKeySeconds * 1000L / 24)

    // renewal ahead of expiry: the next temporary key is made on its own connection from renewAtMillis on;
    // once it is ready the session stops sending new messages, waits for the answers in flight on the
    // old key and then continues on the new connection with the new key
    private var renewAtMillis = Long.MAX_VALUE
    private var nextKeyJob: Job? = null
    private var nextKeyGeneration = 0
    private var nextKey: NextKey? = null
    private var nextKeyReadyAt = 0L

    init {
        if (resumeKey != null && temporaryKeys != null) {
            key = resumeKey.key
            temporaryKeyNeeded = false
            bound = true
            temporaryExpiresAtMillis = resumeKey.expiresAtMillis
            renewAtMillis = resumeKey.renewAtMillis
            bindExpiresAt = resumeKey.bindExpiresAt
            serverSalt = resumeKey.salt
            futureSalts = resumeKey.futureSalts
            temporaryDcId = resumeKey.handshakeDcId
        }
    }

    // what boundKey hands on, refreshed by the actor after every batch of events
    @Volatile
    private var handedKey: BoundTemporaryKey? = resumeKey?.takeIf { temporaryKeys != null }

    /** the salt currently used for outgoing messages */
    public val currentSalt: Long get() = serverSalt

    private class Pending(
        var body: ByteArray,
        describe: () -> String,
        val decode: (TlReader) -> Any?,
        val deferred: CompletableDeferred<Any?>,
        // not content-related: no ack and no answer completes it, so it is sent once and forgotten
        val contentRelated: Boolean = true,
        // an api call, which may carry initConnection
        val function: TlFunction<*>? = null,
        // builds the body for a msg_id (the binding message must contain it)
        val build: ((Long) -> ByteArray)? = null,
        // false for a ping: a lost one is not sent again, the next ping goes out on its own
        val resend: Boolean = true,
        // takes the result on the receiving side, before the caller resumes
        val onAnswer: ((Any?) -> Unit)? = null,
    ) {
        // the request as the log names it, made when a line first needs it: a request's text can be long
        val description: String by lazy(describe)

        // the constructor of the request as made, before any initConnection wrapper; 0 for a built body
        val request: Int = if (body.size >= 4) TlReader(body).peekInt() else 0
        var messageId = 0L
        var seqNo = 0
        var sentAt = 0L
        // the connection it last went out on; 0 once that connection ended while the server had it already ([acked]),
        // [HELD] while it waits for the current connection to answer after a stall
        var connection = 0
        var acked = false
        var wrap = Wrap.NONE
        var retried = false
        // the msg_ids it had before it was sent again under a new one, keys of [resent]
        var earlierIds: ArrayList<Long>? = null
    }

    // how an api call goes out: as made, or carrying initConnection
    private enum class Wrap { NONE, INIT }

    // createdAtMillis: the session clock when the exchange started, which the server's expiry counts from
    private class TemporaryKey(val result: AuthKeyResult, val expiresAt: Int, val createdAtMillis: Long, val handshakeDcId: Int)

    private class NextKey(val transport: MtProtoTransport, val connection: Int, val key: TemporaryKey)

    // a payload sent as [messageId] with the quick ack flag, carrying the content messages [messageIds]
    // sentAt: when its write ended
    private class QuickAckWait(val token: Int, val messageId: Long, val messageIds: List<Long>, val bytes: Int, var sentAt: Long, val connection: Int)

    // a connection a second one was dialed beside, read until it is done; lastActivity: when its bytes last moved
    private class Draining(val transport: MtProtoTransport, val connection: Int, var lastActivity: Long, var bytes: Long)

    private sealed interface Event {
        class Send(val pending: Pending) : Event
        class Cancel(val pending: Pending) : Event
        class Incoming(val payload: ByteArray, val connection: Int, val paddedTransport: Boolean) : Event
        // temporaryKey: made on this connection; sharedKey: another session's bound key for its address, taken up instead;
        // beside: dialed while the current connection stays open ([hedges])
        class Connected(val transport: MtProtoTransport, val connection: Int, val temporaryKey: TemporaryKey?, val sharedKey: BoundTemporaryKey? = null, val beside: Boolean = false) : Event
        class Disconnected(val connection: Int, val cause: Throwable) : Event
        class NotFound(val cause: TransportErrorException) : Event
        class NextKeyReady(val next: NextKey, val generation: Int) : Event
        class NextKeyFailed(val generation: Int) : Event
        class QuickAck(val token: Int, val connection: Int) : Event
        data object Tick : Event
        data object Check : Event
        data object ResetLayer : Event
        data object Close : Event
    }

    private var actorJob: Job? = null

    // the earliest deadline of onTick and of the acks in flush, set by the actor after every batch of events
    private val deadline = MutableStateFlow(Long.MAX_VALUE)

    /** starts the connection loop and the actor */
    public fun start() {
        check(actorJob == null) { "already started" }
        actorJob = scope.launch { runActor() }
        scope.launch { runConnectionLoop() }
        scope.launch {
            // a new deadline replaces the wait for the old one; without one nothing wakes the actor
            deadline.collectLatest { at ->
                if (at == Long.MAX_VALUE) return@collectLatest
                clock.delayUntil(at)
                events.trySend(Event.Tick)
            }
        }
    }

    /**
     * sends [function] and suspends until its result arrives; a request over about 1 mb fails with
     * [RequestTooLargeException] without being sent. [onAnswer] takes the result as it is received, in the order of everything
     * the session receives (pushes reach [onUnhandled] the same way) and before the caller resumes, whose dispatcher may be busy
     */
    public suspend fun <R> invoke(function: TlFunction<R>, onAnswer: ((R) -> Unit)? = null): R {
        val body = function.toByteArray()
        // sent anyway, it would be sent again after every reconnect
        if (body.size > MAX_REQUEST_BYTES) throw RequestTooLargeException(body.size, MAX_REQUEST_BYTES)
        val deferred = CompletableDeferred<Any?>()
        @Suppress("UNCHECKED_CAST")
        val pending = Pending(body, { describe(function) }, { function.decodeResult(it) }, deferred, function = function, onAnswer = onAnswer?.let { take -> { value -> take(value as R) } })
        if (!events.trySend(Event.Send(pending)).isSuccess) throw SessionClosedException()
        try {
            @Suppress("UNCHECKED_CAST")
            return deferred.await() as R
        } catch (e: CancellationException) {
            events.trySend(Event.Cancel(pending))
            throw e
        }
    }

    /** closes the session; pending requests fail with [SessionClosedException] */
    public fun close() {
        events.trySend(Event.Close)
    }

    /**
     * reconnects at once, e.g. after the network changed: a reconnect wait ends and its backoff
     * starts over, a current connection is dropped; unanswered requests are sent again
     */
    public fun reconnectNow() {
        // the connections open now, taken before the wake and with adopt shut out: the loop may dial and take the next one
        // before this goes on, and dropping that one left the session waiting out its backoff (journal 0242)
        val open = synchronized(loopLock) { loopTransports.toList().also { wake.trySend(Unit) } }
        if (open.isNotEmpty()) log("reconnecting now")
        open.forEach { it.close() }
    }

    /**
     * checks the connection now, e.g. when the app comes back to the foreground: a ping goes out, and when its pong does not
     * come within the answer timeout (at least [SessionConfig.answerTimeoutMillis]) a second connection replaces it
     */
    public fun checkConnection() {
        events.trySend(Event.Check)
    }

    /**
     * an update named [constructorId], a constructor this schema lacks, which telegram sends from an older layer at times
     * (in [what]): as for a 500 error the session reconnects and its next call carries initConnection again; the caller
     * then asks for what it missed (`updates.getDifference` after [SessionEvent.Connected]). an undecodable answer to a call
     * does the same by itself and sends the call again. false, and nothing done, within
     * [SessionConfig.layerResetIntervalMillis] of the last time for this key, see https://core.telegram.org/api/invoking#layers
     */
    public fun olderLayer(constructorId: Int, what: String): Boolean {
        if (connectionInit == null || !mayResetLayer(constructorId, what)) return false
        events.trySend(Event.ResetLayer)
        return true
    }

    private fun mayResetLayer(constructorId: Int, what: String): Boolean {
        val name = "0x${constructorId.toUInt().toString(16)} in $what"
        if (!layerResets.take(authKey.id, clock.nowMillis(), config.layerResetIntervalMillis)) {
            log("<- $name, a constructor of an older layer, again within ${config.layerResetIntervalMillis / 60_000} min of the last reconnect for it: no new connection")
            return false
        }
        log("<- $name, a constructor of an older layer: a new connection, initConnection again")
        return true
    }

    // in the actor: the next call carries initConnection, on a new connection
    private fun resetLayer() {
        initLost()
        reconnectNow()
    }

    /**
     * the network may be back, e.g. the default network gained internet again: a reconnect wait
     * ends now, an open connection stays and the backoff goes on growing if the attempt fails
     * (only what waits is connected). only a call
     * during the failed attempt or the wait after it counts, and the attempt it starts comes at least
     * [SessionConfig.reconnectDelayMillis] after the one before
     */
    public fun retryNow() {
        retry.trySend(Unit)
    }

    /** the bound temporary key in use with its salts, for the next session of the same permanent key; null without one */
    public fun boundKey(): BoundTemporaryKey? = handedKey

    private val delivered = AtomicLong()

    /** bytes of the payloads the server confirmed with a quick ack so far: what the uplink delivered */
    public val deliveredBytes: Long get() = delivered.get()

    // a connection the loop reads, by its own coroutine, so a second one can be dialed while it is read on
    private class Reading(val transport: MtProtoTransport, val connection: Int, val openedAt: Long, val end: Deferred<ReadEnd>)

    // how reading a connection ended: [lost] is its failure, null after a transport error; [closed]: the session closed
    private class ReadEnd(val closed: Boolean, val lost: Throwable?)

    private suspend fun runConnectionLoop() {
        var backoff = config.reconnectDelayMillis
        var handed: NextKey? = null
        var reading: Reading? = null
        while (scope.isActive) {
            val current = reading
            if (current != null) {
                // the actor may ask for a second connection beside this one ([stall]); this one is read on meanwhile, and
                // after the second opened it is read on its own until it ends or the actor closes it
                val beside = select<Int?> {
                    current.end.onJoin { null }
                    hedges.onReceive { it }
                }
                if (beside != null) {
                    if (beside == current.connection && !current.end.isCompleted) dialBeside()?.let { reading = it }
                    continue
                }
                reading = null
                val end = current.end.await()
                if (end.closed) return
                // a frame alone proves nothing, anyone on the path can send one: the connection worked once a
                // message of it decrypted, which the actor knows after it took every frame read
                awaitDrained()
                // callbacks while the connection was up say nothing about the network after it went down
                retry.tryReceive()
                end.lost?.let { retryIfSwitched(it) }
                val id = current.connection
                val worked = authenticatedConnection == id
                if (worked) {
                    backoff = config.reconnectDelayMillis
                    switchedBefore = false
                    failures = 0
                } else {
                    failures++
                }
                // the actor closes the old connection only after handing over the next one
                handed = handoff.tryReceive().getOrNull()
                if (handed == null) {
                    if (worked && (System.nanoTime() - current.openedAt) / 1_000_000 >= STABLE_CONNECTION_MILLIS) {
                        // a connection that worked for a while went down: the first try is at once, the backoff is for the ones after it
                        wake.tryReceive()
                    } else if (!worked && unansweredConnection == id) {
                        // the session ended it after a call's ping got no answer. the main session dials again after a fixed
                        // second (a growing wait left it waiting 16 to 36 s after
                        // the radio came back); file sessions back off, so the many of a throttled dc do not all dial
                        backoff = if (config.fileSession) pause(backoff) else pauseAfterSilence()
                    } else if (!worked && current.transport.bytesRead == 0L) {
                        backoff = pauseAfterSilence()
                    } else {
                        backoff = pause(backoff)
                    }
                }
                continue
            }
            val id: Int
            val t: MtProtoTransport
            val next = handed
            handed = null
            if (next != null) {
                // the actor moved to the connection of the next temporary key: receive on it
                id = next.connection
                t = next.transport
                if (!adopt(t)) return
            } else {
                loopState(SessionState.Connecting)
                id = connectionIds.incrementAndGet()
                // only a network change during this attempt or the wait after it can cut that wait short
                retry.tryReceive()
                attemptStartedAt = System.nanoTime()
                t = try {
                    dial() ?: continue
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    log("connect failed: ${e.message}")
                    loopState(SessionState.Disconnected)
                    retryIfSwitched(e)
                    failures++
                    backoff = pause(backoff)
                    continue
                }
                if (wake.tryReceive().isSuccess) {
                    // reconnectNow during connect: this connection may use the network that went away
                    drop(t)
                    backoff = config.reconnectDelayMillis
                    continue
                }
                var shared: BoundTemporaryKey? = null
                val temporary = if (temporaryKeys != null && needsNewKey(temporaryKeys)) {
                    try {
                        shared = sharedKey(temporaryKeys)
                        if (shared != null) null else createTemporaryKey(t, temporaryKeys)
                    } catch (e: CancellationException) {
                        t.close()
                        throw e
                    } catch (e: Exception) {
                        log("temporary key exchange failed: ${e.message}")
                        drop(t)
                        loopState(SessionState.Disconnected)
                        retryIfSwitched(e)
                        failures++
                        // no answer within a step: the exchange starts over on a new connection, after the fixed second of
                        // the main session (its steps already waited as long as its round trips allow) or a growing wait of
                        // a file session, which tells nobody that the path is throttled
                        val timedOut = e is AuthKeyExchangeException && e.cause is TimeoutCancellationException
                        if (timedOut) {
                            roundTrips.stalled()
                            if (!config.fileSession) gettingThroughFlow.value = false
                        }
                        backoff = when {
                            t.bytesRead == 0L && !timedOut -> pauseAfterSilence()
                            timedOut && !config.fileSession -> pauseAfterSilence()
                            else -> pause(backoff)
                        }
                        continue
                    }.also { temporaryKeyNeeded = false }
                } else {
                    null
                }
                // a connection that opened while the session closed: nobody is going to use it
                if (!report(Event.Connected(t, id, temporary, shared))) return t.close()
            }
            reading = startReading(t, id)
        }
    }

    /**
     * reads [t] in a coroutine of its own until it ends. it starts even when the session closes first ([CoroutineStart.ATOMIC]):
     * cancelled unstarted, the connection's end was never read, closed nor handed back ([release]) by its reader (journal 0231)
     */
    // ATOMIC is a delicate api: a coroutine started so runs its body even when cancelled first, which is the point here
    @OptIn(DelicateCoroutinesApi::class)
    private fun startReading(t: MtProtoTransport, id: Int): Reading =
        Reading(t, id, System.nanoTime(), scope.async(start = CoroutineStart.ATOMIC) { read(t, id) })

    /** hands every frame of [t] to the actor; the end, with a failure, goes to the actor too */
    private suspend fun read(t: MtProtoTransport, id: Int): ReadEnd {
        try {
            while (true) {
                when (val packet = t.receive()) {
                    is TransportPacket.Payload -> {
                        admit(packet.bytes.size)
                        if (!report(Event.Incoming(packet.bytes, id, t.protocol == TransportProtocol.PaddedIntermediate))) {
                            t.close()
                            return ReadEnd(closed = true, lost = null)
                        }
                    }
                    is TransportPacket.QuickAck -> if (!report(Event.QuickAck(packet.token, id))) {
                        t.close()
                        return ReadEnd(closed = true, lost = null)
                    }
                    is TransportPacket.Error -> throw TransportErrorException(-packet.code)
                }
            }
        } catch (e: CancellationException) {
            t.close()
            throw e
        } catch (e: TransportErrorException) {
            t.close()
            if (e.code == 404 && temporaryKeys != null) {
                // temporary keys live in the server's ram and may vanish at any time
                log("temporary key unknown to the server, creating a new one")
                keyLost()
                temporaryKeyNeeded = true
            }
            if (!report(Event.Disconnected(id, e))) return ReadEnd(closed = true, lost = null)
            if (e.code == 404 && temporaryKeys == null) report(Event.NotFound(e))
            return ReadEnd(closed = false, lost = null)
        } catch (e: Exception) {
            t.close()
            return ReadEnd(closed = !report(Event.Disconnected(id, e)), lost = e)
        } finally {
            release(t)
        }
    }

    /**
     * a second connection beside the one read now, which the actor found stalled ([stall]): the actor moves the small calls
     * to it and reads the first one on. null when it did not open; the first one goes on alone then
     */
    private suspend fun dialBeside(): Reading? {
        // a new or another key starts a new server session anyway: the loop dials as after a lost connection
        if (temporaryKeys != null && needsNewKey(temporaryKeys)) return null
        val id = connectionIds.incrementAndGet()
        val t = try {
            dial() ?: return null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log("the second connection failed: ${e.message}")
            return null
        }
        if (!report(Event.Connected(t, id, null, beside = true))) {
            drop(t)
            return null
        }
        return startReading(t, id)
    }

    /** the connection just dialed needs a temporary key of its own: none yet, one about to expire or one for the other kind of address */
    private fun needsNewKey(keys: TemporaryKeys): Boolean =
        temporaryKeyNeeded || clock.nowMillis() >= temporaryExpiresAtMillis - forceRenewMillis || madeForOtherAddress(keys)

    /**
     * waits until the frames read but not taken by the actor leave room for [size] more bytes, then
     * counts them: the reader stops reading the socket instead of queueing whatever arrives. one
     * frame always fits, a frame may be up to `MAX_PACKET_SIZE`
     */
    private suspend fun admit(size: Int) {
        while (true) {
            val queued = queuedBytes.get()
            if (queued == 0L || queued + size <= MAX_QUEUED_FRAME_BYTES) break
            drained.receive()
        }
        queuedBytes.addAndGet(size.toLong())
    }

    /** waits until the actor took every frame read */
    private suspend fun awaitDrained() {
        while (queuedBytes.get() > 0L) drained.receive()
    }

    /** the actor took a frame of [size] bytes */
    private fun taken(size: Int) {
        queuedBytes.addAndGet(-size.toLong())
        drained.trySend(Unit)
    }

    /**
     * [connect], given up when [reconnectNow] wakes the loop meanwhile (null): the dial may use the network that went away.
     * the connection is the loop's ([adopt]) once it opened, before the coroutines hand it on: a shutdown that cancels them
     * meanwhile loses it on the way and still closes it, and one that opens after the shutdown is closed at once
     */
    private suspend fun dial(): MtProtoTransport? = supervisorScope {
        var opened: MtProtoTransport? = null
        val dialing = async { connect().also { if (!adopt(it)) throw CancellationException("the session is closed") else opened = it } }
        val woken = select {
            dialing.onJoin { false }
            wake.onReceive { true }
        }
        if (!woken) return@supervisorScope dialing.await()
        log("reconnecting now, giving up the connect under way")
        dialing.cancel()
        dialing.join()
        // one that opened anyway, also just before, is not used either
        opened?.let { drop(it) }
        null
    }

    /** the loop takes [t] as one of its connections; false, with [t] closed, once the session shut down: nobody would close it */
    private fun adopt(t: MtProtoTransport): Boolean {
        synchronized(loopLock) {
            if (!loopClosed) {
                loopTransports += t
                return true
            }
        }
        t.close()
        return false
    }

    /** the loop is done with [t], which it closed */
    private fun release(t: MtProtoTransport) {
        synchronized(loopLock) { loopTransports -= t }
    }

    /** closes [t], a connection of the loop it does not go on with */
    private fun drop(t: MtProtoTransport) {
        t.close()
        release(t)
    }

    /**
     * hands [event] from the connection loop to the actor; false once the session is closed, the
     * only way to fail on an unbounded channel. `send` would throw there if the scope is not
     * cancelled yet, and the exception would escape the scope
     */
    private fun report(event: Event): Boolean = events.trySend(event).isSuccess

    /** a state change of the connection loop; [SessionState.Closed] stays */
    private fun loopState(state: SessionState) {
        stateFlow.update { if (it == SessionState.Closed) it else state }
    }

    /**
     * waits [backoff] or until [reconnectNow] or [retryNow]; returns the next backoff. past the first step the wait is up to a
     * quarter longer at random, so the sessions of a dc that failed together do not dial again together. an attempt a
     * retry starts comes at least [SessionConfig.reconnectDelayMillis] after the one before, so
     * network callbacks cannot make attempts faster than the first step of the backoff
     */
    private suspend fun pause(backoff: Long): Long {
        val wait = if (backoff > config.reconnectDelayMillis) backoff + (random.nextLong() ushr 1) % (backoff / 4 + 1) else backoff
        log("next connect in ${delayText(wait)}, attempt ${failures + 1}")
        val woken = withTimeoutOrNull(wait) {
            select {
                wake.onReceive { true }
                retry.onReceive { false }
            }
        }
        if (woken == true) return config.reconnectDelayMillis
        if (woken == false) {
            log("the network changed, connecting again")
            val floor = config.reconnectDelayMillis - (System.nanoTime() - attemptStartedAt) / 1_000_000
            if (floor > 0 && withTimeoutOrNull(floor) { wake.receive() } != null) return config.reconnectDelayMillis
        }
        return minOf(backoff * 2, config.maxReconnectDelayMillis)
    }

    /**
     * the wait after a connection that connected and ended before a single byte came back: [SessionConfig.reconnectDelayMillis],
     * and the backoff starts over, which it returns. a vpn that takes every tcp connect on the phone and ends some of them
     * when its upstream fails does that to a share of all connections, and the next one mostly works: a growing wait would
     * leave the session waiting 16 or 30 s for nothing, so the session dials again after a fixed second after such a
     * connection, and the dialer tries the next
     * address first. a connect that fails, a connection that got bytes but never a message that decrypted (junk, -404) and
     * one the session ended because a call got no answer still back off ([pause])
     */
    private suspend fun pauseAfterSilence(): Long {
        pause(config.reconnectDelayMillis)
        return config.reconnectDelayMillis
    }

    // the last failure was a network switch already: a second one in a row waits out the backoff
    private var switchedBefore = false

    // attempts in a row that failed or gave a connection that did not work, for the log of the next one
    private var failures = 0

    /**
     * a failure whose cause is the local network going away under the socket (`ECONNABORTED`,
     * "Software caused connection abort": a vpn or the default network switched) ends the wait
     * after it like [retryNow], once in a row; nothing on the path can make the kernel say it
     */
    private fun retryIfSwitched(failure: Throwable) {
        val switched = generateSequence(failure) { it.cause }.take(8).any { cause ->
            val text = cause.message.orEmpty()
            "ECONNABORTED" in text || "Software caused connection abort" in text
        }
        if (switched && !switchedBefore) {
            log("the network switched under the connection")
            retry.trySend(Unit)
        }
        switchedBefore = switched
    }

    /**
     * runs the key exchange with `p_q_inner_data_temp_dc` on [t], see https://core.telegram.org/mtproto/auth_key. a step
     * waits four round trips of the session (4 to 12 s by default, [RoundTripTimes.exchangeStepTimeout]), not a fixed 15 s,
     * and its answer is a round trip sample
     */
    private suspend fun createTemporaryKey(t: MtProtoTransport, keys: TemporaryKeys): TemporaryKey {
        val expiresIn = config.temporaryKeySeconds
        val startedAt = messageIds.localMillis()
        val createdAt = clock.nowMillis()
        val dcId = keys.handshakeDcId()
        val result = AuthKeyExchange(
            t, keys.serverKeys, dcId, random, messageIds, stepTimeoutMillis = roundTrips.exchangeStepTimeout(), expiresIn = expiresIn,
            listener = { log("temporary key: $it") },
            onRoundTrip = { roundTrips.record(it) },
        ).run()
        // expires_at counts from the request, in server time
        val expiresAt = (startedAt + messageIds.timeOffsetMillis) / 1000 + expiresIn
        return TemporaryKey(result, expiresAt.toInt(), createdAt, dcId)
    }

    /**
     * the bound key another session of the dc uses for the address just dialed ([TemporaryKeys.boundKey]), taken up instead of
     * a key exchange there: a file session that leaves a dead media address for the regular one would otherwise run four round
     * trips of a fresh exchange over a path that is failing. not the key this session lost, nor one about to expire
     */
    private suspend fun sharedKey(keys: TemporaryKeys): BoundTemporaryKey? {
        val dialed = keys.handshakeDcId()
        val shared = keys.boundKey(dialed) ?: return null
        if (shared.handshakeDcId != dialed || shared.key.id == lostKeyId || clock.nowMillis() >= shared.expiresAtMillis - forceRenewMillis) return null
        log("going on with the bound temporary key of dc $dialed another session uses")
        return shared
    }

    // the bound key the server lost (-404, AUTH_KEY_PERM_EMPTY) under this session: another session may still hand it on
    @Volatile
    private var lostKeyId = 0L

    /** the server lost the bound key in use: its stored copy goes ([SessionEvent.TemporaryKeyLost]), and this session takes it up no more */
    private fun keyLost() {
        val lost = handedKey ?: return
        lostKeyId = lost.key.id
        eventFlow.tryEmit(SessionEvent.TemporaryKeyLost(lost.handshakeDcId, lost.key.id))
    }

    /**
     * the key in use was made for the other kind of address (media or regular) than the one just
     * dialed: telegram keeps the temporary keys of media addresses apart, so the address gets a key
     * of its own or the one bound there already
     */
    private fun madeForOtherAddress(keys: TemporaryKeys): Boolean {
        val made = temporaryDcId
        val dialed = keys.handshakeDcId()
        if (made == 0 || made == dialed) return false
        log("the temporary key is for dc $made, dialed dc $dialed: a key of that address is needed")
        return true
    }

    private val connectionIds = AtomicInteger()

    // the connection of the next temporary key, from the actor to the connection loop
    private val handoff = Channel<NextKey>(Channel.CONFLATED)

    // the connection the actor wants a second one dialed beside ([stall]), from the actor to the connection loop
    private val hedges = Channel<Int>(Channel.CONFLATED)

    private val wake = Channel<Unit>(Channel.CONFLATED)
    private val retry = Channel<Unit>(Channel.CONFLATED)

    // System.nanoTime() when the connection loop last started to dial, for the floor of retries in [pause]
    @Volatile
    private var attemptStartedAt = 0L

    // bytes of the frames the reader handed to the actor and the actor has not taken yet ([admit])
    private val queuedBytes = AtomicLong()
    private val drained = Channel<Unit>(Channel.CONFLATED)

    // the last connection on which a message decrypted and was new: only that resets the backoff
    @Volatile
    private var authenticatedConnection = 0

    // the last connection the actor ended because a call's ping got no answer: the loop backs off after it
    @Volatile
    private var unansweredConnection = 0

    // the connections of the loop from the moment their connect returned ([adopt]) until the loop closed them, written
    // under loopLock; loopClosed: the session shut down, a connection dialed now is closed
    private val loopTransports = HashSet<MtProtoTransport>()
    private var loopClosed = false
    private val loopLock = Any()


    private suspend fun runActor() {
        for (event in events) {
            var ticked = event === Event.Tick
            handle(event)
            // drain whatever else is ready, then send everything queued in one container
            while (true) {
                val next = events.tryReceive().getOrNull() ?: break
                if (next === Event.Tick) ticked = true
                handle(next)
            }
            if (closed) break
            flush(forceAcks = false)
            if (nextKey != null && sent.isEmpty() && resendSameId.isEmpty()) {
                // every answer of the old key arrived: acknowledge the last ones there, then move on
                if (pendingAcks.isNotEmpty()) flush(forceAcks = true)
                nextKey?.let { switchTo(it) }
                flush(forceAcks = false)
            }
            refreshHandedKey()
            var at = nextDeadline()
            if (ticked && at != Long.MAX_VALUE) {
                val now = clock.nowMillis()
                // a tick that returned early (reconnect, new key) left the rest due: look again shortly, not in a busy loop
                if (at <= now) at = now + RECHECK_MILLIS
            }
            deadline.value = at
        }
    }

    /** the earliest time [onTick] or the acks in [flush] have something to do; [Long.MAX_VALUE] for none */
    private fun nextDeadline(): Long {
        if (transport == null) return Long.MAX_VALUE
        var at = minOf(lastPingAt + config.pingIntervalMillis, saltsDueAt())
        // while a call's ping waits for its pong, its own timeout judges the connection, which may be longer than the grace
        at = if (probeSentAt != 0L) {
            minOf(at, probeDeadline())
        } else {
            minOf(at, lastReceivedAt + config.pingIntervalMillis + DEAD_CONNECTION_GRACE_MILLIS + 1)
        }
        draining?.let { at = minOf(at, it.lastActivity + drainingQuietMillis(it) + 1) }
        if (rebindAtMillis != 0L) at = minOf(at, rebindAtMillis)
        if (temporaryKeys != null && bound && !temporaryKeyNeeded) {
            at = minOf(at, temporaryExpiresAtMillis - forceRenewMillis)
            if (nextKey != null) {
                at = minOf(at, nextKeyReadyAt + MAX_HOLD_MILLIS + 1)
            } else if (nextKeyJob == null) {
                at = minOf(at, renewAtMillis)
            }
        }
        for (pending in sent.values) {
            // a ping is forgotten, the server is asked about a call it took on a connection that ended ([onTick])
            if (!pending.resend || pending.connection == 0) at = minOf(at, pending.sentAt + config.resendAfterMillis + 1)
        }
        // with pfs nothing but the binding goes out before it is bound, acks neither
        if (bound && pendingAcks.isNotEmpty()) at = minOf(at, firstAckPendingAt + config.ackDelayMillis)
        return at
    }

    /** when [fetchSaltsIfLow] asks for salts without being forced */
    private fun saltsDueAt(): Long {
        if (!config.fetchFutureSalts) return Long.MAX_VALUE
        val previous = saltsRequest
        if (previous != null && !previous.deferred.isCompleted) return Long.MAX_VALUE
        val refetchAt = if (previous != null) saltsRequestedAt + SALTS_REFETCH_MILLIS else Long.MIN_VALUE
        // local time from which fewer than MIN_FUTURE_SALTS (2) are left: the end of the second latest salt
        var latest = Long.MIN_VALUE
        var second = Long.MIN_VALUE
        for (salt in futureSalts) {
            val end = ((salt.validUntil.toLong() and 0xFFFFFFFFL) - SALT_MARGIN_SECONDS) * 1000 - messageIds.timeOffsetMillis
            if (end > latest) {
                second = latest
                latest = end
            } else if (end > second) {
                second = end
            }
        }
        return maxOf(refetchAt, second)
    }

    private suspend fun handle(event: Event) {
        if (closed) {
            if (event is Event.Send) event.pending.deferred.completeExceptionally(SessionClosedException())
            if (event is Event.Connected) event.transport.close()
            if (event is Event.NextKeyReady) event.next.transport.close()
            if (event is Event.Incoming) taken(event.payload.size)
            return
        }
        when (event) {
            is Event.Send -> outbox += event.pending
            is Event.Cancel -> {
                sent.remove(event.pending.messageId)
                if (logger != null && !event.pending.deferred.isCompleted) remember(event.pending)
                forgetEarlier(event.pending)
                outbox.remove(event.pending)
                resendSameId.remove(event.pending)
            }
            is Event.Connected -> onConnected(event)
            is Event.Disconnected -> when (event.connection) {
                connectionId -> {
                    log("disconnected: ${event.cause.message}")
                    transport = null
                    probeSentAt = 0L
                    probePing = null
                    stateFlow.value = SessionState.Disconnected
                    // unanswered calls go again on the old key over a new connection, with their ids
                    dropNextKey()
                }
                draining?.connection -> {
                    log("the connection beside the current one ended: ${event.cause.message}")
                    draining = null
                    orphan(event.connection)
                }
            }
            is Event.Incoming -> try {
                if (event.connection == connectionId) {
                    transport?.let { onPayload(event.payload, event.paddedTransport, event.connection, it) }
                } else {
                    draining?.takeIf { it.connection == event.connection }?.let { onPayload(event.payload, event.paddedTransport, event.connection, it.transport) }
                }
            } finally {
                taken(event.payload.size)
            }
            is Event.NotFound -> onNotFound(event.cause)
            is Event.NextKeyReady -> onNextKey(event)
            is Event.NextKeyFailed -> if (event.generation == nextKeyGeneration && nextKeyJob != null) {
                nextKeyJob = null
                renewAtMillis = clock.nowMillis() + renewRetryMillis
            }
            is Event.QuickAck -> onQuickAck(event)
            Event.Tick -> onTick()
            Event.Check -> transport?.let { if (bound && probeSentAt == 0L) probe(it, clock.nowMillis()) }
            Event.ResetLayer -> resetLayer()
            Event.Close -> shutdown(SessionClosedException())
        }
    }

    private fun onConnected(event: Event.Connected) {
        val old = transport
        // dialed beside a stalled connection, which stays open and is read on; a new key makes it useless
        val beside = event.beside && old != null && event.temporaryKey == null && event.sharedKey == null && bound && !temporaryKeyNeeded
        dropNextKey()
        // a handed over connection that the loop no longer needs
        handoff.tryReceive()
        val now = clock.nowMillis()
        val oldId = connectionId
        if (beside) {
            closeDraining()
            draining = Draining(old, oldId, now, old.bytesRead)
        } else {
            old?.close()
        }
        transport = event.transport
        connectionId = event.connection
        lastReceivedAt = now
        receivedBytes = event.transport.bytesRead
        lastPingAt = now
        probeSentAt = 0L
        probePing = null
        repeats = 0
        stateFlow.value = SessionState.Connected
        expectReady()
        val temporary = event.temporaryKey
        if (temporary != null) {
            installTemporaryKey(temporary)
        } else if (beside) {
            // its ping goes first; the small calls follow once something comes back on it ([moveCalls]), so a stall of every
            // connection does not queue a copy of them behind each new one
            moveFrom = oldId
            log("connection ${event.connection} opened beside connection $oldId")
            probe(event.transport, now)
        } else {
            var kept = false
            val shared = event.sharedKey
            if (shared != null) {
                takeSharedKey(shared)
            } else {
                moveFrom = draining?.connection ?: 0
                // what the server did not take may be lost with the previous connection: it goes again (pings excepted).
                // what it took is not sent again, its answer comes on this connection once the server sees the session on it
                kept = orphan(keep = draining?.connection ?: -1)
            }
            // the answer proves the key and makes the connection ready without waiting for a call; it also tells the
            // file sessions waiting for a session that got no answer before ([gettingThrough]) and has the server send
            // the answers it holds for the session here
            if (readyReportOwed || !gettingThroughFlow.value || kept || switching()) {
                if (bound) probe(event.transport, now) else enqueuePing()
            }
        }
        log("connected (session ${sessionId.toULong().toString(16)})")
        fetchSaltsIfLow(force = false)
    }

    /**
     * the calls out on connections that ended, all but those on the connection [keep] (or only those on [connection]):
     * what the server took waits for its answer ([onTick] asks the server about it after resendAfterMillis), what it did not
     * take goes again; true when one waits. after a stall (no answer to anything since a call's ping went unanswered) what
     * it did not take waits until the current connection answers ([releaseHeld]): the bytes of the ended connection may still
     * be on their way through the stalled tunnel and reach the server, whose answer then comes on the new connection, and a
     * copy behind each new connection only queued there ahead of everything written later (a 32 kb part went three more
     * times through a stalled one-queue uplink, ahead of the main session's read, in `UploadPaceTest`)
     */
    private fun orphan(connection: Int = 0, keep: Int = -1): Boolean {
        val now = clock.nowMillis()
        var waiting = false
        val hold = !gettingThroughFlow.value && transport != null && authenticatedConnection != connectionId
        val affected = sent.values.filter { if (connection != 0) it.connection == connection else it.connection != keep }.sortedBy { it.messageId }
        for (pending in affected) {
            sent.remove(pending.messageId)
            if (!pending.resend) continue
            if (pending.acked && pending !== bindPending) {
                pending.connection = 0
                pending.sentAt = now
                sent[pending.messageId] = pending
                waiting = true
                askOnAnswer = true
            } else if (hold && pending !== bindPending) {
                pending.connection = HELD
                sent[pending.messageId] = pending
                holding = true
            } else {
                requeue(pending, sameId = isFresh(pending.messageId))
            }
        }
        val stale = quickAcks.entries.filter { if (connection != 0) it.value.connection == connection else it.value.connection != keep }
        stale.forEach { quickAcks.remove(it.key) }
        return waiting
    }

    /**
     * something came on the current connection, which works: the calls [orphan] held back after a stall go on it, and the
     * server is asked about those it took on a connection that ended ([askState]) instead of waiting resendAfterMillis for
     * answers that may have been lost with that connection (an airplane mode switched off waited 20 s for one)
     */
    private fun onCurrentAnswered() {
        if (holding) releaseHeld()
        if (!askOnAnswer) return
        askOnAnswer = false
        val now = clock.nowMillis()
        val waiting = sent.values.filter { it.connection == 0 && it.resend }
        waiting.forEach { it.sentAt = now }
        if (waiting.isNotEmpty()) askState(waiting.map { it.messageId })
    }

    /** the calls [orphan] held back after a stall go on the current connection under their msg_ids, unless the server took them meanwhile */
    private fun releaseHeld() {
        holding = false
        val now = clock.nowMillis()
        val held = sent.values.filter { it.connection == HELD }.sortedBy { it.messageId }
        for (pending in held) {
            if (pending.acked) {
                pending.connection = 0
                pending.sentAt = now
                askOnAnswer = true
                continue
            }
            sent.remove(pending.messageId)
            requeue(pending, sameId = isFresh(pending.messageId))
        }
        if (held.isNotEmpty()) log("${held.size} calls held since the stall go on connection $connectionId")
    }

    /**
     * the current connection, dialed beside [moveFrom], answered: the small calls the server did not confirm on the old one go
     * on it under their msg_ids, which telegram answers once. parts stay with the old one, whose uplink may still deliver
     * them, and what the server took is answered on either. a main session closes the old one instead ([switching])
     */
    private fun moveCalls() {
        val from = moveFrom
        moveFrom = 0
        if (draining?.connection != from) return
        if (!config.fileSession) {
            log("connection $connectionId answered: connection $from closes, a main session's calls go over one connection")
            closeDraining()
            return
        }
        val moving = sent.values.filter {
            it.connection == from && it.resend && !it.acked && it !== bindPending && it.body.size <= SMALL_CALL_BYTES
        }.sortedBy { it.messageId }
        for (pending in moving) {
            sent.remove(pending.messageId)
            requeue(pending, sameId = isFresh(pending.messageId))
        }
        if (moving.isNotEmpty()) log("${moving.size} calls moved from connection $from to connection $connectionId")
    }

    /** closes the connection kept beside the current one; its calls go on like those of any ended connection */
    private fun closeDraining() {
        val d = draining ?: return
        draining = null
        d.transport.close()
        orphan(d.connection)
    }

    /**
     * a main session's calls wait while the connection before the current one is still read ([draining]): only pings and
     * service messages go on the current one until it answered and the other closed ([moveCalls]). telegram ends a login
     * whose session sends calls over two connections at once (`406 AUTH_KEY_DUPLICATED`,
     * https://core.telegram.org/api/errors#406-not-acceptable); file sessions on media addresses are exempt and keep both
     */
    private fun switching(): Boolean = !config.fileSession && draining != null

    /**
     * how long the connection beside may stay quiet: an answer timeout, or twice the dead connection rule while calls are
     * out on it (a part on it is sent again from its first byte once it closes, and a radio stall of 36 s held everything)
     */
    private fun drainingQuietMillis(d: Draining): Long =
        if (sent.values.any { it.connection == d.connection && it.resend }) 2 * (config.pingIntervalMillis + DEAD_CONNECTION_GRACE_MILLIS) else roundTrips.answerTimeout()

    /** the current connection, or a new session on it, is reported once the server answers on it */
    private fun expectReady() {
        readyReportOwed = hadReadyConnection
        firstPacketAfterReport = -1L
    }

    /** a message of the current session decrypted on the current connection: it is ready once the key is bound */
    private fun onReadyCandidate() {
        if (!bound || closed || temporaryKeyNeeded || transport == null) return
        hadReadyConnection = true
        if (!readyReportOwed) return
        readyReportOwed = false
        firstPacketAfterReport = 0L
        log("connection $connectionId ready")
        eventFlow.tryEmit(SessionEvent.Connected(connectionId))
    }

    /** a ping now, beside whatever goes out with it; its pong must come within the answer timeout ([onTick], [stall]) */
    private fun probe(t: MtProtoTransport, now: Long) {
        // first in its container: a server that runs the messages in order answers it before a slow call
        probePing = enqueuePing(first = true)
        probeWait = null
        probeSentAt = now
        probeStartedAt = now
        probeBytes = t.bytesRead
        probeTimeout = roundTrips.answerTimeout()
        probeFresh = false
        probeAnswered = false
        probeHedged = false
    }

    /**
     * when the probe's pong is overdue: its timeout after the write or the quick ack, plus the time the payloads ahead of it
     * that the server did not confirm yet take up an uplink of [MIN_UPLINK_BYTES_PER_SECOND] (only once the server sends
     * quick acks: a 128 kb part reaches it after 10 s on a 12 kb/s uplink, and its pong behind it)
     */
    private fun probeDeadline(): Long {
        val wait = probeWait
        var ahead = 0L
        if (quickAcksSeen && wait != null && quickAcks.containsKey(wait.token)) {
            for (w in quickAcks.values) if (w.connection == connectionId && w.sentAt <= wait.sentAt) ahead += w.bytes
        }
        // a few kb go out within the round trip the timeout already allows for
        return probeSentAt + probeTimeout + if (ahead > SMALL_CALL_BYTES) ahead * 1_000 / MIN_UPLINK_BYTES_PER_SECOND else 0L
    }

    /**
     * the probe's pong did not come in time. a connection that worked or still receives gets a second connection beside it
     * ([runConnectionLoop]) for the small calls and is read on: on a stalled uplink the downlink often works (pushes kept
     * coming for a minute while calls waited 40 to 70 s in a tester's log), and closing it lost what was on its way. one that
     * never answered, or got nothing since the second was asked for, is closed. true when the connection was closed
     */
    private fun stall(t: MtProtoTransport, now: Long): Boolean {
        val waited = now - probeStartedAt
        roundTrips.stalled()
        gettingThroughFlow.value = false
        val receiving = probeFresh
        val worked = authenticatedConnection == connectionId
        // a file session whose connection gets nothing at all waits on it instead: a second connection would only get
        // nothing too through the same stalled path, count as a failed media address and cost its parts a key exchange.
        // not while the dc answers its other sessions what they sent since: then the path works and only this connection's
        // flow is gone (a tester's vpn on wifi left two download sessions 70 s on such connections, and the file behind them)
        val othersAnswered = config.fileSession && dcAnswers?.answeredSince(probeStartedAt, now) == true
        val canHedge = (receiving || (worked && !config.fileSession)) && bound && !temporaryKeyNeeded && nextKey == null
        if (canHedge && (receiving || !probeHedged)) {
            log("no pong $waited ms after a call ($roundTrips), ${if (receiving) "though messages arrive: the uplink stalls" else "nothing arrives"}: dialing a second connection beside connection $connectionId")
            probeHedged = true
            hedges.trySend(connectionId)
        } else if (receiving) {
            log("no pong $waited ms after a call, messages still arrive: keeping connection $connectionId")
        } else if (config.fileSession && worked && !othersAnswered && waited < 2 * (config.pingIntervalMillis + DEAD_CONNECTION_GRACE_MILLIS)) {
            log("no pong $waited ms after a call ($roundTrips), nothing arrives: the file session waits on connection $connectionId")
        } else {
            log("nothing received $waited ms after a call${if (othersAnswered) " while the dc answers its other sessions" else ""}, reconnecting")
            probeSentAt = 0L
            probePing = null
            unansweredConnection = connectionId
            t.close()
            return true
        }
        probeSentAt = now
        probeBytes = t.bytesRead
        probeTimeout = roundTrips.answerTimeout()
        probeFresh = false
        probeAnswered = false
        return false
    }

    /** keeps [handedKey] in step with the bound temporary key in use and its salts */
    private fun refreshHandedKey() {
        if (temporaryKeys == null) return
        if (!bound || temporaryKeyNeeded || key === authKey) {
            handedKey = null
            return
        }
        val current = handedKey
        if (current != null && current.key === key && current.salt == serverSalt && current.futureSalts === futureSalts && current.renewAtMillis == renewAtMillis) return
        handedKey = BoundTemporaryKey(key, temporaryDcId, temporaryExpiresAtMillis, renewAtMillis, bindExpiresAt, serverSalt, futureSalts)
            .also { eventFlow.tryEmit(SessionEvent.TemporaryKeyChanged(it)) }
    }

    private fun enqueuePing(first: Boolean = false): Pending {
        lastPingAt = clock.nowMillis()
        val ping = PingDelayDisconnect(pingId = random.nextLong(), disconnectDelay = config.pingDisconnectDelaySeconds)
        val pending = Pending(ping.toByteArray(), { "ping_delay_disconnect" }, { Pong.decode(it) }, CompletableDeferred(), resend = false)
        if (first) outbox.addFirst(pending) else outbox += pending
        return pending
    }

    /**
     * asks for future salts when fewer than two are left, at most once a minute, or at once with
     * [force] (after `bad_server_salt`); never while a request for them is unanswered
     */
    private fun fetchSaltsIfLow(force: Boolean) {
        if (!config.fetchFutureSalts) return
        val previous = saltsRequest
        if (previous != null && !previous.deferred.isCompleted) return
        val now = clock.nowMillis()
        if (!force) {
            if (previous != null && now - saltsRequestedAt < SALTS_REFETCH_MILLIS) return
            val serverNow = messageIds.serverTimeSeconds()
            val left = futureSalts.count { serverNow < (it.validUntil.toLong() and 0xFFFFFFFFL) - SALT_MARGIN_SECONDS }
            if (left >= MIN_FUTURE_SALTS) return
        }
        val request = GetFutureSalts(num = 32)
        val pending = Pending(request.toByteArray(), { "get_future_salts" }, { r -> FutureSalts.decode(r).also { storeSalts(it) } }, CompletableDeferred())
        saltsRequest = pending
        saltsRequestedAt = now
        outbox.addFirst(pending)
    }

    /** a new temporary key starts a new server session whose first message is the binding */
    private fun installTemporaryKey(temporary: TemporaryKey) {
        key = temporary.result.authKey
        // a key made ahead was made a while ago
        temporaryExpiresAtMillis = temporary.createdAtMillis + config.temporaryKeySeconds * 1000L
        temporaryDcId = temporary.handshakeDcId
        // the next key is made well before the end, at a random point so sessions do not renew together
        renewAtMillis = temporaryExpiresAtMillis - renewAheadMillis - Math.floorMod(random.nextLong(), renewJitterMillis + 1)
        bindExpiresAt = temporary.expiresAt
        startServerSession(temporary.result.serverSalt, emptyList())
        bound = false
        enqueueBind()
        // key ids are derived from the keys and stay out of the log
        log("temporary key made, expires at $bindExpiresAt")
    }

    /** goes on with [shared], the bound key of the dialed address another session uses: a new server session, nothing to bind */
    private fun takeSharedKey(shared: BoundTemporaryKey) {
        key = shared.key
        temporaryExpiresAtMillis = shared.expiresAtMillis
        temporaryDcId = shared.handshakeDcId
        renewAtMillis = shared.renewAtMillis
        bindExpiresAt = shared.bindExpiresAt
        startServerSession(shared.salt, shared.futureSalts)
        bound = true
        log("temporary key of dc ${shared.handshakeDcId} taken up, expires at $bindExpiresAt")
    }

    /** a key the session moves to starts a new server session: ids, acks and salts start over, nothing unanswered reached it */
    private fun startServerSession(salt: Long, salts: List<FutureSalt>) {
        // messages on the old connection beside are of the old key
        closeDraining()
        expectReady()
        serverSalt = salt
        futureSalts = salts
        saltsRequest = null
        sessionId = random.nextLong()
        seqNo.reset()
        messageIds.newSession()
        received.clear()
        containers.clear()
        quickAcks.clear()
        pendingAcks.clear()
        rebindAtMillis = 0L
        initNeeded = connectionInit != null
        val oldBind = bindPending
        bindPending = null
        outbox.remove(oldBind)
        // sent again on the new key, after its binding if it has one to do, with new ids
        val unanswered = (sent.values + resendSameId).filter { it !== oldBind }.sortedBy { it.messageId }
        sent.clear()
        resendSameId.clear()
        unanswered.forEach { requeue(it, sameId = false) }
    }

    /** queues `auth.bindTempAuthKey`, see https://core.telegram.org/method/auth.bindTempAuthKey */
    private fun enqueueBind() {
        val keys = temporaryKeys ?: return
        val temporary = key
        val nonce = random.nextLong()
        val expiresAt = bindExpiresAt
        // the binding message repeats the msg_id and session of the request, so it is built when the msg_id is known
        val pending = Pending(ByteArray(0), { "auth.bindTempAuthKey" }, { it.readBool() }, CompletableDeferred(), build = { messageId ->
            val inner = BindAuthKeyInner(nonce, temporary.id, authKey.id, sessionId, expiresAt)
            keys.bind(authKey.id, nonce, expiresAt, BindingMessages.encrypt(authKey, inner, messageId, random)).toByteArray()
        })
        bindPending = pending
        outbox.addFirst(pending)
    }

    private fun onBindResult(error: Throwable?, value: Any?) {
        bindPending = null
        when {
            error == null && value == true -> {
                bound = true
                log("temporary key bound")
            }
            error is RpcException && error.errorMessage == "ENCRYPTED_MESSAGE_INVALID" -> {
                val created = temporaryKeys?.permanentKeyCreatedAtMillis ?: 0L
                if (created != 0L && clock.nowMillis() - created < NEW_KEY_MILLIS) {
                    // a permanent key younger than 60 s may not have reached every server yet
                    log("binding rejected for a new permanent key, binding again")
                    rebindAtMillis = clock.nowMillis() + REBIND_DELAY_MILLIS
                } else {
                    fatal(AuthKeyUnknownException("the server does not know the permanent auth key (ENCRYPTED_MESSAGE_INVALID)"))
                }
            }
            else -> {
                log("binding failed (${error?.message ?: "false"}), creating a new temporary key")
                renewTemporaryKey()
            }
        }
    }

    private fun renewTemporaryKey() {
        if (temporaryKeyNeeded) return
        dropNextKey()
        temporaryKeyNeeded = true
        transport?.close() // the connection loop reconnects with a new key exchange
    }

    /**
     * makes the next temporary key on a connection of its own while the session goes on, as
     * https://core.telegram.org/api/pfs allows ("a new key can also be generated in advance")
     */
    private fun prepareNextKey(keys: TemporaryKeys, left: Long) {
        log("temporary key expires in ${left / 1000} s, making the next one on another connection")
        val generation = ++nextKeyGeneration
        nextKeyJob = scope.launch {
            var opened: MtProtoTransport? = null
            try {
                val t = connect().also { opened = it }
                val next = NextKey(t, connectionIds.incrementAndGet(), createTemporaryKey(t, keys))
                if (!events.trySend(Event.NextKeyReady(next, generation)).isSuccess) t.close()
            } catch (e: CancellationException) {
                opened?.close()
                throw e
            } catch (e: Exception) {
                opened?.close()
                log("next temporary key failed: ${e.message}")
                events.trySend(Event.NextKeyFailed(generation))
            }
        }
    }

    /** the next key is used once the answers of the old one are in; new messages wait for it */
    private fun onNextKey(event: Event.NextKeyReady) {
        val current = event.generation == nextKeyGeneration && nextKeyJob != null
        if (current) nextKeyJob = null
        if (!current || transport == null || !bound || temporaryKeyNeeded) {
            // out of date: a reconnect or a new key came first; a later tick starts over if needed
            event.next.transport.close()
            return
        }
        nextKey = event.next
        nextKeyReadyAt = clock.nowMillis()
        log("next temporary key ready, waiting for ${sent.size} answers")
    }

    /** continues on the connection of [next] with its key: a new session whose first message binds it */
    private fun switchTo(next: NextKey) {
        nextKey = null
        val old = transport
        // before the old connection closes, so the connection loop finds it when its receive ends
        handoff.trySend(next)
        transport = next.transport
        connectionId = next.connection
        lastReceivedAt = clock.nowMillis()
        receivedBytes = next.transport.bytesRead
        lastPingAt = clock.nowMillis()
        probeSentAt = 0L
        probePing = null
        repeats = 0
        temporaryKeyNeeded = false
        installTemporaryKey(next.key)
        old?.close()
    }

    private fun dropNextKey() {
        nextKeyJob?.cancel()
        nextKeyJob = null
        nextKey?.transport?.close()
        nextKey = null
    }

    private fun fatal(cause: MtProtoException) {
        log("fatal: ${cause.message}")
        handedKey = null
        eventFlow.tryEmit(SessionEvent.AuthKeyInvalid)
        shutdown(cause)
    }

    private fun shutdown(cause: MtProtoException) {
        closed = true
        dropNextKey()
        stateFlow.value = SessionState.Closed
        // whoever waits for this session to get through goes on
        gettingThroughFlow.value = true
        val all = sent.values + outbox + resendSameId
        all.forEach { it.deferred.completeExceptionally(cause) }
        sent.clear()
        outbox.clear()
        resendSameId.clear()
        resent.clear()
        cancelled.clear()
        transport?.close()
        transport = null
        draining?.transport?.close()
        draining = null
        // the actor may not know it yet: a connection just opened, making a temporary key or left by a cancelled dial;
        // one the loop dials from now on is closed as it opens
        synchronized(loopLock) {
            loopClosed = true
            loopTransports.toList()
        }.forEach { it.close() }
        events.close()
        scope.cancel()
    }

    private fun onTick() {
        val now = clock.nowMillis()
        val t = transport ?: return
        if (rebindAtMillis != 0L && now >= rebindAtMillis) {
            rebindAtMillis = 0L
            enqueueBind()
        }
        if (temporaryKeys != null && bound && !temporaryKeyNeeded) {
            val left = temporaryExpiresAtMillis - now
            if (left <= forceRenewMillis) {
                val next = nextKey
                if (next != null) {
                    log("temporary key expires in ${left / 1000} s, moving to the next one before all answers arrived")
                    switchTo(next)
                } else {
                    log("temporary key expires in ${left / 1000} s, creating a new one")
                    renewTemporaryKey()
                }
                return
            }
            if (nextKey != null && now - nextKeyReadyAt > MAX_HOLD_MILLIS) {
                // an answer that does not come must not hold every new call: try again later
                log("answers on the old temporary key still missing after ${MAX_HOLD_MILLIS / 1000} s, keeping it for now")
                dropNextKey()
                renewAtMillis = now + renewRetryMillis
            }
            if (now >= renewAtMillis && nextKeyJob == null && nextKey == null) prepareNextKey(temporaryKeys, left)
        }
        fetchSaltsIfLow(force = false)
        if (now - lastPingAt >= config.pingIntervalMillis) enqueuePing()
        if (probeSentAt != 0L && now >= probeDeadline()) {
            val read = t.bytesRead
            if (read != probeBytes && (!probeFresh || probeAnswered)) {
                // a long frame is still arriving, or answers to what the session sent are: the connection works and the pong
                // comes behind them, as behind the parts of four downloads on a slow downlink. pushes alone are no such sign.
                // looked at again in PROBE_RECHECK_MILLIS, not a whole timeout: a busy downlink brings more by then, while one
                // answer to a call written before the probe held a tester's stalled uplink for 8 s instead of 4 (journal 0257)
                probeSentAt = now
                probeBytes = read
                probeTimeout = minOf(probeTimeout, PROBE_RECHECK_MILLIS)
                probeFresh = false
                probeAnswered = false
            } else if (stall(t, now)) {
                return
            }
        }
        draining?.let { d ->
            val read = d.transport.bytesRead
            if (read != d.bytes) {
                d.bytes = read
                d.lastActivity = now
            }
            val quiet = now - d.lastActivity
            if (quiet >= drainingQuietMillis(d)) {
                log("closing connection ${d.connection} beside the current one, nothing came on it for $quiet ms")
                closeDraining()
            }
        }
        if (probeSentAt == 0L && now - lastReceivedAt > config.pingIntervalMillis + DEAD_CONNECTION_GRACE_MILLIS) {
            val read = t.bytesRead
            if (read != receivedBytes) {
                // a frame is still arriving, slowly: looked at again a while later
                lastReceivedAt = now
                receivedBytes = read
            } else {
                log("no data for ${now - lastReceivedAt} ms, reconnecting")
                lastReceivedAt = now
                t.close()
                return
            }
        }
        // nothing is sent again on the connection it went out on: tcp loses no bytes on a
        // connection that lives, and a copy of a part only waited behind the first on a choked uplink (four copies of each
        // 128 kb part in a tester's log). what the server took ([Pending.acked]) on a connection that ended since is not sent
        // again while its answer may still come, which after a stall waits in the tunnel behind everything written before it:
        // the server is asked about it once the next connection answers ([onCurrentAnswered]) and again every
        // resendAfterMillis without the answer, and what it has not got goes again ([onStateInfo])
        val asking = ArrayList<Long>()
        for (pending in sent.values.toList()) {
            if (now - pending.sentAt <= config.resendAfterMillis) continue
            if (!pending.resend) {
                sent.remove(pending.messageId)
                continue
            }
            if (pending.connection != 0) continue
            pending.sentAt = now
            asking += pending.messageId
        }
        if (asking.isNotEmpty()) askState(asking)
    }

    /** asks the server whether it has the calls [ids] (`msgs_state_req`); its `msgs_state_info` goes to [onStateInfo] */
    private fun askState(ids: List<Long>) {
        log("asking the server about ${ids.size} calls it took on a connection that ended, no answer since")
        for (chunk in ids.sorted().chunked(MAX_IDS)) {
            val request = Pending(MsgsStateReq(chunk).toByteArray(), { "msgs_state_req" }, { null }, CompletableDeferred(), contentRelated = false)
            stateRequests[request] = chunk
            outbox += request
        }
    }

    /**
     * the server's state of the calls a `msgs_state_req` asked about
     * (https://core.telegram.org/mtproto/service_messages_about_messages#informational-message-regarding-status-of-messages):
     * what it has not got (1 to 3) goes again with a new msg_id, as the page asks; what it has and answered (4 with +64)
     * goes again under its msg_id, to which telegram sends the answer again (or `msg_detailed_info`), as the answer was lost
     * on its way; what it has and still works on waits on
     */
    private fun onStateInfo(info: MsgsStateInfo) {
        val request = stateRequests.keys.firstOrNull { it.messageId == info.reqMsgId } ?: return
        val ids = stateRequests.remove(request) ?: return
        answeredSomething = true
        for ((i, id) in ids.withIndex()) {
            val pending = sent[id]?.takeIf { it.connection == 0 } ?: continue
            val state = info.info.getOrNull(i)?.toInt() ?: continue
            val lost = state and 7 in 1..3
            if (!lost && (state and 7 != 4 || state and ANSWER_GENERATED == 0)) continue
            val what = if (lost) "the server has it no more (state $state)" else "the server answered it and the answer was lost (state $state)"
            log("re-sending ${pending.description.ifEmpty { "message" }} $id, taken on a connection that ended: $what")
            sent.remove(id)
            requeue(pending, sameId = !lost && isFresh(id))
        }
    }

    /** msg_ids older than about 250 s may be rejected (error 16/20); use a new id then */
    private fun isFresh(messageId: Long): Boolean =
        messageIds.serverTimeSeconds() - (messageId ushr 32) < FRESH_SECONDS

    private fun requeue(pending: Pending, sameId: Boolean) {
        if (sameId && pending.messageId != 0L) resendSameId += pending else {
            if (pending.messageId != 0L && pending.function != null) {
                resent[pending.messageId] = pending
                val earlier = pending.earlierIds ?: ArrayList<Long>(2).also { pending.earlierIds = it }
                earlier += pending.messageId
            }
            pending.messageId = 0L
            outbox.addFirst(pending)
        }
    }

    /** the call that went out as [requestId] before it was sent again with a new id; its new copy is dropped, the answer is the call's */
    private fun sentEarlier(requestId: Long): Pending? {
        val pending = resent[requestId] ?: return null
        log("<- rpc_result for ${requestId.toULong().toString(16)}, sent again as ${pending.messageId.toULong().toString(16)}")
        if (pending.messageId != 0L) sent.remove(pending.messageId)
        outbox.remove(pending)
        resendSameId.remove(pending)
        return pending
    }

    /**
     * the call queued to go again under its msg_id [messageId] ([requeue]: moved to the connection dialed beside, held after a
     * stall, asked for again) that the server answered or took before the copy left: it leaves the queue. telegram answers
     * the session, not the connection, and a msg_id once: an answer dropped here was acknowledged and never came again, and
     * the call waited for the copy's answer until its connection ended (2.5 min of a tester's catch up)
     */
    private fun queuedAgain(messageId: Long): Pending? {
        val pending = resendSameId.firstOrNull { it.messageId == messageId } ?: return null
        resendSameId.remove(pending)
        return pending
    }

    /** [queuedAgain] for an ack: the server has the call, which waits for its answer instead of going again */
    private fun takenBeforeResend(messageId: Long): Pending? {
        val pending = queuedAgain(messageId) ?: return null
        // the answer comes on a connection that lives; that of one that ended is asked about like [orphan]'s
        if (pending.connection != connectionId && pending.connection != draining?.connection) {
            pending.connection = 0
            pending.sentAt = clock.nowMillis()
            askOnAnswer = true
        }
        sent[messageId] = pending
        return pending
    }

    private fun forgetEarlier(pending: Pending) {
        val ids = pending.earlierIds ?: return
        ids.forEach { resent.remove(it) }
        pending.earlierIds = null
    }

    /** the ids cancelled [pending] went out under, for the log of an answer to one of them */
    private fun remember(pending: Pending) {
        val name = pending.description.ifEmpty { "call" }
        if (pending.messageId != 0L) cancelled[pending.messageId] = name
        pending.earlierIds?.forEach { cancelled[it] = name }
    }


    private class Outgoing(val messageId: Long, val seqNo: Int, val body: ByteArray)

    private suspend fun flush(forceAcks: Boolean) {
        val t = transport ?: return
        val now = clock.nowMillis()
        if (!bound) return flushBind(t, now)
        // while the next temporary key waits for the answers of this one, new messages wait too
        val hold = nextKey != null
        val switching = switching()
        // calls moved or held for the current connection wait with the others while the main session switches
        val resend = !switching
        // a call takes a ping along, which a working connection answers at once
        if (probeSentAt == 0L && ((resend && resendSameId.isNotEmpty()) || (!hold && !switching && outbox.any { it.function != null }))) {
            probe(t, now)
        }
        // the calls of a main session that switches stay in the outbox, in their order, behind nothing
        val waiting = if (switching && !hold) outbox.filter { it.function != null } else emptyList()
        if (waiting.isNotEmpty()) outbox.removeAll { it.function != null }
        try {
            flushMessages(t, forceAcks, hold, resend)
        } finally {
            if (waiting.isNotEmpty()) outbox.addAll(0, waiting)
        }
    }

    /** sends the acks and messages of [flush]: none of the outbox while [hold], none of [resendSameId] without [resend] */
    private suspend fun flushMessages(t: MtProtoTransport, forceAcks: Boolean, hold: Boolean, resend: Boolean) {
        val now = clock.nowMillis()
        while ((!hold && outbox.isNotEmpty()) || (resend && resendSameId.isNotEmpty()) || pendingAcks.isNotEmpty()) {
            val hasPayload = (!hold && outbox.isNotEmpty()) || (resend && resendSameId.isNotEmpty())
            val acksDue = forceAcks || pendingAcks.size >= ACK_THRESHOLD ||
                (pendingAcks.isNotEmpty() && now - firstAckPendingAt >= config.ackDelayMillis)
            if (!hasPayload && !acksDue) return
            val batch = ArrayList<Outgoing>()
            // after an earlier container of this flush, whose write took a while
            val at = clock.nowMillis()
            // the bytes of the container: its header and msg_id, seqno and length before each message
            var size = CONTAINER_HEADER_BYTES
            // the bytes of the calls in it
            var callBytes = 0
            fun fits(p: Pending): Boolean {
                if (batch.isEmpty()) return true
                if (batch.size >= config.maxContainerMessages || size + ITEM_HEADER_BYTES + p.body.size > MAX_CONTAINER_BYTES) return false
                return p.function == null || callBytes == 0 || callBytes + p.body.size <= config.maxContainerCallBytes
            }
            if (pendingAcks.isNotEmpty()) {
                val ids = pendingAcks.take(MAX_IDS)
                pendingAcks.subList(0, ids.size).clear()
                val ack = MsgsAck(ids).toByteArray()
                batch += Outgoing(messageIds.next(), seqNo.next(contentRelated = false), ack)
                size += ITEM_HEADER_BYTES + ack.size
                logLazy { "-> msgs_ack ${ids.size}" }
            }
            // the content messages of the payload, which the server's quick ack covers
            val delivering = ArrayList<Long>()
            while (resend && resendSameId.isNotEmpty() && fits(resendSameId.first())) {
                val p = resendSameId.removeFirst()
                batch += Outgoing(p.messageId, p.seqNo, p.body)
                size += ITEM_HEADER_BYTES + p.body.size
                if (p.function != null) callBytes += p.body.size
                p.sentAt = at
                p.connection = connectionId
                sent[p.messageId] = p
                delivering += p.messageId
            }
            while (!hold && outbox.isNotEmpty() && fits(outbox.first())) {
                val p = outbox.removeFirst()
                p.messageId = messageIds.next()
                p.seqNo = seqNo.next(p.contentRelated)
                prepare(p)
                p.sentAt = at
                p.connection = connectionId
                p.acked = false
                if (p.contentRelated) {
                    sent[p.messageId] = p
                    delivering += p.messageId
                }
                batch += Outgoing(p.messageId, p.seqNo, p.body)
                size += ITEM_HEADER_BYTES + p.body.size
                if (p.function != null) callBytes += p.body.size
                logLazy { "-> ${logName(p)} (msg ${p.messageId.toULong().toString(16)}, seq ${p.seqNo})" }
            }
            val single = batch.singleOrNull()
            val (messageId, seq, body) = if (single != null) {
                Triple(single.messageId, single.seqNo, single.body)
            } else {
                val w = TlWriter(size)
                w.writeInt(MSG_CONTAINER)
                w.writeInt(batch.size)
                for (o in batch) {
                    w.writeLong(o.messageId)
                    w.writeInt(o.seqNo)
                    w.writeInt(o.body.size)
                    w.writeRaw(o.body)
                }
                val containerId = messageIds.next()
                containers[containerId] = batch.map { it.messageId }
                while (containers.size > MAX_TRACKED_CONTAINERS) containers.remove(containers.keys.first())
                logLazy { "-> msg_container of ${batch.size} (msg ${containerId.toULong().toString(16)})" }
                Triple(containerId, seqNo.next(contentRelated = false), w.toByteArray())
            }
            if (firstPacketAfterReport == 0L) firstPacketAfterReport = messageId
            val writing = clock.nowMillis()
            if (!send(t, messageId, seq, body, delivering)) return
            wrote(clock.nowMillis() - writing)
        }
    }

    /**
     * a write took [millis], the network taking its bytes all that while (a write waits only while the socket's buffer is
     * full): that time does not count against the connection. the wait for the probe's answer, the 30 s without data and
     * the resend interval of the messages out start that much later, so a part going out over a slow uplink is not taken for
     * a dead connection and sent again from its first byte. the answer to a container cannot come before the server has all
     * of it, so the probe's wait starts when its write ended
     */
    private fun wrote(millis: Long) {
        if (millis <= 0L) return
        if (probeSentAt != 0L) {
            if (probeSentAt == probeStartedAt) probeStartedAt += millis
            probeSentAt += millis
        }
        lastReceivedAt += millis
        for (p in sent.values) p.sentAt += millis
    }

    /** with pfs nothing but the binding may use an unbound temporary key; it goes alone */
    private suspend fun flushBind(t: MtProtoTransport, now: Long) {
        val p = bindPending ?: return
        if (!resendSameId.remove(p)) {
            if (!outbox.remove(p)) return
            p.messageId = messageIds.next()
            p.seqNo = seqNo.next(contentRelated = true)
            prepare(p)
        }
        p.sentAt = now
        p.connection = connectionId
        p.acked = false
        sent[p.messageId] = p
        logLazy { "-> auth.bindTempAuthKey (msg ${p.messageId.toULong().toString(16)})" }
        send(t, p.messageId, p.seqNo, p.body, listOf(p.messageId))
    }

    /**
     * sets the body for the msg_id just assigned: the binding message, or initConnection around every api call until one
     * that carried it is answered. telegram runs the calls of a session in parallel, in any order: one run before
     * initConnection gets the layer saved with the key, perhaps an older app version's, and one in invokeWithLayer alone
     * gets CONNECTION_LAYER_INVALID (https://core.telegram.org/api/invoking#sequential-requests)
     */
    private fun prepare(p: Pending) {
        val build = p.build
        if (build != null) {
            p.body = build(p.messageId)
            return
        }
        val init = connectionInit ?: return
        val function = p.function ?: return
        val wrap = if (initNeeded) Wrap.INIT else Wrap.NONE
        if (wrap != p.wrap) {
            p.body = (if (wrap == Wrap.INIT) init.wrap(function) else function).toByteArray()
            p.wrap = wrap
        }
    }

    /** [function] as the log names it: its text with [SessionConfig.logRequestBodies], its name otherwise */
    private fun describe(function: TlFunction<*>): String = when {
        logger == null -> ""
        config.logRequestBodies -> function.toString().take(MAX_LOG)
        else -> requestName(function.toString())
    }

    /** the description of [p] as sent, with the `invokeWithLayer` and `initConnection` wrappers it carries */
    private fun logName(p: Pending): String {
        val function = p.function
        val init = connectionInit
        if (p.wrap == Wrap.NONE || function == null || init == null) return p.description
        val wrapped = init.wrap(function).toString()
        return if (config.logRequestBodies) wrapped.take(MAX_LOG) else requestName(wrapped)
    }

    private fun initLost() {
        initNeeded = connectionInit != null
    }

    /**
     * encrypts and writes one message; with content messages ([delivering]) it asks for a quick ack, which tells that the
     * server has them: a reconnect does not send them again ([onConnected]), their answers come on the next connection
     */
    private suspend fun send(t: MtProtoTransport, messageId: Long, seq: Int, body: ByteArray, delivering: List<Long>): Boolean {
        val payload = traced("ktproto:encrypt") { EncryptedMessages.encryptWithToken(key, pickSalt(), sessionId, messageId, seq, body, random, fromServer = false) }
        val quickAck = delivering.isNotEmpty()
        val wait = if (quickAck) {
            QuickAckWait(payload.quickAckToken, messageId, delivering, payload.bytes.size, clock.nowMillis(), connectionId).also {
                quickAcks[it.token] = it
                while (quickAcks.size > MAX_TRACKED_CONTAINERS) quickAcks.remove(quickAcks.keys.first())
                probePing?.let { ping -> if (ping.messageId in delivering) probeWait = it }
            }
        } else {
            null
        }
        try {
            t.send(payload.bytes, quickAck)
        } catch (e: Exception) {
            log("send failed: ${e.message}")
            t.close() // the connection loop reconnects and everything the server did not take is sent again
            return false
        }
        wait?.sentAt = clock.nowMillis()
        return true
    }

    /**
     * the server took the payload of [event]'s token: what it carried is not sent again after a reconnect, the uplink works,
     * the wait for the probe's pong counts from now, and a small payload's quick ack is a round trip sample
     */
    private fun onQuickAck(event: Event.QuickAck) {
        val wait = quickAcks[event.token]?.takeIf { it.connection == event.connection } ?: return
        quickAcks.remove(event.token)
        val now = clock.nowMillis()
        quickAcksSeen = true
        for (id in wait.messageIds) (sent[id] ?: takenBeforeResend(id))?.acked = true
        if ((holding || askOnAnswer) && event.connection == connectionId) onCurrentAnswered()
        delivered.addAndGet(wait.bytes.toLong())
        gettingThroughFlow.value = true
        if (wait.bytes <= SMALL_CALL_BYTES) roundTrips.record(now - wait.sentAt)
        dcAnswers?.answered(wait.sentAt, now)
        if (wait === probeWait && probeSentAt != 0L) probeSentAt = maxOf(probeSentAt, now)
        draining?.takeIf { it.connection == event.connection }?.lastActivity = now
        logLazy { "<- quick ack for msg ${wait.messageId.toULong().toString(16)} after ${now - wait.sentAt} ms" }
    }

    private fun pickSalt(): Long {
        if (futureSalts.isEmpty()) return serverSalt
        val now = messageIds.serverTimeSeconds()
        val valid = futureSalts.filter { (it.validSince.toLong() and 0xFFFFFFFFL) <= now && now < (it.validUntil.toLong() and 0xFFFFFFFFL) - SALT_MARGIN_SECONDS }
        return valid.maxByOrNull { it.validSince.toLong() and 0xFFFFFFFFL }?.salt ?: serverSalt
    }

    private fun storeSalts(salts: FutureSalts) {
        futureSalts = salts.salts.sortedBy { it.validSince.toLong() and 0xFFFFFFFFL }
        log("stored ${futureSalts.size} future salts")
        saltsChanged()
    }

    private fun saltsChanged() {
        // the salts of a temporary key die with it, only those of the permanent key are kept
        if (temporaryKeys != null) return
        eventFlow.tryEmit(SessionEvent.SaltsChanged(ServerSalts(serverSalt, futureSalts)))
    }


    /** a frame that arrived on [connection], the current one or the one beside it ([source]) */
    private fun onPayload(payload: ByteArray, paddedTransport: Boolean, connection: Int, source: MtProtoTransport) {
        val message = try {
            traced("ktproto:decrypt") { EncryptedMessages.decrypt(key, payload, fromServer = true, paddedTransport) }
        } catch (e: InvalidMessageException) {
            // security guidelines: discard the message and reconnect
            log("discarding invalid message: ${e.message}")
            source.close()
            return
        }
        val current = connection == connectionId
        answeredSomething = false
        val fresh = when {
            message.sessionId != sessionId -> {
                log("ignoring message for another session")
                false
            }
            !inTimeWindow(message.messageId) -> {
                val notices = clockNotices(message.messageId, message.seqNo, message.body)
                logLazy { "ignoring message ${message.messageId.toULong().toString(16)} older than $MAX_PAST_SECONDS s, ${notices.size} clock notices in it" }
                notices.forEach { processMessage(it.messageId, it.seqNo, it.body, it.nesting) }
                false
            }
            !processMessage(message.messageId, message.seqNo, message.body) -> {
                // a captured packet sent again proves nothing about the connection or the key; a flood of them costs a decryption each
                if (++repeats >= MAX_REPEATS) {
                    log("$repeats repeated messages on this connection, reconnecting")
                    source.close()
                }
                false
            }
            else -> true
        }
        if (!fresh) {
            // nor are its bytes a longer answer arriving behind the probe ([onTick])
            if (current) {
                if (probeSentAt != 0L) probeBytes = source.bytesRead
                receivedBytes = source.bytesRead
            }
            return
        }
        // only a new message within the window is a sign of life: the server has the key and the connection works
        notFoundAgainIsFatal = false
        val now = clock.nowMillis()
        // the session got an answer to something it sent; a push alone tells nothing of the uplink
        if (answeredSomething) gettingThroughFlow.value = true
        if (!current) {
            draining?.lastActivity = now
            return
        }
        authenticatedConnection = connection
        if (moveFrom != 0) moveCalls()
        if (holding || askOnAnswer) onCurrentAnswered()
        // the downlink works; the probe waits for its pong all the same ([stall])
        probeFresh = true
        if (answeredSomething) probeAnswered = true
        lastReceivedAt = now
        receivedBytes = source.bytesRead
        onReadyCandidate()
    }

    /**
     * the msg_id window of https://core.telegram.org/mtproto/description#message-identifier-msg-id for the
     * outer message, once the clock is synced. a later server time
     * moves the clock forward first, so a message from the future is taken and only one older than
     * [MAX_PAST_SECONDS] is refused; RecentIds still drops its replays
     */
    private fun inTimeWindow(messageId: Long): Boolean {
        if (!messageIds.synced) return true
        messageIds.advanceTo(messageId)
        return messageIds.serverTimeSeconds() - (messageId ushr 32) <= MAX_PAST_SECONDS
    }

    /** the `bad_msg_notification` 16 and 17 in [body], alone or in a container: they re-sync a clock the window refuses */
    private fun clockNotices(messageId: Long, seqNo: Int, body: ByteArray): List<Notice> {
        if (isClockNotice(body)) return listOf(Notice(messageId, seqNo, body, nesting = 0))
        val reader = TlReader(body)
        if (reader.remaining < 8 || reader.readInt() != MSG_CONTAINER) return emptyList()
        val count = reader.readInt()
        if (count < 0 || count > MAX_CONTAINER_SIZE) return emptyList()
        val notices = mutableListOf<Notice>()
        repeat(count) {
            if (reader.remaining < 16) return notices
            val innerId = reader.readLong()
            val innerSeq = reader.readInt()
            val length = reader.readInt()
            if (length < 0 || length > reader.remaining) return notices
            val inner = reader.readRaw(length)
            if (isClockNotice(inner)) notices += Notice(innerId, innerSeq, inner, IN_CONTAINER)
        }
        return notices
    }

    private fun isClockNotice(body: ByteArray): Boolean {
        if (body.size < 20) return false
        val reader = TlReader(body)
        if (reader.readInt() != BadMsgNotification.CONSTRUCTOR_ID) return false
        reader.readLong()
        reader.readInt()
        val code = reader.readInt()
        return code == 16 || code == 17
    }

    private class Notice(val messageId: Long, val seqNo: Int, val body: ByteArray, val nesting: Int)

    /**
     * transport error -404 without pfs: the server does not know the key, or a field was wrong
     * (https://core.telegram.org/mtproto/mtproto-transports#transport-errors). the first one
     * starts a new session on the next connection; a second one before any message decrypted
     * proves the key lost
     */
    private fun onNotFound(cause: TransportErrorException) {
        if (notFoundAgainIsFatal) return fatal(cause)
        notFoundAgainIsFatal = true
        log("transport error -404, reconnecting with a new session")
        startNewSession(emptyList())
    }

    /**
     * processes a message unless its msg_id is even or was seen before; false then. a repeat is
     * acknowledged again only with [ackRepeat], for a message inside a new container: telegram sends
     * a message again when the ack got lost. a repeated outer message may be a captured packet
     * replayed by anyone on the path and gets no answer
     */
    private fun processMessage(messageId: Long, seq: Int, body: ByteArray, nesting: Int = 0, ackRepeat: Boolean = false): Boolean {
        if ((messageId and 1L) == 0L) {
            log("ignoring message with even msg_id")
            return false
        }
        val contentRelated = (seq and 1) == 1
        if (!received.add(messageId)) {
            if (contentRelated && ackRepeat) addAck(messageId)
            return false
        }
        if (contentRelated) addAck(messageId)
        try {
            processBody(messageId, body, nesting)
        } catch (e: CancellationException) {
            throw e
        } catch (e: TlDecodeException) {
            log("cannot decode message ${messageId.toULong().toString(16)}: ${e.message}")
        } catch (e: Throwable) {
            // whatever else a message makes the decoders throw, it must not end the actor: discard it like an invalid one
            log("discarding message ${messageId.toULong().toString(16)}: ${e::class.simpleName}")
            transport?.close()
        }
        return true
    }

    private fun addAck(messageId: Long) {
        if (pendingAcks.isEmpty()) firstAckPendingAt = clock.nowMillis()
        pendingAcks += messageId
    }

    /** [nesting] holds [IN_CONTAINER] and [IN_GZIP] of the wrappers around [body]; neither nests in itself */
    private fun processBody(messageId: Long, body: ByteArray, nesting: Int) {
        val reader = TlReader(body)
        when (reader.peekInt()) {
            MSG_CONTAINER -> {
                // https://core.telegram.org/mtproto/service_messages#simple-container: no container inside a container
                if (nesting and IN_CONTAINER != 0) throw TlDecodeException("msg_container inside a container")
                reader.readInt()
                val count = reader.readInt()
                if (count < 0 || count > MAX_CONTAINER_SIZE) throw TlDecodeException("bad container size $count")
                repeat(count) {
                    val innerId = reader.readLong()
                    val innerSeq = reader.readInt()
                    val length = reader.readInt()
                    if (length < 0 || length > reader.remaining) throw TlDecodeException("bad message length in container")
                    processMessage(innerId, innerSeq, reader.readRaw(length), nesting or IN_CONTAINER, ackRepeat = true)
                }
            }
            RPC_RESULT -> {
                reader.readInt()
                val requestId = reader.readLong()
                answeredSomething = true
                onRpcResult(requestId, reader)
            }
            TlConstants.GZIP_PACKED -> {
                if (nesting and IN_GZIP != 0) throw TlDecodeException("gzip_packed inside gzip_packed")
                val unpacked = reader.unwrapGzipPacked()
                processBody(messageId, unpacked.readRaw(unpacked.remaining), nesting or IN_GZIP)
            }
            Pong.CONSTRUCTOR_ID -> {
                val pong = Pong.decode(reader)
                logLazy { "<- pong ${pong.pingId}" }
                if (pong.msgId == probePing?.messageId) {
                    // the call's ping came back: the connection works both ways
                    answeredSomething = true
                    probeSentAt = 0L
                    probePing = null
                    roundTrips.answered()
                }
                if (answers(pong.msgId, "pong", Ping.CONSTRUCTOR_ID, PingDelayDisconnect.CONSTRUCTOR_ID)) {
                    answeredSomething = true
                    sent[pong.msgId]?.let {
                        val now = clock.nowMillis()
                        roundTrips.record(now - it.sentAt)
                        dcAnswers?.answered(it.sentAt, now)
                    }
                    complete(pong.msgId, pong)
                }
            }
            BadServerSalt.CONSTRUCTOR_ID -> {
                answeredSomething = true
                onBadServerSalt(BadServerSalt.decode(reader))
            }
            BadMsgNotification.CONSTRUCTOR_ID -> {
                answeredSomething = true
                onBadMessage(messageId, BadMsgNotification.decode(reader))
            }
            NewSessionCreated.CONSTRUCTOR_ID -> {
                val info = NewSessionCreated.decode(reader)
                answeredSomething = true
                log("<- new_session_created (first msg ${info.firstMsgId.toULong().toString(16)})")
                if (info.serverSalt != serverSalt) {
                    serverSalt = info.serverSalt
                    saltsChanged()
                }
                // requests sent before the new session started were not processed: send them again.
                // a container's messages have lower ids than the container, so when first_msg_id
                // names a container its own requests were part of the new session already
                val inFirst = containers.filterKeys { it >= info.firstMsgId }.values.flatten().toSet()
                sent.values.filter { it.messageId < info.firstMsgId && it.messageId !in inFirst }.sortedBy { it.messageId }.forEach {
                    sent.remove(it.messageId)
                    requeue(it, sameId = false)
                }
                // a report owed, or made before the first message of the new session: the caller's
                // api call after it runs in the new session, so it covers what the server lost
                val covered = readyReportOwed || firstPacketAfterReport == 0L ||
                    (firstPacketAfterReport > 0L && info.firstMsgId <= firstPacketAfterReport)
                if (!covered) eventFlow.tryEmit(SessionEvent.NewSession(info.firstMsgId))
            }
            MsgsAck.CONSTRUCTOR_ID -> {
                val ack = MsgsAck.decode(reader)
                for (id in ack.msgIds) {
                    (sent[id] ?: takenBeforeResend(id))?.let {
                        it.acked = true
                        answeredSomething = true
                    }
                    containers[id]?.forEach { inner -> (sent[inner] ?: takenBeforeResend(inner))?.acked = true }
                }
            }
            FutureSalts.CONSTRUCTOR_ID -> {
                val salts = FutureSalts.decode(reader)
                if (answers(salts.reqMsgId, "future_salts", GetFutureSalts.CONSTRUCTOR_ID)) {
                    answeredSomething = true
                    storeSalts(salts)
                    complete(salts.reqMsgId, salts)
                }
            }
            MsgDetailedInfo.CONSTRUCTOR_ID -> onDetailedInfo(MsgDetailedInfo.decode(reader).answerMsgId)
            MsgNewDetailedInfo.CONSTRUCTOR_ID -> onDetailedInfo(MsgNewDetailedInfo.decode(reader).answerMsgId)
            MsgsStateReq.CONSTRUCTOR_ID -> {
                val request = MsgsStateReq.decode(reader)
                val info = ByteArray(request.msgIds.size) { i -> stateOf(request.msgIds[i]) }
                outbox += Pending(MsgsStateInfo(messageId, info).toByteArray(), { "msgs_state_info" }, { null }, CompletableDeferred(), contentRelated = false)
            }
            MsgResendReq.CONSTRUCTOR_ID -> {
                val request = MsgResendReq.decode(reader)
                for (id in request.msgIds) sent.remove(id)?.let { requeue(it, sameId = isFresh(id)) }
            }
            MsgsStateInfo.CONSTRUCTOR_ID -> onStateInfo(MsgsStateInfo.decode(reader))
            MsgsAllInfo.CONSTRUCTOR_ID -> Unit
            else -> {
                logLazy { "<- object 0x${reader.peekInt().toUInt().toString(16)} (${body.size} bytes)" }
                onUnhandled?.let { take ->
                    try {
                        take(body)
                    } catch (e: Exception) {
                        log("push listener failed: ${e.message}")
                    }
                }
                unhandledFlow.tryEmit(body)
            }
        }
    }

    private fun onRpcResult(requestId: Long, raw: TlReader) {
        val pending = sent.remove(requestId) ?: queuedAgain(requestId) ?: sentEarlier(requestId)
        if (pending == null) {
            val name = cancelled.remove(requestId)
            val hex = requestId.toULong().toString(16)
            log(if (name != null) "<- rpc_result for cancelled $name $hex" else "<- rpc_result for unknown request $hex")
            return
        }
        forgetEarlier(pending)
        dcAnswers?.answered(pending.sentAt, clock.nowMillis())
        if (raw.remaining >= 4 && raw.peekInt() == TlConstants.GZIP_PACKED) logLazy { "<- gzip_packed result (${raw.remaining} bytes)" }
        val reader = try {
            traced("ktproto:gunzip") { raw.unwrapGzipPacked() }
        } catch (e: TlDecodeException) {
            return finish(pending, MtProtoException("cannot unpack result", e), null)
        }
        if (reader.remaining >= 4 && reader.peekInt() == RpcError.CONSTRUCTOR_ID) {
            val error = RpcError.decode(reader)
            log("<- rpc_error ${error.errorCode} ${error.errorMessage} for ${pending.description}")
            if (temporaryKeys != null && error.errorMessage == "AUTH_KEY_PERM_EMPTY" && !pending.retried && pending !== bindPending) {
                // the server no longer has the binding: bind a new temporary key and send again once
                pending.retried = true
                requeue(pending, sameId = false)
                keyLost()
                renewTemporaryKey()
                return
            }
            if (connectionInit != null && error.errorMessage in INIT_ERRORS && !pending.retried) {
                // the server has no initConnection for the session (it ran a call before it, or lost it): every call
                // carries it again until one is answered, this one sent once more
                pending.retried = true
                initLost()
                requeue(pending, sameId = false)
                return
            }
            // the call as made, before the initConnection wrapper and inside any wrapper of the caller's own
            val method = pending.function?.innermost()?.methodName ?: pending.description.ifEmpty { null }
            return finish(pending, RpcException.of(error.errorCode, error.errorMessage, method), null)
        }
        try {
            // one message or update of a newer layer costs that element, not the whole result
            val value = traced("ktproto:decodeResult") {
                reader.readRecovering({ start, end, id ->
                    log("<- skipped ${end - start} bytes of ${pending.description} with the unknown constructor 0x${id.toUInt().toString(16)}")
                }) { pending.decode(this) }
            }
            logLazy { "<- result ${if (config.logRequestBodies) value.toString().take(MAX_LOG) else resultName(value)}" }
            finish(pending, null, value)
        } catch (e: TlDecodeException) {
            log("<- undecodable result for ${pending.description}: ${e.message}")
            val unknown = e.constructorId
            if (unknown != null && connectionInit != null && !pending.retried && mayResetLayer(unknown, "the answer to ${pending.description}")) {
                // the call goes again once, in initConnection on the new connection
                pending.retried = true
                resetLayer()
                requeue(pending, sameId = false)
                return
            }
            finish(pending, MtProtoException("cannot decode result: ${e.message}", e), null)
        }
    }

    private fun finish(pending: Pending, error: Throwable?, value: Any?) {
        if (error == null) pending.onAnswer?.let { take ->
            try {
                take(value)
            } catch (e: Exception) {
                log("answer listener failed for ${pending.description}: ${e.message}")
            }
        }
        if (error == null) pending.deferred.complete(value) else pending.deferred.completeExceptionally(error)
        // initConnection counts once a call carrying it succeeded; an error may come from initConnection itself
        if (error == null && pending.wrap == Wrap.INIT) initNeeded = false
        if (pending === bindPending) onBindResult(error, value)
    }

    private fun complete(requestId: Long, value: Any?) {
        sent.remove(requestId)?.deferred?.complete(value)
    }

    /** whether the request sent as [requestId] is one of [requests], the only calls a bare [answer] may complete */
    private fun answers(requestId: Long, answer: String, vararg requests: Int): Boolean {
        val pending = sent[requestId] ?: return false
        if (pending.request in requests) return true
        log("<- $answer for ${pending.description.ifEmpty { "a request" }} of another type, ignored")
        return false
    }

    /** messages a bad_msg_notification refers to: the message itself or the contents of a container */
    private fun takeTargets(badMessageId: Long): List<Pending> {
        val ids = containers.remove(badMessageId) ?: listOf(badMessageId)
        return ids.mapNotNull { sent.remove(it) }
    }

    private fun onBadServerSalt(notification: BadServerSalt) {
        log("<- bad_server_salt for ${notification.badMsgId.toULong().toString(16)}, new salt")
        serverSalt = notification.newServerSalt
        futureSalts = emptyList()
        saltsChanged()
        takeTargets(notification.badMsgId).forEach { requeue(it, sameId = false) }
        // the future salts did not include the current one: ask again
        fetchSaltsIfLow(force = true)
    }

    private fun onBadMessage(notificationId: Long, notification: BadMsgNotification) {
        val code = notification.errorCode
        log("<- bad_msg_notification $code for ${notification.badMsgId.toULong().toString(16)}")
        val targets = takeTargets(notification.badMsgId)
        if ((code == 16 || code == 17) && targets.isEmpty()) {
            // it may be withheld or replayed, and 16 and 17 pass the msg_id window: only one about a
            // message still waiting for its answer may set the clock or start a new session
            log("ignoring bad_msg_notification $code for a message not waiting for an answer")
            return
        }
        when (code) {
            16 -> {
                // msg_id too low: take the time from the server message id and re-send
                messageIds.syncWithServerMessageId(notificationId)
                targets.forEach { requeue(it, sameId = false) }
            }
            17 -> {
                // msg_id too high: correct ids are lower than those already used, and ids only
                // increase within a session, so they go out in a new one
                messageIds.syncWithServerMessageId(notificationId)
                startNewSession(targets)
            }
            20 -> targets.forEach { requeue(it, sameId = false) }
            // seq_no out of sync: start a fresh session and re-send everything
            32, 33 -> startNewSession(targets)
            else -> targets.forEach { finish(it, BadMessageException(code), null) }
        }
    }

    /** a new session_id, seq_no and msg_ids from 0; everything unanswered is sent again with new ids */
    private fun startNewSession(targets: List<Pending>) {
        sessionId = random.nextLong()
        seqNo.reset()
        messageIds.newSession()
        expectReady()
        received.clear()
        containers.clear()
        quickAcks.clear()
        pendingAcks.clear()
        val all = (targets + sent.values + resendSameId).distinct().sortedBy { it.messageId }
        sent.clear()
        resendSameId.clear()
        all.forEach { requeue(it, sameId = false) }
        log("started new session ${sessionId.toULong().toString(16)}")
    }

    private fun onDetailedInfo(answerMessageId: Long) {
        if (received.contains(answerMessageId)) {
            addAck(answerMessageId)
        } else {
            outbox += Pending(MsgResendReq(listOf(answerMessageId)).toByteArray(), { "msg_resend_req" }, { null }, CompletableDeferred(), contentRelated = false)
        }
    }

    /** status byte for msgs_state_info about a server message */
    private fun stateOf(serverMessageId: Long): Byte = when {
        received.contains(serverMessageId) -> (4 or 8).toByte() // received and acknowledged
        received.isBelowWindow(serverMessageId) -> 1
        else -> 2
    }

    private fun log(line: String) {
        logger?.log(line)
    }

    private inline fun logLazy(line: () -> String) {
        logger?.log(line())
    }

    private companion object {
        const val MSG_CONTAINER = 0x73f1f8dc
        const val IN_CONTAINER = 1
        const val IN_GZIP = 2
        const val RPC_RESULT = 0xf35c6d01.toInt()
        const val MAX_IDS = 8192
        const val ACK_THRESHOLD = 16
        const val MAX_CONTAINER_BYTES = 1 shl 20
        const val CONTAINER_HEADER_BYTES = 8
        const val ITEM_HEADER_BYTES = 16
        // room for the initConnection wrapper and a container around the request
        const val MAX_REQUEST_BYTES = MAX_CONTAINER_BYTES - 4096
        const val MAX_CONTAINER_SIZE = 1024
        const val MAX_TRACKED_CONTAINERS = 1000
        const val RECHECK_MILLIS = 250L
        // under the 35 s disconnect delay: with 20 s pings a dead connection is dropped after 30 s,
        // before the server closes it, while a pong delayed by a slow network still counts
        const val DEAD_CONNECTION_GRACE_MILLIS = 10_000L
        // a connection that lasted this long and got answers is reconnected at once when it drops; one that drops sooner backs off
        const val STABLE_CONNECTION_MILLIS = 1_000L
        // a call of at most this many bytes moves to a connection dialed beside a stalled one, a bigger one (an upload part)
        // stays; a quick ack of a payload this small is a round trip sample
        const val SMALL_CALL_BYTES = 16 * 1024
        // the slowest uplink the wait for a pong behind payloads the server did not confirm allows for
        const val MIN_UPLINK_BYTES_PER_SECOND = 4 * 1024L
        // after a probe's wait that saw life on the connection, how soon it is looked at again
        const val PROBE_RECHECK_MILLIS = 1_000L
        const val FRESH_SECONDS = 250L
        const val SALT_MARGIN_SECONDS = 60L
        // https://core.telegram.org/mtproto/description#message-identifier-msg-id
        const val MAX_PAST_SECONDS = 300L
        const val MIN_FUTURE_SALTS = 2
        const val SALTS_REFETCH_MILLIS = 60_000L
        const val MAX_LOG = 300
        const val FORCE_RENEW_MILLIS = 60_000L
        const val RENEW_AHEAD_MILLIS = 3_600_000L
        const val RENEW_JITTER_MILLIS = 600_000L
        const val RENEW_RETRY_MILLIS = 60_000L
        const val MAX_HOLD_MILLIS = 30_000L
        const val NEW_KEY_MILLIS = 60_000L
        const val REBIND_DELAY_MILLIS = 1_000L
        // repeated outer messages on one connection before it is dropped: telegram sends a message again
        // when an ack got lost, a flood of them is a replay
        const val MAX_REPEATS = 16
        const val MAX_CANCELLED = 256
        const val MAX_STATE_REQUESTS = 16
        // msgs_state_info: a content-related response to the message was already generated
        const val ANSWER_GENERATED = 64
        // Pending.connection of a call held back after a stall; not a connection id, nor 0
        const val HELD = -2
        // the server has no initConnection for the session: a call in invokeWithLayer alone, or after a newly bound key
        val INIT_ERRORS = setOf("CONNECTION_NOT_INITED", "CONNECTION_LAYER_INVALID")
    }
}

/**
 * the name of a request without its field values, wrappers unwrapped:
 * `InvokeWithLayer > InitConnection > GetConfig`. only the classes of [REQUEST_WRAPPERS] are
 * followed into their `query`; any other request is named alone, whatever its fields hold
 */
internal fun requestName(text: String): String {
    val names = mutableListOf<String>()
    var rest = text
    while (true) {
        val name = rest.takeWhile { it.isLetterOrDigit() || it == '_' }
        names += name
        if (name !in REQUEST_WRAPPERS) break
        // query is the last field of every wrapper; generated toString prints `Name(a=1, query=...)`
        val query = if (rest.startsWith("$name(query=")) name.length + 1 else rest.indexOf(", query=").takeIf { it >= 0 }?.plus(2) ?: break
        rest = rest.substring(query + "query=".length)
    }
    return names.joinToString(" > ")
}

/**
 * the api functions that wrap another call in their `query` field (https://core.telegram.org/api/invoking),
 * by generated class name: [requestName] used to follow every name starting with `Invoke`, so
 * `InvokeWebViewCustomMethod` printed its json after a `query=` in it
 */
private val REQUEST_WRAPPERS = setOf(
    "InvokeAfterMsg", "InvokeAfterMsgs", "InitConnection", "InvokeWithLayer", "InvokeWithoutUpdates",
    "InvokeWithMessagesRange", "InvokeWithTakeout", "InvokeWithBusinessConnection",
    "InvokeWithGooglePlayIntegrity", "InvokeWithApnsSecret", "InvokeWithReCaptcha",
)

/** bytes of frames read from the socket that may wait for the session actor; more stop the reader */
internal const val MAX_QUEUED_FRAME_BYTES = 8L shl 20

/** a reconnect wait as the log shows it: whole seconds as `4 s`, anything else in milliseconds */
internal fun delayText(millis: Long): String = if (millis % 1_000 == 0L) "${millis / 1_000} s" else "$millis ms"

/** a result as the log shows it without [SessionConfig.logRequestBodies]: its constructor, a vector's size or a bool */
internal fun resultName(value: Any?): String = when (value) {
    null, is Boolean -> value.toString()
    is List<*> -> "vector of ${value.size}"
    is TlObject -> value.toString().takeWhile { it.isLetterOrDigit() || it == '_' }
    else -> value::class.simpleName ?: "value"
}

/** remembers the last [capacity] message ids to drop replays */
internal class RecentIds(private val capacity: Int) {
    private val ids = java.util.TreeSet<Long>()

    /** adds [id]; returns false if it was seen before or is older than every remembered id */
    fun add(id: Long): Boolean {
        if (ids.contains(id)) return false
        if (ids.size >= capacity && id < ids.first()) return false
        ids.add(id)
        if (ids.size > capacity) ids.pollFirst()
        return true
    }

    fun contains(id: Long): Boolean = ids.contains(id)

    fun isBelowWindow(id: Long): Boolean = ids.isNotEmpty() && id < ids.first()

    fun clear() = ids.clear()
}
