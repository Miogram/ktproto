package cn.ellerotta.ktproto.client

import cn.ellerotta.ktproto.api.LAYER
import cn.ellerotta.ktproto.api.functions.InitConnection
import cn.ellerotta.ktproto.api.functions.InvokeWithLayer
import cn.ellerotta.ktproto.api.functions.InvokeWithoutUpdates
import cn.ellerotta.ktproto.api.functions.auth.BindTempAuthKey
import cn.ellerotta.ktproto.api.functions.auth.ExportAuthorization
import cn.ellerotta.ktproto.api.functions.auth.ImportAuthorization
import cn.ellerotta.ktproto.api.functions.auth.LogOut
import cn.ellerotta.ktproto.api.functions.help.GetConfig
import cn.ellerotta.ktproto.api.functions.updates.GetState
import cn.ellerotta.ktproto.api.types.Config
import cn.ellerotta.ktproto.api.types.DcOption
import cn.ellerotta.ktproto.api.types.User
import cn.ellerotta.ktproto.api.types.auth.Authorization
import cn.ellerotta.ktproto.api.types.auth.SentCodeSuccess
import cn.ellerotta.ktproto.crypto.AuthKey
import cn.ellerotta.ktproto.crypto.SecureRandomSource
import cn.ellerotta.ktproto.crypto.loadNativeCrypto
import cn.ellerotta.ktproto.session.AuthKeyExchange
import cn.ellerotta.ktproto.session.AuthKeyExchangeException
import cn.ellerotta.ktproto.session.AuthKeyResult
import cn.ellerotta.ktproto.session.AuthKeyUnknownException
import cn.ellerotta.ktproto.session.BoundTemporaryKey
import cn.ellerotta.ktproto.session.ConnectionInit
import cn.ellerotta.ktproto.session.DcAddress
import cn.ellerotta.ktproto.session.DcAnswers
import cn.ellerotta.ktproto.session.FloodWaitException
import cn.ellerotta.ktproto.session.LayerResets
import cn.ellerotta.ktproto.session.MessageIdGenerator
import cn.ellerotta.ktproto.session.MigrateException
import cn.ellerotta.ktproto.session.MtProtoException
import cn.ellerotta.ktproto.session.MtProtoSession
import cn.ellerotta.ktproto.session.ProtocolLogger
import cn.ellerotta.ktproto.session.RpcException
import cn.ellerotta.ktproto.session.SessionClosedException
import cn.ellerotta.ktproto.session.SessionEvent
import cn.ellerotta.ktproto.session.ServerSalts
import cn.ellerotta.ktproto.session.SessionConfig
import cn.ellerotta.ktproto.session.SessionState
import cn.ellerotta.ktproto.session.TemporaryKeys
import cn.ellerotta.ktproto.session.TransportErrorException
import cn.ellerotta.ktproto.tl.TlFunction
import cn.ellerotta.ktproto.tl.TlReader
import cn.ellerotta.ktproto.tl.toByteArray
import cn.ellerotta.ktproto.transport.MtProtoTransport
import cn.ellerotta.ktproto.transport.TcpConnection
import cn.ellerotta.ktproto.transport.TransportOptions
import cn.ellerotta.ktproto.transport.TransportProxy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/** connection state of a [TelegramClient] */
public enum class ClientState { Disconnected, Connecting, Ready, Closed }

/** notable client events */
public sealed interface ClientEvent {
    /** the home dc changed after a `*_MIGRATE_X` error */
    public data class HomeDcChanged(val dcId: Int) : ClientEvent

    /**
     * updates may have been lost: the server started a new session, or the home connection was
     * replaced (network change, reconnect). call `updates.getDifference`; [UpdatesManager] does
     */
    public data object UpdatesGap : ClientEvent

    /** the auth key of a dc was rejected and replaced; on the home dc this means a new login */
    public data class AuthKeyReset(val dcId: Int) : ClientEvent

    /**
     * the user logged in (`auth.authorization` received) or out, also when the session was ended elsewhere; [reason] is
     * the error that ended a login nobody logged out of, such as `SESSION_REVOKED` or `AUTH_KEY_DUPLICATED`
     */
    public data class AuthorizationChanged(val userId: Long?, val reason: String? = null) : ClientEvent

    /**
     * a download ([upload] false) or upload was slowed down by `FLOOD_PREMIUM_WAIT_X` and waits
     * [seconds]; sent once per transfer, a cue to offer premium, see https://core.telegram.org/api/files
     */
    public data class PremiumSpeedLimited(val upload: Boolean, val seconds: Int) : ClientEvent
}

/**
 * a telegram client over mtproto 2.0
 *
 * ```
 * val client = TelegramClient(ClientConfig(apiId, apiHash, testMode = true))
 * client.connect()
 * val config = client.invoke(GetConfig)
 * ```
 *
 * every call goes through [invoke]: the first call of each session is wrapped in
 * `invokeWithLayer(initConnection(...))`, `*_MIGRATE_X` errors move the call (and for phone, network
 * and user migrations, once the new dc answered, the home dc) to the right dc, flood waits are waited out (and hold back the
 * other calls of the same method meanwhile, see [ClientConfig.floodWaitThresholdSeconds]), and auth
 * keys are created per dc on demand. a logout error (`401`, e.g. `SESSION_REVOKED`) from the home
 * dc means the session was ended elsewhere: the client forgets the user and emits [ClientEvent.AuthorizationChanged] with
 * null before the error reaches the caller. so does `406 AUTH_KEY_DUPLICATED`, telegram's answer to a login seen over two
 * connections at once, when it comes again on a newly bound temporary key (or at once without perfect forward secrecy):
 * the first one on a temporary key drops the dc's temporary keys and runs the call once more. one main session
 * per key and dc runs in the process: a client opening one closes another client's first
 */
public class TelegramClient(public val config: ClientConfig) {
    init {
        // a missing native library fails here, not at the first message
        loadNativeCrypto()
    }

    private val random = SecureRandomSource()
    // the client's own work, which ends with it; a download part's call goes on here for its place in the dc's window
    internal val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    // the stored session, the open sessions and the per-dc locks: a monitor, held only while its holder runs. a fair mutex
    // goes to the next waiter as it is given back and stays held until that waiter's thread runs it, and a close waited behind
    // a waiter whose thread was blocked in that very close, for good (journal 0236)
    private val lock = Any()
    private val dcLocks = HashMap<Int, Mutex>()
    private val importLocks = HashMap<Int, Mutex>()

    // one storage save at a time, taken before [lock]
    private val persistLock = Mutex()

    // one load of the stored session: the storage's time holds up the callers that need it, not [lock]
    private val loadLock = Mutex()
    private val sessions = HashMap<Pair<Int, Kind>, DcSession>()
    @Volatile
    private var stored = StoredSession(homeDcId = config.defaultDcId, testMode = config.testMode, dcs = config.dcs)

    private val floodGate = FloodGate()

    // help.getConfig: one fetch at a time; `expires` of the last one (unix seconds, 0 before connect)
    private val configLock = Mutex()

    @Volatile
    private var configExpiresAt = 0L

    /** counts the configs applied, so parts that saw the same stale addresses fetch a new config once */
    @Volatile
    internal var configGeneration: Int = 0

    // fetches help.getConfig; set by connect(), so an app that never connects keeps no config classes (ADR 0002)
    @Volatile
    private var fetchConfig: (suspend () -> Unit)? = null

    // the config of the last connect(), which a connect() after disconnect() returns while it has not expired
    @Volatile
    private var lastConfig: Config? = null

    // a connect() after disconnect() catches up itself, so the next home session's own new session is no gap
    private val homeGapCovered = AtomicBoolean()

    @Volatile
    private var loaded = false
    private var homeJob: Job? = null

    // refreshes help.getConfig when it expires while the client is connected
    @Volatile
    private var configTimer: Job? = null

    private val stateFlow = MutableStateFlow(ClientState.Disconnected)

    // Closed is for good: no connect, disconnect or home session's state after close() takes the client out of it, so every
    // check of it holds (journal 0237); false for a closed client
    private fun moveTo(state: ClientState): Boolean {
        while (true) {
            val current = stateFlow.value
            if (current == ClientState.Closed) return false
            if (stateFlow.compareAndSet(current, state)) return true
        }
    }

    // set by disconnect() until the next connect(); calls wait meanwhile instead of opening connections
    private val offline = MutableStateFlow(false)

    /** connection state of the home dc */
    public val state: StateFlow<ClientState> = stateFlow.asStateFlow()

