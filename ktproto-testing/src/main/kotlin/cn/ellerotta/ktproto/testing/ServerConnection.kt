package cn.ellerotta.ktproto.testing

import cn.ellerotta.ktproto.api.functions.InitConnection
import cn.ellerotta.ktproto.api.functions.InvokeWithLayer
import cn.ellerotta.ktproto.api.functions.InvokeWithoutUpdates
import cn.ellerotta.ktproto.api.functions.auth.BindTempAuthKey
import cn.ellerotta.ktproto.api.functions.help.GetConfig
import cn.ellerotta.ktproto.api.functions.help.GetNearestDc
import cn.ellerotta.ktproto.api.functions.upload.GetCdnFile
import cn.ellerotta.ktproto.api.functions.upload.GetCdnFileHashes
import cn.ellerotta.ktproto.api.functions.upload.GetFile
import cn.ellerotta.ktproto.api.functions.upload.GetFileHashes
import cn.ellerotta.ktproto.api.functions.upload.GetWebFile
import cn.ellerotta.ktproto.api.functions.upload.ReuploadCdnFile
import cn.ellerotta.ktproto.api.functions.upload.SaveBigFilePart
import cn.ellerotta.ktproto.api.functions.upload.SaveFilePart
import cn.ellerotta.ktproto.api.types.InputClientProxy
import cn.ellerotta.ktproto.api.types.TypeJSONValue
import cn.ellerotta.ktproto.crypto.AuthKey
import cn.ellerotta.ktproto.crypto.RandomSource
import cn.ellerotta.ktproto.mtproto.functions.GetFutureSalts
import cn.ellerotta.ktproto.mtproto.functions.Ping
import cn.ellerotta.ktproto.mtproto.functions.PingDelayDisconnect
import cn.ellerotta.ktproto.mtproto.types.BadMsgNotification
import cn.ellerotta.ktproto.mtproto.types.BadServerSalt
import cn.ellerotta.ktproto.mtproto.types.FutureSalt
import cn.ellerotta.ktproto.mtproto.types.FutureSalts
import cn.ellerotta.ktproto.mtproto.types.MsgResendReq
import cn.ellerotta.ktproto.mtproto.types.MsgsAck
import cn.ellerotta.ktproto.mtproto.types.MsgsStateInfo
import cn.ellerotta.ktproto.mtproto.types.MsgsStateReq
import cn.ellerotta.ktproto.mtproto.types.NewSessionCreated
import cn.ellerotta.ktproto.mtproto.types.Pong
import cn.ellerotta.ktproto.mtproto.types.RpcError
import cn.ellerotta.ktproto.session.EncryptedMessages
import cn.ellerotta.ktproto.session.InvalidMessageException
import cn.ellerotta.ktproto.session.PlainMessage
import cn.ellerotta.ktproto.tl.TlObject
import cn.ellerotta.ktproto.tl.TlReader
import cn.ellerotta.ktproto.tl.TlWriter
import cn.ellerotta.ktproto.tl.gzipPacked
import cn.ellerotta.ktproto.tl.toByteArray
import cn.ellerotta.ktproto.transport.MtProtoTransport
import cn.ellerotta.ktproto.transport.TransportProtocol
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** switches that make the fake server produce rare protocol situations */
public class SessionBehaviour {
    /** change the salt of the key when the next session starts, so its first message gets `bad_server_salt` */
    @Volatile public var rotateSaltOnce: Boolean = false

    /** answer the next valid `auth.bindTempAuthKey` with `ENCRYPTED_MESSAGE_INVALID`, as a dc that has not seen a new permanent key yet */
    @Volatile public var rejectBindOnce: Boolean = false

    /** answer the first rpc with `bad_msg_notification` 16 (msg_id too low) */
    @Volatile public var badTimeOnce: Boolean = false

    /** answer the first rpc with `bad_msg_notification` 32 (seq_no too low) */
    @Volatile public var badSeqNoOnce: Boolean = false

    /**
     * answer the next encrypted message with transport error -404 although the key is known, as
     * telegram does when mtproto fields are incorrect (https://core.telegram.org/mtproto/mtproto-transports#transport-errors)
     */
    @Volatile public var notFoundOnce: Boolean = false

