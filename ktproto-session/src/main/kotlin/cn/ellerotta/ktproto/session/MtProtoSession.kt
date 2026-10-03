package cn.ellerotta.ktproto.session

import cn.ellerotta.ktproto.InternalKtprotoApi
import cn.ellerotta.ktproto.crypto.AuthKey
import cn.ellerotta.ktproto.crypto.RandomSource
import cn.ellerotta.ktproto.mtproto.functions.GetFutureSalts
import cn.ellerotta.ktproto.mtproto.functions.PingDelayDisconnect
import cn.ellerotta.ktproto.mtproto.types.BadMsgNotification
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
import cn.ellerotta.ktproto.tl.toByteArray
import cn.ellerotta.ktproto.tl.unwrapGzipPacked
import cn.ellerotta.ktproto.transport.MtProtoTransport
import cn.ellerotta.ktproto.transport.TransportPacket
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** tunables of an [MtProtoSession] */
public data class SessionConfig(
    val pingIntervalMillis: Long = 60_000,
    val pingDisconnectDelaySeconds: Int = 75,
    val resendAfterMillis: Long = 20_000,
    val ackDelayMillis: Long = 1_000,
    val reconnectDelayMillis: Long = 1_000,
    val maxReconnectDelayMillis: Long = 30_000,
    val fetchFutureSalts: Boolean = true,
    val maxContainerMessages: Int = 100,
    /** log whole requests with their fields; off by default because they hold codes, hashes and tokens */
    val logRequestBodies: Boolean = false,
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
    /** the server created a new session; updates may have been lost (`new_session_created`) */
    public data class NewSession(val firstMessageId: Long) : SessionEvent

    /** the server does not know the auth key any more (transport error -404) */
    public data object AuthKeyInvalid : SessionEvent

    /** the salts of the auth key changed; stored with the key so a restored session skips `bad_server_salt` */
    public data class SaltsChanged(val salts: ServerSalts) : SessionEvent
}

/**
 * the salt in use and the future salts with their validity (unix seconds) from `get_future_salts`
 * see https://core.telegram.org/mtproto/service_messages#request-for-several-future-salts
 */
public data class ServerSalts(val current: Long, val future: List<FutureSalt> = emptyList())