    private val updatesFlow = MutableSharedFlow<ByteArray>(extraBufferCapacity = 1024, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /** serialized objects pushed by the home dc (mostly `Updates`), see [updates] */
    public val rawUpdates: SharedFlow<ByteArray> = updatesFlow.asSharedFlow()

    private val eventFlow = MutableSharedFlow<ClientEvent>(extraBufferCapacity = 64)

    /** client events */
    public val events: SharedFlow<ClientEvent> = eventFlow.asSharedFlow()

    internal fun emit(event: ClientEvent) {
        eventFlow.tryEmit(event)
    }

    /** current home dc */
    public val homeDcId: Int get() = stored.homeDcId

    /** id of the logged in user, or null */
    public val userId: Long? get() = stored.userId

    // the home main session's offset last read, kept while there is none
    @Volatile
    private var lastTimeOffsetMillis = 0L

    /**
     * how far telegram's clock is ahead of this device's, in ms: the home dc main session's, the last one known while there
     * is none, 0 before the first; read from any thread
     */
    public val timeOffsetMillis: Long
        get() = synchronized(lock) { sessions[homeDcId to Kind.Main] }?.session?.timeOffsetMillis?.also { lastTimeOffsetMillis = it } ?: lastTimeOffsetMillis

    /** dc addresses known to the client (from the config or `help.getConfig`) */
    public val dcs: List<DcAddress> get() = stored.dcs

    // the transport of new connections: the config's, with the proxy useProxy last set
    @Volatile
    internal var transport: TransportOptions = config.transport
        private set

    /** the proxy every connection goes through, the config's until [useProxy]; null: directly */
    public val proxy: TransportProxy? get() = transport.proxy

    /**
     * routes every connection through [proxy] from now on (null: directly, like telegram's "use
     * proxy" switch): open connections are replaced at once and unanswered calls sent again
     */
    public fun useProxy(proxy: TransportProxy?) {
        if (transport.proxy == proxy) return
        transport = transport.copy(proxy = proxy)
        log(if (proxy == null) "connecting without a proxy" else "connecting through a proxy at ${proxy.host}:${proxy.port}")
        reconnectNow()
        extensions.values.forEach { (it as? CdnConnections)?.reconnectNow() }
    }

    /**
     * called with every call to the home dc and its result, used by [UpdatesManager] for results that move pts: on the receiving
     * side as the answer comes, in order with [pushListeners], before the caller resumes (journal 0219)
     */
    internal val resultListeners = CopyOnWriteArrayList<(TlFunction<*>, Any?) -> Unit>()

    /** called with every object the home dc pushes (what [rawUpdates] gets), on the receiving side in order with [resultListeners] */
    internal val pushListeners = CopyOnWriteArrayList<(ByteArray) -> Unit>()

    // the main session of the home dc whose pushes go to pushListeners
    private var homeFollowed: DcSession? = null

    /** started [UpdatesManager]s; they catch up on [ClientEvent.UpdatesGap], so the client does not subscribe itself */
    internal val updateFollowers = AtomicInteger()

    // an updates.getState of resubscribe() in flight; it is sent again on the next connection, so one is enough
    private val subscribing = AtomicBoolean()

    /** optional features with their own connections (cdn dcs), created on first use and closed with the client */
    internal val extensions = ConcurrentHashMap<Any, AutoCloseable>()

    /** the files downloading from each dc, see [setDownloadQueueLimits] */
    internal val downloadQueues = DownloadQueues()

    /** the `upload.getFile` calls each dc has in flight, see [FileWindow] */
    internal val fileWindows = FileWindows()

    /** the client-side limits of file transfers, see [setTransferOptions] */
    @Volatile internal var transferOptions: TransferOptions = TransferOptions()

    // for tests: runs once a new session joined the open sessions, before the caller gets it (a disconnect right then)
    @Volatile internal var sessionOpened: (suspend (MtProtoSession) -> Unit)? = null

    // for tests: runs once the client found the main session of a new home dc, before followNewHome returns (a disconnect right then)
    @Volatile internal var newHomeFound: (suspend (MtProtoSession) -> Unit)? = null

    /**
     * the sessions of a dc: the main one, eight the parts of downloads take turns on and eight for the parts of uploads; a
     * transfer uses the first four of them, an unthrottled one all eight ([TransferOptions.unthrottled])
     */
    internal enum class Kind(
        /** one of the download sessions */
        val download: Boolean = false,
        /** one of the upload sessions */
        val upload: Boolean = false,
    ) {
        Main,
        Download(download = true), Download2(download = true), Download3(download = true), Download4(download = true),
        Download5(download = true), Download6(download = true), Download7(download = true), Download8(download = true),
        Upload(upload = true), Upload2(upload = true), Upload3(upload = true), Upload4(upload = true),
        Upload5(upload = true), Upload6(upload = true), Upload7(upload = true), Upload8(upload = true),
    }

    private inner class DcSession(val dcId: Int, val kind: Kind, val session: MtProtoSession, val authKeyId: Long) {
        // calls between sessionFor and their end; counted up under the client lock
        val calls = AtomicInteger()

        @Volatile
        var idleSince: Long = System.currentTimeMillis()

        // the collector of the session's events, stopped when the client drops the session
        var watcher: Job? = null

        // the first new session the server reports is covered by the catch-up of connect()
        val gapCovered = AtomicBoolean()

        // a file session's ip version of its last connection, null before the first
        @Volatile
        var ipv6: Boolean? = null

        // a main session's hold on its key and dc in the process; another client's main session of them is refused meanwhile
        val claim = MainSessions.Claim(this@TelegramClient)

        // a client without updates sends every call of its main sessions in invokeWithoutUpdates, so telegram never makes this
        // connection the one it sends updates to (https://core.telegram.org/api/updates#subscribing-to-updates)
        suspend fun <R> call(function: TlFunction<R>, onAnswer: ((R) -> Unit)? = null): R =
            session.invoke(if (kind == Kind.Main && !config.receiveUpdates) InvokeWithoutUpdates(function) else function, onAnswer)

        fun release() {
            idleSince = System.currentTimeMillis()
            calls.decrementAndGet()
        }

        suspend fun close() {
            if (kind == Kind.Main) MainSessions.release(authKeyId, dcId, claim)
            watcher?.cancel()
            // the next session of the dc, also after a restart, goes on with the key, without a key exchange; a save held up by
            // another leaves it out, so a close never waits for the storage for long
            session.boundKey()?.let { keepTemporaryKey(this, it, saveWithinMillis = CLOSE_SAVE_WAIT_MILLIS) }
            session.close()
        }

        /** returns once the session closed its connection, after [close] */
        suspend fun closed() {
            withTimeoutOrNull(CLOSE_WAIT_MILLIS) { session.state.first { it == SessionState.Closed } }
        }
    }

    private var reaper: Job? = null

    // the session puts this around its calls, again after each newly bound key, until one that carried it is answered
    // (/api/invoking)
    private val connectionInit = object : ConnectionInit {
        override fun <R> wrap(function: TlFunction<R>): TlFunction<R> = InvokeWithLayer(
            layer = LAYER,
            query = InitConnection(
                apiId = config.apiId,
                deviceModel = config.deviceModel,
                systemVersion = config.systemVersion,
                appVersion = config.appVersion,
                systemLangCode = config.systemLangCode,
                langPack = config.langPack,
                langCode = config.langCode,
                query = function,
            ),
        )
    }

    /**
     * loads the stored session, makes sure the home dc has an auth key and opens the home
     * connection. on the first connect and after [disconnect], the config of an earlier connect (of
     * this process or stored with the session) is returned once the connection is up, with the
     * catch-up already on its way, and renewed in the background once it expired: the dc addresses
     * are stored apart from it, and telegram's apps do not wait for `help.getConfig` either. without
     * one, and on a connect while connected, it fetches `help.getConfig`. a bound temporary key of an
     * earlier session goes on without a key exchange while it is valid. a [disconnect] before it is
     * done makes it fail with [SessionClosedException], and so does a [close] before or during it
     */
    public suspend fun connect(): Config {
        // a closed client stays closed: nothing of it changes, opens or is claimed (journal 0237)
        if (stateFlow.value == ClientState.Closed) throw SessionClosedException(CLIENT_CLOSED)
        val resuming = offline.value || fetchConfig == null
        offline.value = false
        if (!moveTo(ClientState.Connecting)) throw SessionClosedException(CLIENT_CLOSED)
        ensureLoaded()
        // a connect while connected asks for a fresh config
        val cached = if (resuming) lastConfig ?: storedConfig() else null
        if (cached != null && stored.userId != null) homeGapCovered.set(true)
        if (cached != null && resumed()) return cached
        val result = invokeOn(null, GetConfig, Kind.Main, waitWhileOffline = false)
        updateDcs(result)
        refreshConfigInBackground()
        // the session state watcher may not have caught up yet, the call itself proves the dc is ready
        stateFlow.compareAndSet(ClientState.Connecting, ClientState.Ready)
        return result
    }

    /** the config stored by an earlier start, which becomes the client's; null without one or when this layer cannot read it */
    private fun storedConfig(): Config? {
        val bytes = stored.config ?: return null
        val config = try {
            Config.decode(TlReader(bytes))
        } catch (_: Exception) {
            return null
        }
        // fetched some time ago: its own expires, but no later than a lifetime from now when the clocks differ
        configExpiresAt = minOf(config.expires.toLong() and 0xFFFFFFFFL, System.currentTimeMillis() / 1000 + config.lifetimeSeconds())
        lastConfig = config
        return config
    }

    /** fetches `help.getConfig` each time the last one expires, at once if it has */
    private fun refreshConfigInBackground() {
        if (fetchConfig == null) fetchConfig = { updateDcs(invoke(GetConfig)) }
        configTimer?.cancel()
        configTimer = scope.launch { refreshConfigOnTime() }
    }

    /**
     * opens the home connection with a known config and starts the catch-up on it at once
     * (https://core.telegram.org/api/updates); true once it is up, without waiting for the
     * catch-up (a long `updates.getDifference` must not hold up the caller; an update pushed
     * meanwhile to the old connection is in that difference), false when its session closed for
     * another reason than a [disconnect], which `help.getConfig` then sorts out
     */
    private suspend fun resumed(): Boolean {
        val home = sessionFor(homeDcId, Kind.Main)
        home.release()
        // the catch-up's call goes out with the first message on the new connection
        resubscribe()
        refreshConfigInBackground()
        val state = home.session.state.first { it == SessionState.Connected || it == SessionState.Closed }
        if (state == SessionState.Closed) {
            if (offline.value) throw SessionClosedException("disconnected")
            return false
        }
        stateFlow.compareAndSet(ClientState.Connecting, ClientState.Ready)
        return true
    }

    /** calls [function] on the home dc */
    public suspend fun <R> invoke(function: TlFunction<R>): R = invokeOn(null, function, Kind.Main)

    /** calls [function] on [dcId], importing the authorization there first if the user is logged in */
    public suspend fun <R> invokeOn(dcId: Int, function: TlFunction<R>): R = invokeOn(dcId, function, Kind.Main)

    // waitWhileOffline: a call while disconnect() holds the client offline waits for connect(), or fails without it.
    // movesHome: [dcId] becomes the home dc once it answered, like the dc of a migration.
    // telegram's answer leaves as a copy made here, with the caller's stack (inCaller)
    internal suspend fun <R> invokeOn(dcId: Int?, function: TlFunction<R>, kind: Kind, waitWhileOffline: Boolean = true, movesHome: Boolean = false): R {
        try {
            ensureLoaded()
            var target = dcId ?: homeDcId
            var migrations = 0
            // seconds as a long: a server's FLOOD_WAIT_2147483647 added to an earlier wait must not wrap below the threshold
            var floodWaited = 0L
            var keyResets = 0
            // AUTH_KEY_DUPLICATED answers to this call: the first one on a temporary key runs it again on a newly bound one
            var duplicates = 0
            var reimports = 0
            // the dc of a PHONE_, NETWORK_ or USER_MIGRATE: the home dc once it answered a call
            var newHome: Int? = if (movesHome) dcId else null
            while (true) {
                if (offline.value) {
                    if (!waitWhileOffline) throw SessionClosedException("disconnected")
                    offline.first { !it }
                    if (stateFlow.value == ClientState.Closed) throw SessionClosedException(CLIENT_CLOSED)
                }
                // a download session's flood wait closes the method on its dc only: each dc counts its own file calls
                val gate = floodKey(target, function, kind)
                val closed = floodGate.closed(gate)
                if (closed != null) {
                    // telegram gave this method a flood wait: the call waits it out instead of being sent
                    val e = closed.error()
                    // file parts wait out their flood waits themselves, outside the window of their dc (Download), and
                    // announce premium waits (backOff)
                    if (kind.download || kind != Kind.Main && closed.type == "FLOOD_PREMIUM_WAIT") throw e
                    floodWaited += e.seconds
                    if (floodWaited > config.floodWaitThresholdSeconds) throw e
                    log("flood wait ${e.seconds} s for ${function.toString().takeWhile { it.isLetterOrDigit() || it == '_' }}")
                    delay(closed.millis)
                    continue
                }
                val follow = dcId == null && kind == Kind.Main
                val user = stored.userId
                var used: DcSession? = null
                try {
                    val session = sessionFor(target, kind)
                    used = session
                    try {
                        if (target != homeDcId && target != newHome && stored.userId != null && target !in stored.authorizedDcs) importAuthorization(target, session)
                        // the answer's updates go on as it is received, before a push that comes after it: the caller's
                        // dispatcher (an app's main thread) may resume it only later (journal 0219)
                        val home = kind == Kind.Main && (target == homeDcId || target == newHome)
                        // uploads of the dc hold new parts while a call of its main session waits (Uplink)
                        val uplink = if (kind == Kind.Main) uplink(target) else null
                        val mainCall = uplink?.mainCallStarted() ?: 0L
                        val result = try {
                            session.call(function, if (home) { value -> resultListeners.forEach { it(function, value) } } else null)
                        } catch (e: RpcException) {
                            // an error of the dc itself, e.g. SESSION_PASSWORD_NEEDED after USER_MIGRATE, proves it as well
                            if (target == newHome && e !is MigrateException) setHomeDc(target)
                            throw e
                        } finally {
                            uplink?.mainCallEnded(mainCall)
                        }
                        if (target == newHome) setHomeDc(target)
                        afterCall(target, function, result)
                        return result
                    } finally {
                        session.release()
                    }
                } catch (e: MigrateException) {
                    // downloads follow FILE_MIGRATE themselves so every part goes to the file's dc
                    if (kind.download || ++migrations > MAX_MIGRATIONS) throw e
                    log("${e.errorMessage}: moving to dc ${e.dcId}")
                    // stored only after the dc answered: a server naming a dc that cannot be reached must not leave the session there
                    newHome = if (follow && e.kind in setOf("PHONE", "NETWORK", "USER")) e.dcId else null
                    target = e.dcId
                } catch (e: FloodWaitException) {
                    // SLOWMODE_WAIT_X belongs to a chat and goes to the caller, like the other 420 waits that are no flood wait
                    if (!floodGate.close(floodKey(target, function, kind), e)) throw e
                    if (kind.download || kind != Kind.Main && e.type == "FLOOD_PREMIUM_WAIT") throw e
                    if (floodWaited + e.seconds > config.floodWaitThresholdSeconds) throw e
                    // the gate holds this call, and every other call of the method, until the wait is over
                } catch (e: RpcException) {
                    if (e.code == 406 && e.errorMessage == AUTH_KEY_DUPLICATED) {
                        val again = duplicates++ > 0
                        // the run on a newly bound temporary key is no key reset; one on a new permanent key is
                        if (!duplicated(target, user, used, function, again) || (again && ++keyResets > 1)) throw e
                    } else if (e.code != 401 || !unauthorized(target, user, e) || ++reimports > 1) {
                        throw e
                    }
                } catch (e: TransportErrorException) {
                    if (e.code != 404 || ++keyResets > 1) throw e
                    resetKey(target, used?.authKeyId)
                } catch (e: AuthKeyUnknownException) {
                    if (++keyResets > 1) throw e
                    resetKey(target, used?.authKeyId)
                } catch (e: SessionClosedException) {
                    if (stateFlow.value == ClientState.Closed) throw e
                    // disconnect() closed it: the call waits for connect() and goes out on the new connection
                    if (offline.value && waitWhileOffline) continue
                    if (offline.value) throw e
                    if (++keyResets > 1) throw e
                    // only the closed session goes; another one of the dc may have replaced it already
                    used?.let { forget(it) }
                }
            }
        } catch (e: RpcException) {
            throw e.inCaller(function)
        }
    }

    /** one export and import per dc at a time; calls that waited for it find the dc authorized */
    private suspend fun importAuthorization(dcId: Int, session: DcSession) {
        val importLock = synchronized(lock) { importLocks.getOrPut(dcId) { Mutex() } }
        importLock.withLock {
            if (stored.userId == null || dcId in stored.authorizedDcs) return
            log("exporting authorization to dc $dcId")
            val exported = invoke(ExportAuthorization(dcId))
            session.call(ImportAuthorization(exported.id, exported.bytes))
            synchronized(lock) { stored = stored.copy(authorizedDcs = stored.authorizedDcs + dcId) }
            persist()
        }
    }

    /**
     * a 401 for a call made as [user] on [dcId]: on the home dc a logout error ends the login, on
     * another dc the imported authorization is dropped; true if the call should run again with a new import
     */
    private suspend fun unauthorized(dcId: Int, user: Long?, e: RpcException): Boolean {
        if (user == null || e.errorMessage !in LOGOUT_ERRORS) return false
        if (dcId == homeDcId) {
            // AUTH_KEY_UNREGISTERED is what a key that never logged in gets: it can log in again
            if (loggedOut(user, dropHomeKey = e.errorMessage != "AUTH_KEY_UNREGISTERED", reason = e.errorMessage)) log("${e.errorMessage} on the home dc: logged out")
            return false
        }
        val dropped = synchronized(lock) {
            (stored.userId == user && dcId in stored.authorizedDcs).also { if (it) stored = stored.copy(authorizedDcs = stored.authorizedDcs - dcId) }
        }
        if (dropped) {
            log("${e.errorMessage} on dc $dcId: importing the authorization again")
            persist()
        }
        return dropped
    }

    /**
     * `406 AUTH_KEY_DUPLICATED` for [function], made on [session] of [dcId]: telegram saw the login over two connections at once
     * (https://core.telegram.org/api/errors#406-not-acceptable). with perfect forward secrecy the call went on a temporary key:
     * the first one drops the dc's temporary keys, its sessions close and bind new ones, and the call runs once more: one
     * 406 is often a false alarm after a reconnect race, a login ended for good refuses again. the same answer [again]
     * on the new key, or one on the permanent key itself, means the login ended: on the home dc the login of [user] ends and
     * the home key goes with it, elsewhere that dc's key goes. true if the call should run again
     */
    private suspend fun duplicated(dcId: Int, user: Long?, session: DcSession?, function: TlFunction<*>, again: Boolean): Boolean {
        val name = function.toString().takeWhile { it.isLetterOrDigit() || it == '_' }
        val permanent = session?.authKeyId?.let { hexId(it) } ?: "?"
        val temporary = session?.session?.boundKey()
        val key = when {
            !config.perfectForwardSecrecy -> "the permanent key $permanent"
            temporary == null -> "a temporary key of the permanent key $permanent"
            else -> "the temporary key ${hexId(temporary.key.id)} (dc ${temporary.handshakeDcId}) of the permanent key $permanent"
        }
        if (config.perfectForwardSecrecy && session != null && !again) {
            log("$AUTH_KEY_DUPLICATED for $name on $key of dc $dcId: its temporary keys go, the call runs once more on a newly bound one")
            dropTemporaryKeys(dcId, session.authKeyId, temporary?.key?.id)
            return true
        }
        val how = if (again) "again, on $key bound since," else "on $key"
        if (dcId == homeDcId && user != null) {
            if (loggedOut(user, dropHomeKey = true, reason = AUTH_KEY_DUPLICATED)) log("$AUTH_KEY_DUPLICATED for $name $how of the home dc: logged out, the key is dropped")
            return false
        }
        log("$AUTH_KEY_DUPLICATED for $name $how of dc $dcId: dropping its key")
        resetKey(dcId, session?.authKeyId)
        return dcId != homeDcId
    }

    // temporary keys telegram answered AUTH_KEY_DUPLICATED on: a session that closes with one does not keep it for the next
    private val refusedTemporaryKeys: MutableSet<Long> = ConcurrentHashMap.newKeySet()

    /**
     * after `AUTH_KEY_DUPLICATED` on the temporary key [keyId] (null: not known) of the permanent key [permanentKeyId]: the
     * stored temporary keys of that permanent key go, and the sessions of [dcId] on it close, so each one binds a new key and
     * starts a new server session. nothing happens when another call did it already and no session uses [keyId] any more
     */
    private suspend fun dropTemporaryKeys(dcId: Int, permanentKeyId: Long, keyId: Long?) {
        val closed = synchronized(lock) {
            val open = sessions.values.filter { it.dcId == dcId && it.authKeyId == permanentKeyId }
            val kept = stored.temporaryKeys.values.filter { it.permanentKeyId == permanentKeyId }
            val keys = (open.mapNotNull { it.session.boundKey()?.key?.id } + kept.map { AuthKey(it.key).id }).toSet()
            if (keyId != null && keyId !in keys) return
            refusedTemporaryKeys += keys
            keyId?.let { refusedTemporaryKeys += it }
            stored = stored.copy(temporaryKeys = stored.temporaryKeys.filterValues { it.permanentKeyId != permanentKeyId })
            open.forEach { sessions.remove(it.dcId to it.kind, it) }
            open
        }
        closed.forEach { it.close() }
        persist()
    }

    /**
     * forgets the login of [user] (null: whoever is logged in) and the keys of the other dcs with
     * their sessions, so a later login cannot inherit their imported authorizations; the home key
     * goes too with [dropHomeKey]. [reason] goes with the event. false if a newer login replaced [user] meanwhile
     */
    internal suspend fun loggedOut(user: Long?, dropHomeKey: Boolean, reason: String? = null): Boolean {
        val closed = synchronized(lock) {
            if (user != null && stored.userId != user) return false
            val dropped = stored.authKeys.keys.filter { it != stored.homeDcId || dropHomeKey }.toSet()
            stored = stored.copy(
                userId = null,
                authorizedDcs = emptySet(),
                authKeys = stored.authKeys - dropped,
                salts = stored.salts - dropped,
                authKeyCreatedAt = stored.authKeyCreatedAt - dropped,
                pushSecret = null,
                // the temporary keys go with the login, also those bound to a permanent key that stays
                temporaryKeys = emptyMap(),
                // the config carries the user's autologin_token; the next connect fetches one, the addresses stay
                config = null,
            )
            lastConfig = null
            sessions.keys.filter { it.first in dropped }.mapNotNull { sessions.remove(it) }
        }
        closed.forEach { it.close() }
        persist()
        eventFlow.tryEmit(ClientEvent.AuthorizationChanged(null, reason))
        return true
    }

    private suspend fun afterCall(dcId: Int, function: TlFunction<*>, result: Any?) {
        when {
            result is Authorization -> authorized(dcId, result)
            // a future auth token given back with the phone number logs in at once (https://core.telegram.org/api/auth#future-auth-tokens)
            result is SentCodeSuccess -> (result.authorization as? Authorization)?.let { authorized(dcId, it) }
            function is LogOut -> loggedOut(user = null, dropHomeKey = false)
        }
    }

    /** records a login on [dcId], which becomes the home dc; also used for authorizations wrapped in other results */
    internal suspend fun authorized(dcId: Int, authorization: Authorization) {
        val id = (authorization.user as? User)?.id
        val moved = synchronized(lock) {
            val moved = stored.homeDcId != dcId
            stored = stored.copy(userId = id, authorizedDcs = setOf(dcId), homeDcId = dcId)
            moved
        }
        if (moved) followNewHome(dcId)
        persist()
        // the temporary keys are kept from the login on
        synchronized(lock) { sessions.values.toList() }.forEach { s -> s.session.boundKey()?.let { keepTemporaryKey(s, it) } }
        if (moved) eventFlow.tryEmit(ClientEvent.HomeDcChanged(dcId))
        eventFlow.tryEmit(ClientEvent.AuthorizationChanged(id))
    }

    private suspend fun ensureLoaded() {
        if (loaded) return
        loadLock.withLock {
            if (loaded) return
            val saved = config.storage.load()?.takeIf { it.testMode == config.testMode }
            synchronized(lock) {
                if (saved != null) {
                    // an expired temporary key is unknown to the server: it goes before anything tries it
                    stored = forStorage(if (saved.dcs.isEmpty()) saved.copy(dcs = config.dcs) else saved)
                    scheduleExpirySave()
                }
                loaded = true
            }
        }
    }

    /** the logged in user of the stored session, loaded from storage first if no call did that yet */
    internal suspend fun loadedUserId(): Long? {
        ensureLoaded()
        return userId
    }

    // the snapshot is taken inside the storage's turn, so of two saves the newer one lands last
    private suspend fun persist() {
        persistLock.withLock { save() }
    }

    /**
     * [persist] unless the storage's turn comes later than [waitMillis]: a save that does not end, or a turn gone to a caller
     * whose thread runs nothing, holds up the saves after it; false when it gave up
     */
    private suspend fun persistWithin(waitMillis: Long): Boolean {
        var turn = false
        // the flag and not the timeout's result: a turn that came as the time ran out is taken all the same, and given back
        withTimeoutOrNull(waitMillis) {
            persistLock.lock()
            turn = true
        }
        if (!turn) return false
        try {
            save()
        } finally {
            persistLock.unlock()
        }
        return true
    }

    /**
     * the stored session written out, in the storage's turn. the client goes on from memory, the storage only holds it for the
     * next start: one that takes no write now (a full disk, a busy key store) ends neither the work the save came with nor the
     * client, and gets the session again until it takes it (journal 0279)
     */
    private suspend fun save() {
        try {
            config.storage.save(forStorage(synchronized(lock) { stored }))
            unsaved = false
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!unsaved) log("the session could not be saved, it is saved again until it is: $e")
            unsaved = true
            saveAgain()
        }
    }