    /** execute the first rpc but drop the connection instead of answering */
    @Volatile public var dropFirstAnswer: Boolean = false

    /** quick-ack the next rpc (with [quickAcks]) and then forget it, as a server that lost it: never run, never answered */
    @Volatile public var forgetNextRpc: Boolean = false

    /** run the next rpc and lose its answer on the way, as on a connection that died: it is kept for a duplicate of the call */
    @Volatile public var loseNextAnswer: Boolean = false

    /**
     * the connection whose next payload carries an rpc of this constructor number (bare, or bare in a container) goes
     * silent: it neither quick-acks, runs nor answers that payload, sends nothing more, pushes included, and reads on
     * without answering, its socket left open, as a flow a vpn dropped as the call went out; 0 for none
     */
    @Volatile public var silenceOnNextRpc: Int = 0

    /** wrap rpc results in `gzip_packed` */
    @Volatile public var gzipResults: Boolean = false

    /** acknowledge every content-related client message with `msgs_ack` */
    @Volatile public var ackRequests: Boolean = true

    /** send answers together with a `msgs_ack` in one `msg_container` */
    @Volatile public var containerizeAnswers: Boolean = false

    /** extra delay before each rpc answer */
    @Volatile public var answerDelayMillis: Long = 0

    /** the most salts `get_future_salts` returns, each valid for 30 minutes after the one before */
    @Volatile public var futureSaltCount: Int = 3

    /**
     * end the authorization of a permanent key whose api calls (file transfers aside) come over a second non-media
     * connection while the first one is still open: every later call of the key gets `406 AUTH_KEY_DUPLICATED`, as
     * telegram does (https://core.telegram.org/api/errors#406-not-acceptable)
     */
    @Volatile public var rejectParallelMainSessions: Boolean = false

    /** answer a client payload sent with the quick ack flag with its token once it decrypted, as telegram does */
    @Volatile public var quickAcks: Boolean = true
}

