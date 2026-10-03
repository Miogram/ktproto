package cn.ellerotta.ktproto.testing

import cn.ellerotta.ktproto.api.functions.InitConnection
import cn.ellerotta.ktproto.api.functions.InvokeWithLayer
import cn.ellerotta.ktproto.api.functions.InvokeWithoutUpdates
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
import cn.ellerotta.ktproto.mtproto.types.MsgsAck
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** switches that make the fake server produce rare protocol situations */
public class SessionBehaviour {
    /** change the salt right after the handshake, so the first message gets `bad_server_salt` */
    @Volatile public var rotateSaltOnce: Boolean = false

    /** answer the first rpc with `bad_msg_notification` 16 (msg_id too low) */
    @Volatile public var badTimeOnce: Boolean = false

    /** answer the first rpc with `bad_msg_notification` 32 (seq_no too low) */
    @Volatile public var badSeqNoOnce: Boolean = false

    /** execute the first rpc but drop the connection instead of answering */
    @Volatile public var dropFirstAnswer: Boolean = false

    /** wrap rpc results in `gzip_packed` */
    @Volatile public var gzipResults: Boolean = false

    /** acknowledge every content-related client message with `msgs_ack` */
    @Volatile public var ackRequests: Boolean = true

    /** send answers together with a `msgs_ack` in one `msg_container` */
    @Volatile public var containerizeAnswers: Boolean = false

    /** extra delay before each rpc answer */
    @Volatile public var answerDelayMillis: Long = 0
}

/** one client connection of the [FakeTelegramServer] */
internal class ServerConnection(
    private val server: FakeTelegramServer,
    val transport: MtProtoTransport,
    private val random: RandomSource,
    val media: Boolean = false,
) {
    val handshake = HandshakeState()

    @Volatile
    var serverSalt: Long = 0L

    private var lastMessageId = 0L
    private var authKey: AuthKey? = null
    private var sessionId: Long? = null
    private var seq = 0
    private val sendLock = Mutex()

    @Synchronized
    fun nextMessageId(response: Boolean): Long {
        val now = System.currentTimeMillis()
        var id = ((now / 1000) shl 32) or (((now % 1000) shl 32) / 1000 and 0xFFFFFFFCL)
        if (id <= (lastMessageId and 3L.inv())) id = (lastMessageId and 3L.inv()) + 4
        id = id or if (response) 1L else 3L
        lastMessageId = id
        return id
    }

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

    suspend fun onEncrypted(payload: ByteArray) {
        val keyId = EncryptedMessages.authKeyIdOf(payload)
        val key = keyId?.let { server.authKeys[it] }
        if (key == null) {
            server.events += "unknown auth key"
            sendTransportError(-404)
            return
        }
        val message = try {
            EncryptedMessages.decrypt(key, payload, fromServer = false)
        } catch (e: InvalidMessageException) {
            server.events += "invalid client message: ${e.message}"
            return
        }
        authKey = key
        if (sessionId != message.sessionId) {
            sessionId = message.sessionId
            seq = 0
            val state = server.sessionState(message.sessionId)
            if (state.salt == null) state.salt = server.initialSalts[key.id] ?: random.nextLong()
            serverSalt = state.salt!!
            if (server.behaviour.rotateSaltOnce && !state.rotated) {
                state.rotated = true
                serverSalt = random.nextLong()
                state.salt = serverSalt
            }
            if (!state.announced) {
                state.announced = true
                server.events += "new_session_created"
                val info = NewSessionCreated(firstMsgId = message.messageId, uniqueId = random.nextLong(), serverSalt = serverSalt)
                sendEncrypted(outgoing(info.toByteArray(), contentRelated = true, response = false))
            }
        }
        if (message.salt != serverSalt) {
            server.events += "bad_server_salt"
            val notification = BadServerSalt(message.messageId, message.seqNo, 48, serverSalt)
            sendEncrypted(outgoing(notification.toByteArray(), contentRelated = false, response = true))
            return
        }
        handleMessage(message.messageId, message.seqNo, message.body)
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
                val salts = List(minOf(request.num, 3)) { i ->
                    FutureSalt(validSince = now - 60 + i * 1800, validUntil = now + (i + 1) * 1800, salt = if (i == 0) serverSalt else random.nextLong())
                }
                server.events += "get_future_salts"
                sendEncrypted(outgoing(FutureSalts(messageId, now, salts).toByteArray(), contentRelated = false, response = true))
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
        val sessionKey = sessionId!!
        val cached = server.answerCache["$sessionKey:$messageId"]
        val result = if (cached != null) {
            server.events += "duplicate request, cached answer"
            cached
        } else {
            val answer = execute(reader)
            val bytes = when (answer) {
                is FakeAnswer.Result -> answer.value.toByteArray()
                is FakeAnswer.Raw -> answer.bytes
                is FakeAnswer.Error -> RpcError(answer.code, answer.message).toByteArray()
            }
            val packed = if (behaviour.gzipResults && answer !is FakeAnswer.Error) gzipPacked(bytes) else bytes
            server.answerCache["$sessionKey:$messageId"] = packed
            packed
        }
        if (behaviour.dropFirstAnswer) {
            behaviour.dropFirstAnswer = false
            server.events += "dropped answer"
            transport.close()
            return
        }
        if (behaviour.answerDelayMillis > 0) delay(behaviour.answerDelayMillis)
        val w = TlWriter(result.size + 12)
        w.writeInt(RPC_RESULT)
        w.writeLong(messageId)
        w.writeRaw(result)
        val answer = outgoing(w.toByteArray(), contentRelated = true, response = true)
        if (behaviour.containerizeAnswers) {
            sendEncrypted(outgoing(MsgsAck(listOf(messageId)).toByteArray(), contentRelated = false, response = true), answer)
        } else {
            if (behaviour.ackRequests && behaviour.answerDelayMillis > 0) {
                sendEncrypted(outgoing(MsgsAck(listOf(messageId)).toByteArray(), contentRelated = false, response = true))
            }
            sendEncrypted(answer)
        }
    }

    private suspend fun execute(reader: TlReader, layer: Int? = null, apiId: Int? = null): FakeAnswer {
        return when (reader.peekInt()) {
            InvokeWithLayer.CONSTRUCTOR_ID -> {
                reader.readInt()
                val newLayer = reader.readInt()
                server.events += "invokeWithLayer $newLayer"
                execute(reader, newLayer, apiId)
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
                execute(reader, layer, id)
            }
            InvokeWithoutUpdates.CONSTRUCTOR_ID -> {
                reader.readInt()
                execute(reader, layer, apiId)
            }
            else -> {
                val constructor = reader.peekInt()
                server.executions.merge(constructor, 1, Int::plus)
                val call = FakeCall(server, layer, apiId)
                call.authKeyId = authKey?.id ?: 0L
                server.rpc.dispatch(call, reader)
            }
        }
    }

    private companion object {
        const val MSG_CONTAINER = 0x73f1f8dc
        const val RPC_RESULT = 0xf35c6d01.toInt()
    }
}

/** per-session state that survives reconnects */
internal class FakeSessionState {
    var salt: Long? = null
    var rotated = false
    var announced = false
}