    // both changed in the storage's turn alone, so a save that fails as the job ends starts another
    @Volatile
    private var unsaved = false
    private var savingAgain: Job? = null

    private fun saveAgain() {
        if (savingAgain != null) return
        savingAgain = scope.launch {
            var wait = MIN_SAVE_RETRY_MILLIS
            while (true) {
                delay(wait)
                wait = minOf(wait * 2, MAX_SAVE_RETRY_MILLIS)
                val landed = persistLock.withLock {
                    if (unsaved) save()
                    (!unsaved).also { if (it) savingAgain = null }
                }
                if (landed) break
            }
        }
    }

    /**
     * a temporary key that may be used and stored: not expired, and not further ahead than its
     * lifetime (a clock that was ahead when it was made must not make it last for good)
     */
    private fun usable(key: StoredTemporaryKey, now: Long): Boolean =
        key.expiresAtMillis > now && key.expiresAtMillis - now <= config.session.temporaryKeySeconds * 1000L + KEY_CLOCK_MARGIN_MILLIS

    /** the stored bound temporary key of [permanent] for [handshakeDcId], kept by the last session that used it, if usable */
    private suspend fun boundTemporaryKey(permanent: AuthKey, handshakeDcId: Int): BoundTemporaryKey? =
        synchronized(lock) { stored.temporaryKeys[handshakeDcId] }
            ?.takeIf { it.permanentKeyId == permanent.id && usable(it, System.currentTimeMillis()) }
            ?.let { BoundTemporaryKey(AuthKey(it.key), handshakeDcId, it.expiresAtMillis, it.renewAtMillis, it.bindExpiresAt, it.salts.current, it.salts.future) }