/** an encrypted MTProto 2.0 session, see https://core.telegram.org/mtproto/description */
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
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val events = Channel<Event>(Channel.UNLIMITED)

    private val stateFlow = MutableStateFlow(SessionState.Connecting)

    /** current connection state */
    public val state: StateFlow<SessionState> = stateFlow.asStateFlow()

    private val unhandledFlow = MutableSharedFlow<ByteArray>(extraBufferCapacity = 1024, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /** serialized objects pushed by the server that are not service messages, such as `Updates` */
    public val unhandled: SharedFlow<ByteArray> = unhandledFlow.asSharedFlow()

    private val eventFlow = MutableSharedFlow<SessionEvent>(extraBufferCapacity = 64)

    /** notable session events */
    public val sessionEvents: SharedFlow<SessionEvent> = eventFlow.asSharedFlow()


    private var sessionId: Long = random.nextLong()
    private val seqNo = SeqNoGenerator()

    @Volatile
    private var serverSalt: Long = initialSalt
    private var futureSalts: List<FutureSalt> = initialFutureSalts.sortedBy { it.validSince.toLong() and 0xFFFFFFFFL }
    private var transport: MtProtoTransport? = null
    private var connectionId = 0
    private val outbox = ArrayDeque<Pending>()
    private val resendSameId = ArrayDeque<Pending>()
    private val sent = HashMap<Long, Pending>()
    private val containers = LinkedHashMap<Long, List<Long>>()
    private val pendingAcks = ArrayList<Long>()
    private var firstAckPendingAt = 0L
    private val received = RecentIds(capacity = 1000)
    private var lastPingAt = 0L
    private var lastReceivedAt = 0L
    private var closed = false
    private var fetchedSalts = false

    /** the salt currently used for outgoing messages */
    public val currentSalt: Long get() = serverSalt

    private class Pending(
        val body: ByteArray,
        val description: String,
        val decode: (TlReader) -> Any?,
        val deferred: CompletableDeferred<Any?>,
        val contentRelated: Boolean = true,
    ) {
        var messageId = 0L
        var seqNo = 0
        var sentAt = 0L
        var acked = false
    }

    private sealed interface Event {
        class Send(val pending: Pending) : Event
        class Cancel(val pending: Pending) : Event
        class Incoming(val payload: ByteArray, val connection: Int) : Event
        class Connected(val transport: MtProtoTransport, val connection: Int) : Event
        class Disconnected(val connection: Int, val cause: Throwable) : Event
        class Fatal(val cause: MtProtoException) : Event
        data object Tick : Event
        data object Close : Event
    }

    private var actorJob: Job? = null

    /** starts the connection loop and the actor */
    public fun start() {
        check(actorJob == null) { "already started" }
        actorJob = scope.launch { runActor() }
        scope.launch { runConnectionLoop() }
        scope.launch {
            while (isActive) {
                delay(TICK_MILLIS)
                events.trySend(Event.Tick)
            }
        }
    }

    /** sends [function] and suspends until its result arrives */
    public suspend fun <R> invoke(function: TlFunction<R>): R {
        val deferred = CompletableDeferred<Any?>()
        val description = when {
            logger == null -> ""
            config.logRequestBodies -> function.toString().take(MAX_LOG)
            else -> requestName(function.toString())
        }
        val pending = Pending(function.toByteArray(), description, { function.decodeResult(it) }, deferred)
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
        wake.trySend(Unit)
        loopTransport?.let {
            log("reconnecting now")
            it.close()
        }
    }


    private suspend fun runConnectionLoop() {
        var backoff = config.reconnectDelayMillis
        while (scope.isActive) {
            stateFlow.value = SessionState.Connecting
            val id = ++connectionIdCounter
            val t = try {
                connect()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log("connect failed: ${e.message}")
                stateFlow.value = SessionState.Disconnected
                backoff = pause(backoff)
                continue
            }
            if (wake.tryReceive().isSuccess) {
                // reconnectNow during connect: this connection may use the network that went away
                t.close()
                backoff = config.reconnectDelayMillis
                continue
            }
            loopTransport = t
            events.send(Event.Connected(t, id))
            try {
                while (true) {
                    when (val packet = t.receive()) {
                        is TransportPacket.Payload -> {
                            backoff = config.reconnectDelayMillis
                            events.send(Event.Incoming(packet.bytes, id))
                        }
                        is TransportPacket.QuickAck -> Unit
                        is TransportPacket.Error -> throw TransportErrorException(-packet.code)
                    }
                }
            } catch (e: CancellationException) {
                t.close()
                throw e
            } catch (e: TransportErrorException) {
                t.close()
                if (e.code == 404) {
                    events.send(Event.Fatal(e))
                    return
                }
                events.send(Event.Disconnected(id, e))
            } catch (e: Exception) {
                t.close()
                events.send(Event.Disconnected(id, e))
            }
            loopTransport = null
            backoff = pause(backoff)
        }
    }

    /** waits [backoff] or until [reconnectNow]; returns the next backoff */
    private suspend fun pause(backoff: Long): Long {
        if (withTimeoutOrNull(backoff) { wake.receive() } != null) return config.reconnectDelayMillis
        return minOf(backoff * 2, config.maxReconnectDelayMillis)
    }

    @Volatile
    private var connectionIdCounter = 0

    private val wake = Channel<Unit>(Channel.CONFLATED)

    @Volatile
    private var loopTransport: MtProtoTransport? = null


    private suspend fun runActor() {
        for (event in events) {
            handle(event)
            // drain whatever else is ready, then send everything queued in one container
            while (true) {
                val next = events.tryReceive().getOrNull() ?: break
                handle(next)
            }
            if (closed) break
            flush(forceAcks = false)
        }
    }

    private suspend fun handle(event: Event) {
        if (closed) {
            if (event is Event.Send) event.pending.deferred.completeExceptionally(SessionClosedException())
            return
        }
        when (event) {
            is Event.Send -> outbox += event.pending
            is Event.Cancel -> {
                sent.remove(event.pending.messageId)
                outbox.remove(event.pending)
                resendSameId.remove(event.pending)
            }
            is Event.Connected -> onConnected(event)
            is Event.Disconnected -> if (event.connection == connectionId) {
                log("disconnected: ${event.cause.message}")
                transport = null
                stateFlow.value = SessionState.Disconnected
            }
            is Event.Incoming -> if (event.connection == connectionId) onPayload(event.payload)
            is Event.Fatal -> {
                log("fatal: ${event.cause.message}")
                eventFlow.tryEmit(SessionEvent.AuthKeyInvalid)
                shutdown(event.cause)
            }
            Event.Tick -> onTick()
            Event.Close -> shutdown(SessionClosedException())
        }
    }

    private fun onConnected(event: Event.Connected) {
        transport?.close()
        transport = event.transport
        connectionId = event.connection
        lastReceivedAt = clock.nowMillis()
        lastPingAt = clock.nowMillis()
        stateFlow.value = SessionState.Connected
        log("connected (session ${sessionId.toULong().toString(16)})")
        // everything sent on the previous connection may be lost: send it again
        val unanswered = sent.values.sortedBy { it.messageId }
        sent.clear()
        unanswered.forEach { requeue(it, sameId = isFresh(it.messageId)) }
        if (config.fetchFutureSalts && !fetchedSalts) {
            fetchedSalts = true
            val request = GetFutureSalts(num = 32)
            outbox.addFirst(
                Pending(request.toByteArray(), "get_future_salts", { r -> FutureSalts.decode(r).also { storeSalts(it) } }, CompletableDeferred()),
            )
        }
    }

    private fun shutdown(cause: MtProtoException) {
        closed = true
        stateFlow.value = SessionState.Closed
        val all = sent.values + outbox + resendSameId
        all.forEach { it.deferred.completeExceptionally(cause) }
        sent.clear()
        outbox.clear()
        resendSameId.clear()
        transport?.close()
        transport = null
        events.close()
        scope.cancel()
    }

    private fun onTick() {
        val now = clock.nowMillis()
        val t = transport ?: return
        if (now - lastPingAt >= config.pingIntervalMillis) {
            lastPingAt = now
            val ping = PingDelayDisconnect(pingId = random.nextLong(), disconnectDelay = config.pingDisconnectDelaySeconds)
            outbox += Pending(ping.toByteArray(), "ping_delay_disconnect", { Pong.decode(it) }, CompletableDeferred())
        }
        if (now - lastReceivedAt > config.pingIntervalMillis + DEAD_CONNECTION_GRACE_MILLIS) {
            log("no data for ${now - lastReceivedAt} ms, reconnecting")
            lastReceivedAt = now
            t.close()
            return
        }
        for (pending in sent.values.toList()) {
            if (!pending.acked && now - pending.sentAt > config.resendAfterMillis) {
                log("re-sending ${pending.description.ifEmpty { "message" }} ${pending.messageId}")
                sent.remove(pending.messageId)
                requeue(pending, sameId = isFresh(pending.messageId))
            }
        }
    }

    /** msg_ids older than about 250 s may be rejected (error 16/20); use a new id then */
    private fun isFresh(messageId: Long): Boolean =
        messageIds.serverTimeSeconds() - (messageId ushr 32) < FRESH_SECONDS

    private fun requeue(pending: Pending, sameId: Boolean) {
        if (sameId && pending.messageId != 0L) resendSameId += pending else {
            pending.messageId = 0L
            outbox.addFirst(pending)
        }
    }


    private class Outgoing(val messageId: Long, val seqNo: Int, val body: ByteArray)

    private suspend fun flush(forceAcks: Boolean) {
        val t = transport ?: return
        val now = clock.nowMillis()
        while (outbox.isNotEmpty() || resendSameId.isNotEmpty() || pendingAcks.isNotEmpty()) {
            val hasPayload = outbox.isNotEmpty() || resendSameId.isNotEmpty()
            val acksDue = forceAcks || pendingAcks.size >= ACK_THRESHOLD ||
                (pendingAcks.isNotEmpty() && now - firstAckPendingAt >= config.ackDelayMillis)
            if (!hasPayload && !acksDue) return
            val batch = ArrayList<Outgoing>()
            var size = 0
            if (pendingAcks.isNotEmpty()) {
                val ids = pendingAcks.take(MAX_IDS)
                pendingAcks.subList(0, ids.size).clear()
                val ack = MsgsAck(ids).toByteArray()
                batch += Outgoing(messageIds.next(), seqNo.next(contentRelated = false), ack)
                size += ack.size
                logLazy { "-> msgs_ack ${ids.size}" }
            }
            while (resendSameId.isNotEmpty() && batch.size < config.maxContainerMessages && size < MAX_CONTAINER_BYTES) {
                val p = resendSameId.removeFirst()
                batch += Outgoing(p.messageId, p.seqNo, p.body)
                size += p.body.size
                p.sentAt = now
                sent[p.messageId] = p
            }
            while (outbox.isNotEmpty() && batch.size < config.maxContainerMessages &&
                (batch.isEmpty() || size + outbox.first().body.size < MAX_CONTAINER_BYTES)
            ) {
                val p = outbox.removeFirst()
                p.messageId = messageIds.next()
                p.seqNo = seqNo.next(p.contentRelated)
                p.sentAt = now
                p.acked = false
                sent[p.messageId] = p
                batch += Outgoing(p.messageId, p.seqNo, p.body)
                size += p.body.size
                logLazy { "-> ${p.description} (msg ${p.messageId.toULong().toString(16)}, seq ${p.seqNo})" }
            }
            val single = batch.singleOrNull()
            val (messageId, seq, body) = if (single != null) {
                Triple(single.messageId, single.seqNo, single.body)
            } else {
                val w = TlWriter(size + 16 * batch.size + 8)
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
            val payload = EncryptedMessages.encrypt(authKey, pickSalt(), sessionId, messageId, seq, body, random, fromServer = false)
            try {
                t.send(payload)
            } catch (e: Exception) {
                log("send failed: ${e.message}")
                t.close() // the connection loop reconnects and everything unanswered is re-sent
                return
            }
        }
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
        eventFlow.tryEmit(SessionEvent.SaltsChanged(ServerSalts(serverSalt, futureSalts)))
    }


    private fun onPayload(payload: ByteArray) {
        val message = try {
            EncryptedMessages.decrypt(authKey, payload, fromServer = true)
        } catch (e: InvalidMessageException) {
            // security guidelines: discard the message and reconnect
            log("discarding invalid message: ${e.message}")
            transport?.close()
            return
        }
        if (message.sessionId != sessionId) {
            log("ignoring message for another session")
            return
        }
        lastReceivedAt = clock.nowMillis()
        processMessage(message.messageId, message.seqNo, message.body)
    }

    private fun processMessage(messageId: Long, seq: Int, body: ByteArray) {
        if ((messageId and 1L) == 0L) {
            log("ignoring message with even msg_id")
            return
        }
        val contentRelated = (seq and 1) == 1
        if (!received.add(messageId)) {
            // a replayed or re-sent message: acknowledge again, do not process twice
            if (contentRelated) addAck(messageId)
            return
        }
        if (contentRelated) addAck(messageId)
        try {
            processBody(messageId, body)
        } catch (e: TlDecodeException) {
            log("cannot decode message ${messageId.toULong().toString(16)}: ${e.message}")
        }
    }

    private fun addAck(messageId: Long) {
        if (pendingAcks.isEmpty()) firstAckPendingAt = clock.nowMillis()
        pendingAcks += messageId
    }

    private fun processBody(messageId: Long, body: ByteArray) {
        val reader = TlReader(body)
        when (reader.peekInt()) {
            MSG_CONTAINER -> {
                reader.readInt()
                val count = reader.readInt()
                if (count < 0 || count > MAX_CONTAINER_SIZE) throw TlDecodeException("bad container size $count")
                repeat(count) {
                    val innerId = reader.readLong()
                    val innerSeq = reader.readInt()
                    val length = reader.readInt()
                    if (length < 0 || length > reader.remaining) throw TlDecodeException("bad message length in container")
                    processMessage(innerId, innerSeq, reader.readRaw(length))
                }
            }
            RPC_RESULT -> {
                reader.readInt()
                val requestId = reader.readLong()
                onRpcResult(requestId, reader)
            }
            TlConstants.GZIP_PACKED -> {
                val unpacked = reader.unwrapGzipPacked()
                processBody(messageId, unpacked.readRaw(unpacked.remaining))
            }
            Pong.CONSTRUCTOR_ID -> {
                val pong = Pong.decode(reader)
                logLazy { "<- pong ${pong.pingId}" }
                complete(pong.msgId, pong)
            }
            BadServerSalt.CONSTRUCTOR_ID -> onBadServerSalt(BadServerSalt.decode(reader))
            BadMsgNotification.CONSTRUCTOR_ID -> onBadMessage(messageId, BadMsgNotification.decode(reader))
            NewSessionCreated.CONSTRUCTOR_ID -> {
                val info = NewSessionCreated.decode(reader)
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
                eventFlow.tryEmit(SessionEvent.NewSession(info.firstMsgId))
            }
            MsgsAck.CONSTRUCTOR_ID -> {
                val ack = MsgsAck.decode(reader)
                for (id in ack.msgIds) {
                    sent[id]?.acked = true
                    containers[id]?.forEach { inner -> sent[inner]?.acked = true }
                }
            }
            FutureSalts.CONSTRUCTOR_ID -> {
                val salts = FutureSalts.decode(reader)
                storeSalts(salts)
                complete(salts.reqMsgId, salts)
            }
            MsgDetailedInfo.CONSTRUCTOR_ID -> onDetailedInfo(MsgDetailedInfo.decode(reader).answerMsgId)
            MsgNewDetailedInfo.CONSTRUCTOR_ID -> onDetailedInfo(MsgNewDetailedInfo.decode(reader).answerMsgId)
            MsgsStateReq.CONSTRUCTOR_ID -> {
                val request = MsgsStateReq.decode(reader)
                val info = ByteArray(request.msgIds.size) { i -> stateOf(request.msgIds[i]) }
                outbox += Pending(MsgsStateInfo(messageId, info).toByteArray(), "msgs_state_info", { null }, CompletableDeferred(), contentRelated = false)
            }
            MsgResendReq.CONSTRUCTOR_ID -> {
                val request = MsgResendReq.decode(reader)
                for (id in request.msgIds) sent.remove(id)?.let { requeue(it, sameId = isFresh(id)) }
            }
            MsgsAllInfo.CONSTRUCTOR_ID, MsgsStateInfo.CONSTRUCTOR_ID -> Unit
            else -> {
                logLazy { "<- object 0x${reader.peekInt().toUInt().toString(16)} (${body.size} bytes)" }
                unhandledFlow.tryEmit(body)
            }
        }
    }

    private fun onRpcResult(requestId: Long, raw: TlReader) {
        val pending = sent.remove(requestId)
        if (pending == null) {
            log("<- rpc_result for unknown request ${requestId.toULong().toString(16)}")
            return
        }
        if (raw.remaining >= 4 && raw.peekInt() == TlConstants.GZIP_PACKED) logLazy { "<- gzip_packed result (${raw.remaining} bytes)" }
        val reader = try {
            raw.unwrapGzipPacked()
        } catch (e: TlDecodeException) {
            pending.deferred.completeExceptionally(MtProtoException("cannot unpack result", e))
            return
        }
        if (reader.remaining >= 4 && reader.peekInt() == RpcError.CONSTRUCTOR_ID) {
            val error = RpcError.decode(reader)
            log("<- rpc_error ${error.errorCode} ${error.errorMessage} for ${pending.description}")
            pending.deferred.completeExceptionally(RpcException.of(error.errorCode, error.errorMessage))
            return
        }
        try {
            val value = pending.decode(reader)
            logLazy { "<- result ${value.toString().take(MAX_LOG)}" }
            pending.deferred.complete(value)
        } catch (e: TlDecodeException) {
            log("<- undecodable result for ${pending.description}: ${e.message}")
            pending.deferred.completeExceptionally(MtProtoException("cannot decode result: ${e.message}", e))
        }
    }

    private fun complete(requestId: Long, value: Any?) {
        sent.remove(requestId)?.deferred?.complete(value)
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
    }

    private fun onBadMessage(notificationId: Long, notification: BadMsgNotification) {
        val code = notification.errorCode
        log("<- bad_msg_notification $code for ${notification.badMsgId.toULong().toString(16)}")
        val targets = takeTargets(notification.badMsgId)
        when (code) {
            16, 17 -> {
                // msg_id too low / too high: take the time from the server message id and re-send
                messageIds.syncWithServerMessageId(notificationId)
                targets.forEach { requeue(it, sameId = false) }
            }
            20 -> targets.forEach { requeue(it, sameId = false) }
            32, 33 -> {
                // seq_no out of sync: start a fresh session and re-send everything
                sessionId = random.nextLong()
                seqNo.reset()
                received.clear()
                val all = (targets + sent.values).distinct().sortedBy { it.messageId }
                sent.clear()
                all.forEach { requeue(it, sameId = false) }
                log("started new session ${sessionId.toULong().toString(16)}")
            }
            else -> targets.forEach { it.deferred.completeExceptionally(BadMessageException(code)) }
        }
    }

    private fun onDetailedInfo(answerMessageId: Long) {
        if (received.contains(answerMessageId)) {
            addAck(answerMessageId)
        } else {
            outbox += Pending(MsgResendReq(listOf(answerMessageId)).toByteArray(), "msg_resend_req", { null }, CompletableDeferred(), contentRelated = false)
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
        const val RPC_RESULT = 0xf35c6d01.toInt()
        const val MAX_IDS = 8192
        const val ACK_THRESHOLD = 16
        const val MAX_CONTAINER_BYTES = 1 shl 20
        const val MAX_CONTAINER_SIZE = 1024
        const val MAX_TRACKED_CONTAINERS = 1000
        const val TICK_MILLIS = 250L
        const val DEAD_CONNECTION_GRACE_MILLIS = 15_000L
        const val FRESH_SECONDS = 250L
        const val SALT_MARGIN_SECONDS = 60L
        const val MAX_LOG = 300
    }
}

/**
 * the name of a request without its field values, wrappers unwrapped:
 * `InvokeWithLayer > InitConnection > GetConfig`
 */
internal fun requestName(text: String): String {
    val names = mutableListOf<String>()
    var rest = text
    while (true) {
        val name = rest.takeWhile { it.isLetterOrDigit() || it == '_' }
        names += name
        val wrapper = name.startsWith("Invoke") || name == "InitConnection"
        val query = rest.indexOf("query=")
        if (!wrapper || query < 0) break
        rest = rest.substring(query + "query=".length)
    }
    return names.joinToString(" > ")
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