/** one client connection of the [FakeTelegramServer] */
internal class ServerConnection(
    private val server: FakeTelegramServer,
    val transport: MtProtoTransport,
    private val random: RandomSource,
    val media: Boolean = false,
    // the server port the client dialed
    private val localPort: Int = 0,
) {
    val handshake = HandshakeState()

    /** the salts belong to the auth key, as on telegram, so they survive new sessions */
    private val serverSalt: Long get() = authKey?.let { server.saltOf(it.id) } ?: 0L

    private var authKey: AuthKey? = null
    private var sessionId: Long? = null
    private var seq = 0

    // the payload being handled carries an initConnection, which counts for the session once it is done
    private var initInPayload = false
    private val sendLock = Mutex()

    // telegram's msg_ids are unique within a session, whose connections it numbers together: an answer on one connection
    // and a pong on another took the same msg_id in the same millisecond, and the client dropped the answer as a repeat
    fun nextMessageId(response: Boolean): Long = server.nextMessageId(response)

    suspend fun sendPlain(body: TlObject) {
        transport.send(PlainMessage(nextMessageId(response = true), body.toByteArray()).encode())
    }

    suspend fun sendTransportError(code: Int) {
        val w = TlWriter()
        w.writeInt(code)
        transport.send(w.toByteArray())
    }

    private class Outgoing(val messageId: Long, val seqNo: Int, val body: ByteArray)

    private fun outgoing(body: ByteArray, contentRelated: Boolean, response: Boolean): Outgoing {
        val seqNo = if (contentRelated) seq++ * 2 + 1 else seq * 2
        return Outgoing(nextMessageId(response), seqNo, body)
    }

    private suspend fun sendEncrypted(vararg messages: Outgoing) {
        if (silent) return
        val key = authKey ?: return
        val session = sessionId ?: return
        val (messageId, seqNo, body) = if (messages.size == 1) {
            Triple(messages[0].messageId, messages[0].seqNo, messages[0].body)
        } else {
            val w = TlWriter()
            w.writeInt(MSG_CONTAINER)
            w.writeInt(messages.size)
            for (m in messages) {
                w.writeLong(m.messageId)
                w.writeInt(m.seqNo)
                w.writeInt(m.body.size)
                w.writeRaw(m.body)
            }
            Triple(nextMessageId(response = false), seq * 2, w.toByteArray())
        }
        val payload = EncryptedMessages.encrypt(key, serverSalt, session, messageId, seqNo, body, random, fromServer = true)
        sendLock.withLock { transport.send(payload) }
    }

    /** pushes [update] as a content-related message that is not a response */
    suspend fun push(update: TlObject) {
        if (sessionId == null) return
        sendEncrypted(outgoing(update.toByteArray(), contentRelated = true, response = false))
    }

    /** sends [message] as a message that is not content-related */
    suspend fun pushService(message: TlObject) {
        if (sessionId == null) return
        sendEncrypted(outgoing(message.toByteArray(), contentRelated = false, response = false))
    }

    /** sends [body] as it is, with [messageId] instead of a fresh one when given */
    suspend fun pushRaw(body: ByteArray, messageId: Long?, contentRelated: Boolean) {
        if (sessionId == null) return
        val seqNo = if (contentRelated) seq++ * 2 + 1 else seq * 2
        sendEncrypted(Outgoing(messageId ?: nextMessageId(response = false), seqNo, body))
    }

    // set once the connection ended: an answer computed after it waits for the session's next connection
    @Volatile var closed = false

    // set by [SessionBehaviour.silenceOnNextRpc]: nothing goes out on this connection any more and what comes in is dropped
    @Volatile private var silent = false

    suspend fun onEncrypted(payload: ByteArray, quickAck: Boolean = false) {
        if (silent) return
        if (server.behaviour.notFoundOnce) {
            server.behaviour.notFoundOnce = false
            server.events += "transport error -404 once"
            sendTransportError(-404)
            return
        }
        val keyId = EncryptedMessages.authKeyIdOf(payload)
        val key = keyId?.let { server.liveKey(it) }
        if (key == null) {
            server.events += "unknown auth key"
            sendTransportError(-404)
            return
        }
        val message = try {
            EncryptedMessages.decrypt(key, payload, fromServer = false, transport.protocol == TransportProtocol.PaddedIntermediate)
        } catch (e: InvalidMessageException) {
            server.events += "invalid client message: ${e.message}"
            return
        }
        server.largestMessageBytes.accumulateAndGet(message.body.size) { a, b -> maxOf(a, b) }
        if (goesSilent(message.body)) {
            silent = true
            server.events += "connection gone silent"
            return
        }
        authKey = key
        if (sessionId != message.sessionId) {
            sessionId = message.sessionId
            seq = 0
            val state = server.sessionState(message.sessionId)
            if (server.behaviour.rotateSaltOnce) {
                server.behaviour.rotateSaltOnce = false
                server.salts[key.id] = random.nextLong()
            }
            if (!state.announced) {
                state.announced = true
                server.events += "new_session_created"
                val info = NewSessionCreated(firstMsgId = message.messageId, uniqueId = random.nextLong(), serverSalt = serverSalt)
                sendEncrypted(outgoing(info.toByteArray(), contentRelated = true, response = false))
            }
        }
        server.sessionUses(message.sessionId, this)
        // like telegram, the session's answers that found no connection go out on the one it uses now
        val waiting = server.sessionState(message.sessionId).let { state -> synchronized(state) { state.undelivered.toList().also { state.undelivered.clear() } } }
        for (result in waiting) {
            server.events += "answer delivered on a later connection"
            sendEncrypted(outgoing(result, contentRelated = true, response = true))
        }
        if (message.salt != serverSalt) {
            server.events += "bad_server_salt"
            val notification = BadServerSalt(message.messageId, message.seqNo, 48, serverSalt)
            sendEncrypted(outgoing(notification.toByteArray(), contentRelated = false, response = true))
            return
        }
        // https://core.telegram.org/mtproto/service_messages_about_messages: msg_ids far from the server time are refused
        val skew = (message.messageId ushr 32) - System.currentTimeMillis() / 1000
        if (skew > MAX_FUTURE_SECONDS) return badMessage(message.messageId, message.seqNo, 17)
        if (skew < -MAX_PAST_SECONDS) return badMessage(message.messageId, message.seqNo, 16)
        if (quickAck && server.behaviour.quickAcks) {
            server.quickAcksSent.incrementAndGet()
            sendLock.withLock { transport.sendQuickAck(message.quickAckToken) }
        }
        handleMessage(message.messageId, message.seqNo, message.body)
        if (initInPayload) {
            initInPayload = false
            server.sessionState(message.sessionId).let { state -> synchronized(state) { state.initialized = true } }
        }
    }

    /** whether [body] carries the rpc [SessionBehaviour.silenceOnNextRpc] names, taking it so one connection goes silent */
    private fun goesSilent(body: ByteArray): Boolean {
        val behaviour = server.behaviour
        val id = behaviour.silenceOnNextRpc
        if (id == 0) return false
        val reader = TlReader(body)
        val carries = if (reader.peekInt() != MSG_CONTAINER) {
            reader.peekInt() == id
        } else {
            reader.readInt()
            var found = false
            repeat(reader.readInt()) {
                reader.readLong()
                reader.readInt()
                val inner = reader.readRaw(reader.readInt())
                if (inner.size >= 4 && TlReader(inner).peekInt() == id) found = true
            }
            found
        }
        if (!carries) return false
        return synchronized(behaviour) {
            (behaviour.silenceOnNextRpc == id).also { if (it) behaviour.silenceOnNextRpc = 0 }
        }
    }

    private suspend fun badMessage(messageId: Long, seqNo: Int, code: Int) {
        server.events += "bad_msg_notification $code"
        sendEncrypted(outgoing(BadMsgNotification(messageId, seqNo, code).toByteArray(), contentRelated = false, response = true))
    }

    private suspend fun handleMessage(messageId: Long, seqNo: Int, body: ByteArray) {
        if (messageId % 4 != 0L) return badMessage(messageId, seqNo, 18)
        val reader = TlReader(body)
        val id = reader.peekInt()
        val contentRelated = (seqNo and 1) == 1
        when (id) {
            MSG_CONTAINER -> {
                if (contentRelated) return badMessage(messageId, seqNo, 34)
                reader.readInt()
                repeat(reader.readInt()) {
                    val innerId = reader.readLong()
                    val innerSeq = reader.readInt()
                    val length = reader.readInt()
                    handleMessage(innerId, innerSeq, reader.readRaw(length))
                }
            }
            MsgsAck.CONSTRUCTOR_ID -> {
                if (contentRelated) return badMessage(messageId, seqNo, 34)
                server.receivedAcks += MsgsAck.decode(reader).msgIds
            }
            Ping.CONSTRUCTOR_ID -> {
                val ping = Ping.decode(reader)
                sendEncrypted(outgoing(Pong(messageId, ping.pingId).toByteArray(), contentRelated = false, response = true))
            }
            PingDelayDisconnect.CONSTRUCTOR_ID -> {
                val ping = PingDelayDisconnect.decode(reader)
                server.events += "ping_delay_disconnect"
                sendEncrypted(outgoing(Pong(messageId, ping.pingId).toByteArray(), contentRelated = false, response = true))
            }
            GetFutureSalts.CONSTRUCTOR_ID -> {
                val request = GetFutureSalts.decode(reader)
                val now = (System.currentTimeMillis() / 1000).toInt()
                val salts = List(minOf(request.num, server.behaviour.futureSaltCount)) { i ->
                    FutureSalt(validSince = now - 60 + i * 1800, validUntil = now + (i + 1) * 1800, salt = if (i == 0) serverSalt else random.nextLong())
                }
                server.events += "get_future_salts"
                sendEncrypted(outgoing(FutureSalts(messageId, now, salts).toByteArray(), contentRelated = false, response = true))
            }
            MsgsStateInfo.CONSTRUCTOR_ID -> {
                if (contentRelated) return badMessage(messageId, seqNo, 34)
                server.events += "msgs_state_info"
            }
            MsgsStateReq.CONSTRUCTOR_ID -> {
                if (contentRelated) return badMessage(messageId, seqNo, 34)
                val request = MsgsStateReq.decode(reader)
                server.events += "msgs_state_req"
                val session = sessionId!!
                val state = server.sessionState(session)
                // 4: received, +32 +64: run and answered, 2: not received (https://core.telegram.org/mtproto/service_messages_about_messages)
                val info = synchronized(state) {
                    ByteArray(request.msgIds.size) {
                        val id = request.msgIds[it]
                        (if (server.answerCache.containsKey("$session:$id")) 4 or 32 or 64 else if (id in state.received) 4 else 2).toByte()
                    }
                }
                sendEncrypted(outgoing(MsgsStateInfo(messageId, info).toByteArray(), contentRelated = false, response = true))
            }
            MsgResendReq.CONSTRUCTOR_ID -> {
                if (contentRelated) return badMessage(messageId, seqNo, 34)
                val request = MsgResendReq.decode(reader)
                server.events += "msg_resend_req"
                // the fake keeps no sent messages: it answers that nothing is known about them
                val info = MsgsStateInfo(messageId, ByteArray(request.msgIds.size) { 1 })
                sendEncrypted(outgoing(info.toByteArray(), contentRelated = false, response = true))
            }
            else -> {
                if (!contentRelated) return badMessage(messageId, seqNo, 35)
                onRpc(messageId, seqNo, reader)
            }
        }
    }

    private suspend fun onRpc(messageId: Long, seqNo: Int, reader: TlReader) {
        val behaviour = server.behaviour
        if (behaviour.badTimeOnce) {
            behaviour.badTimeOnce = false
            return badMessage(messageId, seqNo, 16)
        }
        if (behaviour.badSeqNoOnce) {
            behaviour.badSeqNoOnce = false
            return badMessage(messageId, seqNo, 32)
        }
        if (behaviour.forgetNextRpc) {
            behaviour.forgetNextRpc = false
            server.events += "rpc forgotten"
            return
        }
        val sessionKey = sessionId!!
        server.sessionState(sessionKey).let { state -> synchronized(state) { state.received += messageId } }
        val cached = server.answerCache["$sessionKey:$messageId"]
        val result = if (cached != null) {
            server.events += "duplicate request, cached answer"
            cached
        } else {
            val answer = execute(reader, messageId)
            val bytes = when (answer) {
                is FakeAnswer.Result -> answer.value.toByteArray()
                is FakeAnswer.Raw -> answer.bytes
                is FakeAnswer.Error -> RpcError(answer.code, answer.message).toByteArray()
            }
            val packed = if (behaviour.gzipResults && answer !is FakeAnswer.Error) gzipPacked(bytes) else bytes
            server.answerCache["$sessionKey:$messageId"] = packed
            packed
        }
        val w = TlWriter(result.size + 12)
        w.writeInt(RPC_RESULT)
        w.writeLong(messageId)
        w.writeRaw(result)
        if (behaviour.loseNextAnswer) {
            behaviour.loseNextAnswer = false
            server.events += "lost answer"
            return
        }
        if (behaviour.dropFirstAnswer) {
            behaviour.dropFirstAnswer = false
            server.events += "dropped answer"
            undelivered(sessionKey, w.toByteArray())
            transport.close()
            return
        }
        if (behaviour.answerDelayMillis > 0) delay(behaviour.answerDelayMillis)
        // telegram answers the session over the connection it uses now, which need not be the one the call came on
        // (https://core.telegram.org/mtproto/description#session): a client that left this one for another gets it there
        val current = server.connectionOf(sessionKey)
        if (current != null && current !== this) {
            server.events += "answer delivered on another connection of the session"
            return current.deliverAnswer(sessionKey, w.toByteArray())
        }
        if (closed) return undelivered(sessionKey, w.toByteArray())
        val answer = outgoing(w.toByteArray(), contentRelated = true, response = true)
        try {
            if (behaviour.containerizeAnswers) {
                sendEncrypted(outgoing(MsgsAck(listOf(messageId)).toByteArray(), contentRelated = false, response = true), answer)
            } else {
                if (behaviour.ackRequests && behaviour.answerDelayMillis > 0) {
                    sendEncrypted(outgoing(MsgsAck(listOf(messageId)).toByteArray(), contentRelated = false, response = true))
                }
                sendEncrypted(answer)
            }
        } catch (e: java.io.IOException) {
            undelivered(sessionKey, w.toByteArray())
            throw e
        }
    }

    /** sends [result], the answer to a call of [session] that came on another connection; kept for the next one if this one is gone */
    suspend fun deliverAnswer(session: Long, result: ByteArray) {
        try {
            sendEncrypted(outgoing(result, contentRelated = true, response = true))
        } catch (e: java.io.IOException) {
            undelivered(session, result)
        }
    }

    /** the answer [result] of a call in [session] found its connection gone: it goes out on the session's next one */
    private fun undelivered(session: Long, result: ByteArray) {
        val state = server.sessionState(session)
        synchronized(state) { state.undelivered += result }
    }

    private suspend fun execute(reader: TlReader, messageId: Long, layer: Int? = null, apiId: Int? = null, withoutUpdates: Boolean = false): FakeAnswer {
        return when (reader.peekInt()) {
            InvokeWithLayer.CONSTRUCTOR_ID -> {
                reader.readInt()
                val newLayer = reader.readInt()
                server.events += "invokeWithLayer $newLayer"
                // the real dcs answer this to a call in invokeWithLayer alone while the session has no initConnection
                if (reader.peekInt() != InitConnection.CONSTRUCTOR_ID && !initialized()) {
                    server.events += "layer without initConnection"
                    return FakeAnswer.Error(400, "CONNECTION_LAYER_INVALID")
                }
                execute(reader, messageId, newLayer, apiId, withoutUpdates)
            }
            InitConnection.CONSTRUCTOR_ID -> {
                reader.readInt()
                val flags = reader.readInt()
                val id = reader.readInt()
                repeat(6) { reader.readString() }
                if (flags and 1 != 0) InputClientProxy.decode(reader)
                if (flags and 2 != 0) TypeJSONValue.decode(reader)
                server.events += "initConnection $id"
                if (id != server.expectedApiId && server.expectedApiId != null) {
                    return FakeAnswer.Error(400, "API_ID_INVALID")
                }
                server.temporaryKeys[authKey?.id ?: 0L]?.takeIf { it.permanentKeyId != null }?.initialized = true
                initInPayload = true
                execute(reader, messageId, layer, id, withoutUpdates)
            }
            InvokeWithoutUpdates.CONSTRUCTOR_ID -> {
                reader.readInt()
                execute(reader, messageId, layer, apiId, withoutUpdates = true)
            }
            else -> {
                val constructor = reader.peekInt()
                server.executions.merge(constructor, 1, Int::plus)
                val keyId = authKey?.id ?: 0L
                val temporary = server.temporaryKeys[keyId]
                if (constructor == BindTempAuthKey.CONSTRUCTOR_ID) return bind(BindTempAuthKey.decode(reader), messageId, keyId)
                // https://core.telegram.org/api/pfs: an unbound temporary key may only bind, get the config and the nearest dc
                if (temporary != null && temporary.permanentKeyId == null && constructor !in UNBOUND_METHODS) {
                    server.events += "unbound temporary key used"
                    return FakeAnswer.Error(401, "AUTH_KEY_PERM_EMPTY")
                }
                // the real test dcs answer this to an api call on a newly bound key without initConnection
                if (temporary != null && !temporary.initialized && constructor !in UNBOUND_METHODS) {
                    server.events += "connection not initialized"
                    return FakeAnswer.Error(400, "CONNECTION_NOT_INITED")
                }
                if (media && constructor in FILE_METHODS && server.isRetiredMediaPort(localPort)) {
                    server.events += "cluster invalid"
                    return FakeAnswer.Error(400, "MTPROTO_CLUSTER_INVALID")
                }
                val call = FakeCall(server, layer, apiId)
                // authorizations belong to the permanent key a temporary key is bound to
                call.authKeyId = temporary?.permanentKeyId ?: keyId
                call.messageId = messageId
                call.sessionId = sessionId ?: 0L
                // "except for connections needed for downloading / uploading files", https://core.telegram.org/api/updates
                if (constructor !in TRANSFER_METHODS && server.parallelMain(call.authKeyId, this)) return FakeAnswer.Error(406, "AUTH_KEY_DUPLICATED")
                if (!withoutUpdates && constructor !in TRANSFER_METHODS) server.subscribe(call.authKeyId, this)
                server.rpc.dispatch(call, reader)
            }
        }
    }

    // whether the session's initConnection ran in an earlier payload: telegram runs the messages of one in parallel
    private fun initialized(): Boolean = server.sessionState(sessionId ?: return false).let { state -> synchronized(state) { state.initialized } }

    /** `auth.bindTempAuthKey` with the checks of https://core.telegram.org/method/auth.bindTempAuthKey */
    private fun bind(request: BindTempAuthKey, messageId: Long, keyId: Long): FakeAnswer {
        fun reject(message: String, reason: String): FakeAnswer {
            server.events += "bind rejected: $reason"
            return FakeAnswer.Error(400, message)
        }
        val temporary = server.temporaryKeys[keyId] ?: return reject("TEMP_AUTH_KEY_EMPTY", "not a temporary key")
        val permanent = server.authKeys[request.permAuthKeyId]?.takeIf { !server.temporaryKeys.containsKey(request.permAuthKeyId) }
            ?: return reject("ENCRYPTED_MESSAGE_INVALID", "unknown permanent key")
        bindingProblem(permanent, request, messageId, keyId, sessionId!!)?.let { return reject("ENCRYPTED_MESSAGE_INVALID", it) }
        if (server.behaviour.rejectBindOnce) {
            server.behaviour.rejectBindOnce = false
            return reject("ENCRYPTED_MESSAGE_INVALID", "permanent key not replicated yet")
        }
        val now = System.currentTimeMillis() / 1000
        if (request.expiresAt <= now || request.expiresAt > temporary.expiresAt + EXPIRES_AT_TOLERANCE) {
            return reject("EXPIRES_AT_INVALID", "expires_at ${request.expiresAt}, key expires at ${temporary.expiresAt}")
        }
        val previous = temporary.permanentKeyId
        if (previous != null && previous != request.permAuthKeyId) return reject("TEMP_AUTH_KEY_ALREADY_BOUND", "bound to another key")
        temporary.permanentKeyId = request.permAuthKeyId
        server.events += "bound temporary key"
        val w = TlWriter()
        w.writeBool(true)
        return FakeAnswer.Raw(w.toByteArray())
    }

    private companion object {
        const val MSG_CONTAINER = 0x73f1f8dc
        const val RPC_RESULT = 0xf35c6d01.toInt()
        const val EXPIRES_AT_TOLERANCE = 5L
        const val MAX_FUTURE_SECONDS = 30L
        const val MAX_PAST_SECONDS = 300L
        val FILE_METHODS = setOf(GetFile.CONSTRUCTOR_ID, SaveFilePart.CONSTRUCTOR_ID, SaveBigFilePart.CONSTRUCTOR_ID)
        val TRANSFER_METHODS = FILE_METHODS + setOf(
            GetWebFile.CONSTRUCTOR_ID, GetCdnFile.CONSTRUCTOR_ID, ReuploadCdnFile.CONSTRUCTOR_ID,
            GetCdnFileHashes.CONSTRUCTOR_ID, GetFileHashes.CONSTRUCTOR_ID,
        )
        val UNBOUND_METHODS = setOf(BindTempAuthKey.CONSTRUCTOR_ID, GetConfig.CONSTRUCTOR_ID, GetNearestDc.CONSTRUCTOR_ID)
    }
}

/** per-session state that survives reconnects */
internal class FakeSessionState {
    var announced = false

    // an initConnection of the session ran, in a payload before the current one
    var initialized = false

    // rpc_result bodies whose connection ended before they went out
    val undelivered = ArrayList<ByteArray>()

    // the msg_ids of the rpcs it got, for msgs_state_req
    val received = HashSet<Long>()
}