    /** [session] as the storage gets it: usable temporary keys only, none without pfs or for a storage that does not keep them */
    private fun forStorage(session: StoredSession): StoredSession {
        if (session.temporaryKeys.isEmpty()) return session
        val now = System.currentTimeMillis()
        val keys = if (config.perfectForwardSecrecy && config.storage.keepsTemporaryKeys) session.temporaryKeys.filterValues { usable(it, now) } else emptyMap()
        return if (keys.size == session.temporaryKeys.size) session else session.copy(temporaryKeys = keys)
    }

    // saves when the first kept temporary key expires, so it leaves the disk then and not with the next change
    private var expirySave: Job? = null

    @Synchronized
    private fun scheduleExpirySave() {
        expirySave?.cancel()
        expirySave = null
        if (!config.storage.keepsTemporaryKeys) return
        val first = stored.temporaryKeys.values.minOfOrNull { it.expiresAtMillis } ?: return
        expirySave = scope.launch {
            delay(maxOf(first - System.currentTimeMillis(), 0L) + 1)
            val now = System.currentTimeMillis()
            synchronized(lock) { stored = stored.copy(temporaryKeys = stored.temporaryKeys.filterValues { usable(it, now) }) }
            persist()
            scheduleExpirySave()
        }
    }

    /** changes the stored session with [change] and saves it, loading it from the storage first */
    internal suspend fun amendSession(change: (StoredSession) -> StoredSession) {
        ensureLoaded()
        synchronized(lock) { stored = change(stored) }
        persist()
    }

    /** the secret of encrypted pushes stored with the session, see [registerPushDevice] */
    internal suspend fun pushSecret(): ByteArray? {
        ensureLoaded()
        return synchronized(lock) { stored.pushSecret }
    }

    internal suspend fun setPushSecret(secret: ByteArray?) {
        ensureLoaded()
        synchronized(lock) { stored = stored.copy(pushSecret = secret) }
        persist()
    }

    /**
     * the log of the [kind] session of [dcId]: each of its lines ends with the dc and the session, ` · dc 2 download3`, so a
     * log of many sessions tells which one went quiet (journal 0268)
     */
    private fun sessionLogger(dcId: Int, kind: Kind): ProtocolLogger? {
        val logger = config.logger ?: return null
        val tag = " · dc $dcId ${kind.name.lowercase()}"
        return ProtocolLogger { line -> logger.log(line + tag) }
    }

    private fun log(line: String) {
        config.logger?.log(line)
    }

    // the method of [function] in the flood gate: a download session's on dc [dcId] alone, any other call's on every dc
    private fun floodKey(dcId: Int, function: TlFunction<*>, kind: Kind): Long {
        val method = function.constructorId.toLong() and 0xffffffffL
        return if (kind.download) dcId.toLong() shl 32 or method else method
    }

    internal suspend fun setHomeDc(dcId: Int) {
        val moved = synchronized(lock) { (stored.homeDcId != dcId).also { if (it) stored = stored.copy(homeDcId = dcId) } }
        if (!moved) return
        followNewHome(dcId)
        persist()
        eventFlow.tryEmit(ClientEvent.HomeDcChanged(dcId))
    }

    private suspend fun updateDcs(config: Config) {
        configExpiresAt = System.currentTimeMillis() / 1000 + config.lifetimeSeconds()
        lastConfig = config
        val addresses = dcAddresses(config.dcOptions, this.config.testMode)
        if (addresses.isNotEmpty()) log("dc options: ${addresses.filter { !it.media && !it.ipv6 }.joinToString { "dc${it.id} ${it.host}:${it.port}" }}")
        synchronized(lock) {
            // kept for the next start, whose connect returns it at once
            stored = stored.copy(dcs = addresses.ifEmpty { stored.dcs }, config = config.toByteArray())
            if (addresses.isNotEmpty()) configGeneration++
        }
        persist()
    }

    /**
     * the dc options of an `updateDcOptions` (https://core.telegram.org/constructor/updateDcOptions) merged into the addresses
     * the client dials: those of each dc, kind (media or not) and ip version they name replace the ones known, the others
     * stay; kept with the session. the next dial of those dcs takes them, the next
     * `help.getConfig` replaces the list again. [UpdatesManager] hands them on
     */
    internal fun mergeDcOptions(options: List<DcOption>) {
        val added = dcAddresses(options, config.testMode)
        if (added.isEmpty()) return
        scope.launch {
            val named = added.mapTo(HashSet()) { Triple(it.id, it.media, it.ipv6) }
            synchronized(lock) {
                val known = stored.dcs.ifEmpty { config.dcs }
                stored = stored.copy(dcs = added + known.filter { Triple(it.id, it.media, it.ipv6) !in named })
                configGeneration++
            }
            log("dc options from an update: ${added.joinToString { "dc${it.id} ${it.host}:${it.port}" }}")
            persist()
        }
    }

    /**
     * fetches `help.getConfig` again once its `expires` passed; addresses "may change frequently"
     * (https://core.telegram.org/api/datacenter). a failure is logged and tried again a minute later
     */
    private suspend fun refreshConfigIfExpired() {
        val expires = configExpiresAt
        if (expires == 0L || System.currentTimeMillis() / 1000 < expires) return
        val fetch = fetchConfig ?: return
        configLock.withLock {
            if (configExpiresAt != expires) return
            log("config expired, fetching it again")
            try {
                fetch()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log("help.getConfig failed: ${e.message}")
                configExpiresAt = System.currentTimeMillis() / 1000 + CONFIG_RETRY_SECONDS
            }
        }
    }

    /**
     * fetches `help.getConfig` each time its `expires` passes while connected, so the addresses
     * stay current also when no new session opens; at most once a second
     */
    private suspend fun refreshConfigOnTime() {
        while (true) {
            delay(maxOf(configExpiresAt * 1000 - System.currentTimeMillis(), MIN_CONFIG_WAIT_MILLIS))
            refreshConfigIfExpired()
        }
    }

    /**
     * `MTPROTO_CLUSTER_INVALID` from a file call on [dcId] made with the addresses of [generation]:
     * the file session dialed an address that moved. fetches `help.getConfig` once for every part
     * that saw this generation and closes the file sessions of the dc, so the next call dials anew
     */
    internal suspend fun clusterInvalid(dcId: Int, generation: Int) {
        configLock.withLock {
            if (configGeneration != generation) return
            log("MTPROTO_CLUSTER_INVALID on dc $dcId, fetching the config again")
            updateDcs(invoke(GetConfig))
            val removed = synchronized(lock) {
                sessions.keys.filter { it.first == dcId && it.second != Kind.Main }.mapNotNull { sessions.remove(it) }
            }
            removed.forEach { it.close() }
        }
    }

    /**
     * dials the addresses of [dcId], for file sessions those of [fileAddresses] (https://core.telegram.org/api/files) on the
     * [route] of the session, the built-in ones of the config after those of the server, so a server's list that leads nowhere
     * does not strand the session; through an mtproxy one address per handshake dc id, the proxy picks the dc's address itself
     */
    private fun dialer(dcId: Int, route: MediaRoute? = null): Dialer {
        val addresses = { viaProxy(addresses(dcId, media = route != null, regular = route?.regular == true)) }
        if (addresses().isEmpty()) throw MtProtoException("no address known for dc $dcId")
        return Dialer(addresses, ::connectTo, ::log)
    }

    /**
     * the addresses of [dcId] to dial, for file sessions ([media]) in the ip version of the main connection ([ipVersion]),
     * the regular ones of it for a file session that left the media addresses ([regular])
     */
    private fun addresses(dcId: Int, media: Boolean, regular: Boolean = false): List<DcAddress> {
        val all = (candidates(stored.dcs, dcId, media) + candidates(config.dcs, dcId, media)).distinct()
        return if (media) fileAddresses(all, ipVersion(dcId), regular) else all
    }

    // the ip version of the address each dc's main session connected over last: its file sessions take the same one
    private val mainIpVersions = ConcurrentHashMap<Int, Boolean>()

    /** the ip version the file sessions of [dcId] take: its main session's, else the home dc's; null before either connected */
    private fun ipVersion(dcId: Int): Boolean? = mainIpVersions[dcId] ?: mainIpVersions[homeDcId]

    // the uplink of each dc as its uploads find it, and the calls of its main session waiting for an answer
    private val uplinks = ConcurrentHashMap<Int, Uplink>()

    /** the [Uplink] of [dcId], which its uploads pace their parts by */
    internal fun uplink(dcId: Int): Uplink = uplinks.getOrPut(dcId) { Uplink() }

    // what the sessions of each dc got answered, so a file session tells a connection of its own that died from a stalled link
    private val answersOfDcs = ConcurrentHashMap<Int, DcAnswers>()

    // when the sessions of each key last started over for an answer of an older layer, so it happens once per key and interval
    internal val layerResets = LayerResets()

    // the push last found to hold a constructor of an older layer: every collector of rawUpdates decodes the same array
    private val olderLayerPush = AtomicReference<ByteArray?>()

    /**
     * [bytes], pushed by the home dc, named [constructorId], which no constructor of this layer has: telegram sends one of
     * an older layer at times, and asks for a new connection, initConnection again and `updates.getDifference`
     * (https://core.telegram.org/api/invoking#layers). the home session starts over, once per push; the catch-up follows
     * its [SessionEvent.Connected]
     */
    internal fun olderLayerPush(bytes: ByteArray, constructorId: Int) {
        if (olderLayerPush.getAndSet(bytes) === bytes) return
        val home = synchronized(this) { homeFollowed } ?: return
        home.session.olderLayer(constructorId, "an update")
    }

    /**
     * a file session of [dcId] about to dial waits while the main session of the dc, else of the home dc, gets no answer
     * ([MtProtoSession.gettingThrough]): on a throttled path its connections go unanswered as well, and four to eight
     * sessions dialing a second apart each only made the path worse. it waits [mainSessionWaitMillis] at most, then dials
     * all the same: the media address may work while the main one does not, and a tester's downloads waited on a main
     * session that got no answer for minutes (journal 0268)
     */
    private suspend fun awaitMainSession(dcId: Int) {
        val main = synchronized(lock) { sessions[dcId to Kind.Main] ?: sessions[homeDcId to Kind.Main] } ?: return
        if (main.session.gettingThrough.value) return
        val limit = mainSessionWaitMillis
        log("the main session of dc ${main.dcId} gets no answer: a file session of dc $dcId waits for it before dialing, ${limit / 1000} s at most")
        val started = System.nanoTime()
        val through = withTimeoutOrNull(limit) { main.session.gettingThrough.first { it } } != null
        val waited = (System.nanoTime() - started) / 1_000_000
        log(
            if (through) {
                "the main session of dc ${main.dcId} gets answers again: a file session of dc $dcId dials after $waited ms"
            } else {
                "the main session of dc ${main.dcId} still gets no answer after $waited ms: a file session of dc $dcId dials all the same"
            },
        )
    }

    /** the longest a file session waits for the main session before it dials ([awaitMainSession]); tests shorten it */
    @Volatile
    internal var mainSessionWaitMillis: Long = MAIN_SESSION_WAIT_MILLIS

    /** how long the call of a download part of the given size may go unanswered before it is asked again; tests shorten it */
    @Volatile
    internal var partDeadlineMillis: (Int) -> Long = ::partDeadline

    /**
     * whether a session of [dcId] among [kinds], or the dc's main session, lost a connection for want of an answer and no
     * message came through since ([MtProtoSession.gettingThrough]): the uploads of the dc keep one part in flight meanwhile
     */
    internal suspend fun struggling(dcId: Int, kinds: List<Kind>): Boolean {
        val open = synchronized(lock) { (kinds + Kind.Main).mapNotNull { sessions[dcId to it] } }
        return open.any { !it.session.gettingThrough.value }
    }

    /**
     * the settings of a [kind] session: the containers of a file session take one upload part each ([FILE_CONTAINER_CALL_BYTES]),
     * and it backs off after connections without an answer ([SessionConfig.fileSession])
     */
    private fun sessionConfig(kind: Kind): SessionConfig = if (kind == Kind.Main) config.session else
        config.session.copy(maxContainerCallBytes = minOf(config.session.maxContainerCallBytes, FILE_CONTAINER_CALL_BYTES), fileSession = true)

    /**
     * the main session of [dcId] connected over an address of [ipv6]: file sessions whose connection is of an ip version they
     * may no longer take close, so the key is not used over both for longer than that (a vpn may send ipv4 and ipv6 out
     * different ways); they dial in the new one with their next call. only the address that connected counts: the dialer
     * also starts addresses that never connect (happy eyeballs, the next address after a silent connection), and an ipv6
     * one a vpn without an ipv6 route fails at once must neither close the file sessions nor send them to ipv6
     */
    private suspend fun pinIpVersion(dcId: Int, ipv6: Boolean) {
        if (mainIpVersions.put(dcId, ipv6) == ipv6) return
        val moved = synchronized(lock) {
            val stale = sessions.filterValues { s -> s.kind != Kind.Main && s.ipv6.let { v -> v != null && addresses(s.dcId, media = true).none { it.ipv6 == v } } }
            stale.keys.mapNotNull { sessions.remove(it) }
        }
        if (moved.isEmpty()) return
        log("the main session of dc $dcId connected over ipv${if (ipv6) 6 else 4}: closing ${moved.size} file session(s) on the other ip version")
        moved.forEach { it.close() }
        moved.forEach { it.closed() }
    }

    // an mtproxy, also one behind a WEB relay, picks the dc's address itself: one dial per handshake dc id
    internal fun viaProxy(addresses: List<DcAddress>): List<DcAddress> =
        if (transport.proxy is TransportProxy.MtProxy || transport.proxy is TransportProxy.Web) addresses.distinctBy { it.handshakeDcId } else addresses

    /** a transport to [address], through the proxy of the moment */
    internal suspend fun connectTo(address: DcAddress): MtProtoTransport =
        MtProtoTransport.connect(address.host, address.port, transport, TcpConnection.factory(), random, address.handshakeDcId)

    private suspend fun sessionFor(dcId: Int, kind: Kind): DcSession {
        synchronized(lock) { sessions[dcId to kind]?.let { it.calls.incrementAndGet(); return it } }
        // close() sets offline back to false, so a call after it would open a session, a main one claimed for good (journal 0228)
        if (stateFlow.value == ClientState.Closed) throw SessionClosedException(CLIENT_CLOSED)
        // the main session of the home dc fetches the config, so it never waits for one
        if (dcId != homeDcId || kind != Kind.Main) refreshConfigIfExpired()
        val dcLock = synchronized(lock) { dcLocks.getOrPut(dcId) { Mutex() } }
        return dcLock.withLock {
            synchronized(lock) { sessions[dcId to kind]?.also { it.calls.incrementAndGet() } }?.let { return@withLock it }
            val route = if (kind == Kind.Main) null else MediaRoute(dcId, ::log)
            val dialer = dialer(dcId, route)
            val messageIds = MessageIdGenerator()
            var opened: DcSession? = null
            val connect: suspend () -> MtProtoTransport = if (route == null) ({
                val transport = dialer.dial()
                try {
                    pinIpVersion(dcId, dialer.address.ipv6)
                } catch (e: Throwable) {
                    transport.close()
                    throw e
                }
                transport
            }) else ({
                awaitMainSession(dcId)
                val transport = route.dial(dialer)
                val address = dialer.address
                // the main session moved to the other ip version while this one dialed
                if (addresses(dcId, media = true).none { it.ipv6 == address.ipv6 }) {
                    transport.close()
                    throw IOException("the main session of dc $dcId moved to the other ip version")
                }
                route.opened(transport, address)
                opened?.ipv6 = address.ipv6
                transport
            })
            val known = synchronized(lock) { stored.authKeys[dcId] }
            val key: AuthKey
            val salts: ServerSalts
            if (known != null) {
                key = AuthKey(known)
                // without a stored salt the server answers bad_server_salt with the right one
                salts = synchronized(lock) { stored.salts[dcId] } ?: ServerSalts(0L)
            } else {
                val result = createPermanentKey(dcId, messageIds)
                key = result.authKey
                salts = ServerSalts(result.serverSalt)
                synchronized(lock) {
                    // with the creation time, for the 60 s rule of /api/pfs also after a restart
                    stored = stored.copy(
                        authKeys = stored.authKeys + (dcId to key.toByteArray()),
                        salts = stored.salts + (dcId to salts),
                        authKeyCreatedAt = stored.authKeyCreatedAt + (dcId to System.currentTimeMillis()),
                    )
                }
                persist()
            }
            val temporaryKeys = if (config.perfectForwardSecrecy) {
                TemporaryKeys(
                    config.serverKeys,
                    handshakeDcId = { dialer.address.handshakeDcId },
                    bind = { permAuthKeyId, nonce, expiresAt, encryptedMessage -> BindTempAuthKey(permAuthKeyId, nonce, expiresAt, encryptedMessage) },
                    permanentKeyCreatedAtMillis = synchronized(lock) { stored.authKeyCreatedAt[dcId] } ?: 0L,
                    boundKey = { handshakeDcId -> boundTemporaryKey(key, handshakeDcId) },
                )
            } else {
                null
            }
            // a bound temporary key of this permanent key for the address dialed first goes on, also one in use by another session
            // of the dc (the server keeps one temporary key usable by every connection of the dc, a separate one for media addresses); so does
            // one for an address the session moves to later ([TemporaryKeys.boundKey]), a file session leaving the media address
            val resumeKey = if (temporaryKeys == null) null else boundTemporaryKey(key, dialer.address.handshakeDcId)
            val session = MtProtoSession(
                key, salts.current, messageIds, random, connect, sessionConfig(kind), sessionLogger(dcId, kind),
                initialFutureSalts = salts.future, temporaryKeys = temporaryKeys, connectionInit = connectionInit,
                resumeKey = resumeKey, dcAnswers = answersOfDcs.getOrPut(dcId) { DcAnswers() }, layerResets = layerResets,
            )
            val dcSession = DcSession(dcId, kind, session, key.id)
            opened = dcSession
            // one main session per key and dc in the process: refused while another client's is open (AUTH_KEY_DUPLICATED);
            // the session was not started, nothing is left to close
            if (kind == Kind.Main) MainSessions.claim(key.id, dcId, dcSession.claim)
            if (dcId == homeDcId && kind == Kind.Main && homeGapCovered.getAndSet(false)) dcSession.gapCovered.set(true)
            val current = synchronized(lock) {
                // a logout or a key reset may have dropped the key meanwhile; a session on it could act for the old login. a close
                // meanwhile took the open sessions under this lock, so one opened after it would stay open
                (!offline.value && stateFlow.value != ClientState.Closed && stored.authKeys[dcId]?.let { AuthKey(it).id } == key.id).also {
                    if (!it) return@also
                    sessions[dcId to kind] = dcSession
                    dcSession.calls.incrementAndGet()
                    if (kind != Kind.Main && reaper == null && config.fileSessionIdleMillis > 0) reaper = scope.launch { closeIdleFileSessions() }
                    // started and watched before whatever takes it out of the open sessions (a disconnect, a reset) can close it:
                    // a watcher started after its close would never be cancelled
                    session.start()
                    watch(dcSession)
                }
            }
            if (!current) {
                // the session never starts
                if (kind == Kind.Main) MainSessions.release(key.id, dcId, dcSession.claim)
                throw SessionClosedException(
                    when {
                        stateFlow.value == ClientState.Closed -> CLIENT_CLOSED
                        offline.value -> "disconnected"
                        else -> "the auth key of dc $dcId was dropped"
                    },
                )
            }
            sessionOpened?.invoke(session)
            dcSession
        }
    }

    /**
     * runs the key exchange for the permanent key of [dcId] over a regular address, like the main
     * connection. timeouts, i/o and transport errors are tried again with backoff, a few times;
     * failed checks are not (https://core.telegram.org/mtproto/security_guidelines)
     */
    private suspend fun createPermanentKey(dcId: Int, messageIds: MessageIdGenerator): AuthKeyResult {
        val regular = dialer(dcId)
        var backoff = config.session.reconnectDelayMillis
        var attempt = 1
        while (true) {
            try {
                val transport = regular.dial()
                val address = regular.address
                log("creating auth key for dc $dcId (${address.host}:${address.port})")
                try {
                    return AuthKeyExchange(
                        transport, config.serverKeys, address.handshakeDcId, random, messageIds,
                        listener = { log("handshake: $it") },
                    ).run()
                } finally {
                    transport.close()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val transient = e is IOException || e is TransportErrorException ||
                    (e is AuthKeyExchangeException && e.cause is TimeoutCancellationException)
                if (!transient || attempt >= KEY_EXCHANGE_ATTEMPTS) throw e
                log("auth key exchange with dc $dcId failed (${e.message}), trying again in $backoff ms")
                delay(backoff)
                backoff = minOf(backoff * 2, config.session.maxReconnectDelayMillis)
                attempt++
            }
        }
    }

    private fun watch(dcSession: DcSession) {
        dcSession.watcher = scope.launch {
            dcSession.session.sessionEvents.collect { event ->
                when (event) {
                    // a file session carries no updates, so one the server starts anew lost none (journal 0272)
                    is SessionEvent.NewSession ->
                        if (config.receiveUpdates && dcSession.kind == Kind.Main && dcSession.dcId == homeDcId && !dcSession.gapCovered.getAndSet(false)) eventFlow.tryEmit(ClientEvent.UpdatesGap)
                    is SessionEvent.Connected -> if (dcSession.kind == Kind.Main && dcSession.dcId == homeDcId) resubscribe()
                    // not in this coroutine: dropping the key closes the session and stops its watcher
                    SessionEvent.AuthKeyInvalid -> scope.launch { resetKey(dcSession.dcId, dcSession.authKeyId) }
                    is SessionEvent.SaltsChanged -> storeSalts(dcSession, event.salts)
                    is SessionEvent.TemporaryKeyChanged -> keepTemporaryKey(dcSession, event.key)
                    is SessionEvent.TemporaryKeyLost -> dropTemporaryKey(event.handshakeDcId, event.keyId)
                }
            }
        }
        if (dcSession.kind == Kind.Main && dcSession.dcId == homeDcId) followHome(dcSession)
    }

    /** the pushes and the state of [dcSession], the main session of the home dc, become the client's */
    @Synchronized
    private fun followHome(dcSession: DcSession) {
        homeJob?.cancel()
        homeFollowed?.session?.onUnhandled = null
        homeFollowed = dcSession
        dcSession.session.onUnhandled = { bytes -> pushListeners.forEach { it(bytes) } }
        homeJob = scope.launch {
            launch { dcSession.session.unhandled.collect { updatesFlow.tryEmit(it) } }
            dcSession.session.state.collect { s ->
                moveTo(
                    when (s) {
                        SessionState.Connected -> ClientState.Ready
                        SessionState.Connecting -> ClientState.Connecting
                        SessionState.Disconnected -> ClientState.Disconnected
                        SessionState.Closed -> ClientState.Disconnected
                    },
                )
            }
        }
    }

    /**
     * after the home dc moved to [dcId]: its main session, opened while it was not home yet, is followed now, inside the lock
     * like its start: a disconnect between the lookup and the follow left a closed session followed
     */
    private suspend fun followNewHome(dcId: Int) {
        val main = synchronized(lock) { sessions[dcId to Kind.Main]?.also { followHome(it) } } ?: return
        newHomeFound?.invoke(main.session)
    }

    /**
     * the home connection was replaced: telegram sends updates only to the connection that last
     * carried an api call (https://core.telegram.org/api/updates#subscribing-to-updates), so while
     * logged in one goes out now. with an [UpdatesManager] that is its `updates.getDifference`
     * after [ClientEvent.UpdatesGap], which also fetches what was missed; without one `updates.getState`. a client without
     * updates ([ClientConfig.receiveUpdates]) asks for nothing
     */
    private fun resubscribe() {
        if (stored.userId == null || !config.receiveUpdates) return
        eventFlow.tryEmit(ClientEvent.UpdatesGap)
        if (updateFollowers.get() > 0 || !subscribing.compareAndSet(false, true)) return
        scope.launch {
            try {
                invoke(GetState)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log("updates.getState after a reconnect failed: ${e.message}")
            } finally {
                subscribing.set(false)
            }
        }
    }

    /** keeps the salts of the stored key; called when they change, not on every message */
    private suspend fun storeSalts(dcSession: DcSession, salts: ServerSalts) {
        val changed = synchronized(lock) {
            val current = stored.authKeys[dcSession.dcId]?.let { AuthKey(it).id }
            if (current != dcSession.authKeyId || stored.salts[dcSession.dcId] == salts) return@synchronized false
            stored = stored.copy(salts = stored.salts + (dcSession.dcId to salts))
            true
        }
        if (changed) persist()
    }

    /**
     * stores the bound temporary key of [dcSession] for the next session of its address kind, after a restart too; with
     * [saveWithinMillis] the save is left out when the storage's turn does not come by then
     */
    private suspend fun keepTemporaryKey(dcSession: DcSession, key: BoundTemporaryKey, saveWithinMillis: Long? = null) {
        val entry = StoredTemporaryKey(dcSession.authKeyId, key.key.toByteArray(), key.expiresAtMillis, key.renewAtMillis, key.bindExpiresAt, ServerSalts(key.salt, key.futureSalts))
        val changed = synchronized(lock) {
            // a permanent key dropped meanwhile (logout, reset) takes its temporary keys along; without a login none are kept
            val current = stored.authKeys[dcSession.dcId]?.let { AuthKey(it).id }
            if (!config.perfectForwardSecrecy || stored.userId == null || current != dcSession.authKeyId || stored.temporaryKeys[key.handshakeDcId] == entry) return@synchronized false
            // a key telegram refused with AUTH_KEY_DUPLICATED, kept by a session that closed after the refusal
            if (key.key.id in refusedTemporaryKeys) return@synchronized false
            stored = stored.copy(temporaryKeys = stored.temporaryKeys + (key.handshakeDcId to entry))
            true
        }
        if (!changed) return
        scheduleExpirySave()
        if (saveWithinMillis == null) {
            persist()
        } else if (!persistWithin(saveWithinMillis)) {
            log("the temporary key of dc ${dcSession.dcId} goes unsaved: another save holds the storage up")
        }
    }

    /** forgets the stored temporary key [keyId] of [handshakeDcId] that the server lost; a newer one stays */
    private suspend fun dropTemporaryKey(handshakeDcId: Int, keyId: Long) {
        val dropped = synchronized(lock) {
            if (stored.temporaryKeys[handshakeDcId]?.let { AuthKey(it.key).id } != keyId) return@synchronized false
            stored = stored.copy(temporaryKeys = stored.temporaryKeys - handshakeDcId)
            true
        }
        if (dropped) persist()
    }

    /** drops the key [rejectedKeyId] of [dcId] (null: whatever key is stored); a key replaced meanwhile stays */
    private suspend fun resetKey(dcId: Int, rejectedKeyId: Long?) {
        val removed = synchronized(lock) {
            val storedId = stored.authKeys[dcId]?.let { AuthKey(it).id }
            if (storedId == null || (rejectedKeyId != null && storedId != rejectedKeyId)) {
                null
            } else {
                stored = stored.copy(
                    authKeys = stored.authKeys - dcId,
                    salts = stored.salts - dcId,
                    authKeyCreatedAt = stored.authKeyCreatedAt - dcId,
                    authorizedDcs = stored.authorizedDcs - dcId,
                    userId = if (dcId == stored.homeDcId) null else stored.userId,
                    temporaryKeys = stored.temporaryKeys.filterValues { it.permanentKeyId != storedId },
                )
                sessions.keys.filter { it.first == dcId && sessions[it]?.authKeyId == storedId }.mapNotNull { sessions.remove(it) }
            }
        }
        if (removed == null) {
            // already replaced: only the sessions of the rejected key go
            if (rejectedKeyId != null) dropSessions(dcId, rejectedKeyId)
            return
        }
        removed.forEach { it.close() }
        log("auth key of dc $dcId rejected, creating a new one")
        persist()
        eventFlow.tryEmit(ClientEvent.AuthKeyReset(dcId))
    }

    /** removes [dcSession] from the open sessions if it is still there, and closes it */
    private suspend fun forget(dcSession: DcSession) {
        val removed = synchronized(lock) { sessions.remove(dcSession.dcId to dcSession.kind, dcSession) }
        if (removed) dcSession.close()
    }

    /**
     * closes download and upload sessions without a call for [ClientConfig.fileSessionIdleMillis];
     * the next file call opens a new one. main sessions stay
     */
    private suspend fun closeIdleFileSessions() {
        val idle = config.fileSessionIdleMillis
        while (true) {
            delay(maxOf(idle / 4, MIN_IDLE_CHECK_MILLIS))
            val now = System.currentTimeMillis()
            val closed = synchronized(lock) {
                val keys = sessions.filterValues { it.kind != Kind.Main && it.calls.get() == 0 && now - it.idleSince >= idle }.keys
                keys.mapNotNull { sessions.remove(it) }
            }
            closed.forEach {
                log("closing the idle ${it.kind.name.lowercase()} session of dc ${it.dcId}")
                it.close()
            }
        }
    }

    private suspend fun dropSessions(dcId: Int, authKeyId: Long) {
        val removed = synchronized(lock) {
            val keys = sessions.keys.filter { it.first == dcId && sessions[it]?.authKeyId == authKeyId }
            keys.mapNotNull { sessions.remove(it) }
        }
        removed.forEach { it.close() }
    }

    /**
     * reconnects every open session at once instead of waiting out the reconnect backoff or a
     * ping timeout, e.g. when the network changed; unanswered calls are sent again
     */
    public fun reconnectNow() {
        scope.launch { synchronized(lock) { sessions.values.toList() }.forEach { it.session.reconnectNow() } }
    }

    /**
     * checks every open connection now with a ping, e.g. when the app comes back to the foreground:
     * one that died meanwhile without being closed is replaced after the answer timeout (at least
     * [SessionConfig.answerTimeoutMillis][cn.ellerotta.ktproto.session.SessionConfig.answerTimeoutMillis])
     * instead of the ping interval and its grace
     */
    public fun checkConnection() {
        scope.launch { synchronized(lock) { sessions.values.toList() }.forEach { it.session.checkConnection() } }
    }

    /**
     * the network may be back (the default network has internet again, also behind a vpn whose
     * network stays the same): sessions waiting out the reconnect backoff try at once, open
     * connections are left alone, so it is cheap to call on every network callback
     */
    public fun retryNow() {
        scope.launch { synchronized(lock) { sessions.values.toList() }.forEach { it.session.retryNow() } }
    }

    /**
     * closes every connection but keeps the client: the stored session, keys, salts, the bound
     * temporary keys and dc addresses stay, and calls made meanwhile (including the ones the closing
     * interrupted) wait until [connect] opens the home connection again. the new session there is a
     * gap, so a started [UpdatesManager] catches up with `updates.getDifference` (https://core.telegram.org/api/updates)
     */
    public suspend fun disconnect() {
        if (stateFlow.value == ClientState.Closed) return
        offline.value = true
        val all = synchronized(lock) { sessions.values.toList().also { sessions.clear() } }
        homeJob?.cancel()
        homeJob = null
        homeFollowed?.session?.onUnhandled = null
        homeFollowed = null
        configTimer?.cancel()
        configTimer = null
        all.forEach { it.close() }
        extensions.values.forEach { it.close() }
        extensions.clear()
        moveTo(ClientState.Disconnected)
        log("disconnected")
    }

    /** closes every session; the client cannot be used afterwards. waits for no connection or call, nor long for a save under way */
    public suspend fun close() {
        stateFlow.value = ClientState.Closed
        // calls waiting for a connect() after disconnect() fail now
        offline.value = false
        val all = synchronized(lock) { sessions.values.toList().also { sessions.clear() } }
        all.forEach { it.close() }
        extensions.values.forEach { it.close() }
        extensions.clear()
        // what the storage refused so far gets one more try
        if (unsaved) persistWithin(CLOSE_SAVE_WAIT_MILLIS)
        scope.cancel()
    }

    private companion object {
        const val MAX_MIGRATIONS = 5
        const val CLIENT_CLOSED = "the client was closed"
        const val KEY_EXCHANGE_ATTEMPTS = 4
        const val CONFIG_RETRY_SECONDS = 60L
        const val MIN_CONFIG_WAIT_MILLIS = 1_000L
        const val MIN_IDLE_CHECK_MILLIS = 100L

        // how far a kept temporary key may expire beyond its lifetime from now: clock steps of a phone
        const val KEY_CLOCK_MARGIN_MILLIS = 60_000L

        // how long a closing session gets to close its connection before another goes on without it
        const val CLOSE_WAIT_MILLIS = 2_000L

        // how long a closing session waits for the storage's turn to keep its temporary key
        const val CLOSE_SAVE_WAIT_MILLIS = 2_000L

        // how long after a save the storage refused the next one goes
        const val MIN_SAVE_RETRY_MILLIS = 1_000L
        const val MAX_SAVE_RETRY_MILLIS = 60_000L

        /** 401 errors that mean the authorization is gone, see https://core.telegram.org/api/errors#401-unauthorized */
        val LOGOUT_ERRORS = setOf(
            "AUTH_KEY_UNREGISTERED", "AUTH_KEY_INVALID", "SESSION_REVOKED", "SESSION_EXPIRED",
            "USER_DEACTIVATED", "USER_DEACTIVATED_BAN",
        )
    }
}

/** `406`: telegram saw a login over two connections at once (https://core.telegram.org/api/errors#406-not-acceptable) */
internal const val AUTH_KEY_DUPLICATED = "AUTH_KEY_DUPLICATED"

/** an auth key id as the protocol log shows ids */
private fun hexId(id: Long): String = id.toULong().toString(16)

// how long a config is valid by the server's own `date` and `expires`, so a device clock that differs from the
// server's neither fetches it again every second nor keeps it for days; a second at least, and a day at most, so a
// server's `expires` far ahead cannot keep its dc list and limits for good
internal fun Config.lifetimeSeconds(): Long =
    ((expires.toLong() and 0xFFFFFFFFL) - (date.toLong() and 0xFFFFFFFFL)).coerceIn(MIN_CONFIG_LIFETIME_SECONDS, MAX_CONFIG_LIFETIME_SECONDS)

private const val MIN_CONFIG_LIFETIME_SECONDS = 1L
private const val MAX_CONFIG_LIFETIME_SECONDS = 86_400L

/** the longest a file session waits for a main session that gets no answer before it dials all the same: 15 s */
internal const val MAIN_SESSION_WAIT_MILLIS: Long = 15_000L
