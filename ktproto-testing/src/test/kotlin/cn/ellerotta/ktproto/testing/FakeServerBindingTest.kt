package cn.ellerotta.ktproto.testing

import cn.ellerotta.ktproto.api.functions.users.GetUsers
import cn.ellerotta.ktproto.api.LAYER
import cn.ellerotta.ktproto.api.functions.InitConnection
import cn.ellerotta.ktproto.api.functions.InvokeWithLayer
import cn.ellerotta.ktproto.api.functions.auth.BindTempAuthKey
import cn.ellerotta.ktproto.api.types.InputUserSelf
import cn.ellerotta.ktproto.api.types.User
import cn.ellerotta.ktproto.crypto.AuthKey
import cn.ellerotta.ktproto.crypto.SecureRandomSource
import cn.ellerotta.ktproto.mtproto.types.BindAuthKeyInner
import cn.ellerotta.ktproto.mtproto.types.RpcError
import cn.ellerotta.ktproto.session.AuthKeyExchange
import cn.ellerotta.ktproto.session.AuthKeyResult
import cn.ellerotta.ktproto.session.BindingMessages
import cn.ellerotta.ktproto.session.EncryptedMessages
import cn.ellerotta.ktproto.session.MessageIdGenerator
import cn.ellerotta.ktproto.tl.TlFunction
import cn.ellerotta.ktproto.tl.TlReader
import cn.ellerotta.ktproto.tl.TlWriter
import cn.ellerotta.ktproto.tl.toByteArray
import cn.ellerotta.ktproto.transport.MtProtoTransport
import cn.ellerotta.ktproto.transport.TcpConnection
import cn.ellerotta.ktproto.transport.TransportOptions
import cn.ellerotta.ktproto.transport.TransportPacket
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** the fake server checks `auth.bindTempAuthKey` like telegram; raw messages, no session in between */
class FakeServerBindingTest {
    private val random = SecureRandomSource()
    private val ids = MessageIdGenerator()

    private suspend fun connect(server: FakeTelegramServer) =
        MtProtoTransport.connect("127.0.0.1", server.port, TransportOptions(), TcpConnection.factory(), random)

    private suspend fun permanentKey(server: FakeTelegramServer): AuthKey {
        val transport = connect(server)
        try {
            return AuthKeyExchange(transport, listOf(server.publicKey), server.address.handshakeDcId, random, ids).run().authKey
        } finally {
            transport.close()
        }
    }

    /** a connection with a temporary key of [expiresIn] seconds and its own session */
    private inner class Temporary(val transport: MtProtoTransport, val result: AuthKeyResult, val expiresAt: Int) {
        val key: AuthKey get() = result.authKey
        val sessionId = random.nextLong()

        /** sends one request whose body is built from its msg_id; returns the rpc_result body */
        suspend fun call(body: (Long) -> ByteArray): TlReader {
            val messageId = ids.next()
            val payload = EncryptedMessages.encrypt(key, result.serverSalt, sessionId, messageId, 1, body(messageId), random, fromServer = false)
            transport.send(payload)
            while (true) {
                val packet = withTimeout(10_000) { transport.receive() } as TransportPacket.Payload
                val message = EncryptedMessages.decrypt(key, packet.bytes, fromServer = true)
                val reader = TlReader(message.body)
                if (reader.readInt() != RPC_RESULT) continue
                if (reader.readLong() == messageId) return reader
            }
        }

        suspend fun <R> call(function: TlFunction<R>): Any? {
            val reader = call { function.toByteArray() }
            return if (reader.peekInt() == RpcError.CONSTRUCTOR_ID) RpcError.decode(reader).errorMessage else function.decodeResult(reader)
        }

        suspend fun bind(
            permanent: AuthKey,
            nonce: Long = random.nextLong(),
            expiresAt: Int = this.expiresAt,
            change: (BindRequest) -> BindRequest = { it },
        ): Any? {
            val reader = call { messageId ->
                val plan = change(BindRequest(permanent, permanent.id, nonce, expiresAt, messageId, key.id, sessionId))
                val inner = BindAuthKeyInner(plan.nonce, plan.temporaryKeyId, permanent.id, plan.sessionId, plan.innerExpiresAt)
                val encrypted = BindingMessages.encrypt(plan.encryptWith, inner, plan.innerMessageId, random)
                BindTempAuthKey(plan.permAuthKeyId, nonce, expiresAt, plan.tamper(encrypted)).toByteArray()
            }
            return if (reader.peekInt() == RpcError.CONSTRUCTOR_ID) RpcError.decode(reader).errorMessage else reader.readBool()
        }
    }

    /** what the binding message says; tests change one field */
    private data class BindRequest(
        val encryptWith: AuthKey,
        val permAuthKeyId: Long,
        val nonce: Long,
        val innerExpiresAt: Int,
        val innerMessageId: Long,
        val temporaryKeyId: Long,
        val sessionId: Long,
        val tamper: (ByteArray) -> ByteArray = { it },
    )

    private suspend fun temporary(server: FakeTelegramServer, expiresIn: Int = 3600): Temporary {
        val transport = connect(server)
        val started = System.currentTimeMillis()
        val result = AuthKeyExchange(transport, listOf(server.publicKey), server.address.handshakeDcId, random, ids, expiresIn = expiresIn).run()
        return Temporary(transport, result, ((started + ids.timeOffsetMillis) / 1000 + expiresIn).toInt())
    }

    private fun test(block: suspend (FakeTelegramServer) -> Unit) = runBlocking {
        FakeTelegramServer().use { server ->
            server.rpc.on(GetUsers.CONSTRUCTOR_ID) {
                val w = TlWriter()
                w.writeVector(listOf(User(id = authKeyId))) { it.serialize(this) }
                FakeAnswer.Raw(w.toByteArray())
            }
            withTimeout(60_000) { block(server) }
        }
    }

    private suspend fun Temporary.selfId(init: Boolean = false, layer: Boolean = false): Any? {
        val users = GetUsers(listOf(InputUserSelf))
        val function = when {
            init -> InvokeWithLayer(LAYER, InitConnection(1, "test", "test", "1", "en", "", "en", query = users))
            layer -> InvokeWithLayer(LAYER, users)
            else -> users
        }
        return when (val answer = call(function)) {
            is List<*> -> (answer.single() as User).id
            else -> answer
        }
    }

    @Test
    fun boundKeyActsForThePermanentKey() = test { server ->
        val permanent = permanentKey(server)
        val temp = temporary(server)
        assertEquals("AUTH_KEY_PERM_EMPTY", temp.selfId(init = true), "an unbound temporary key may not call api methods")
        assertEquals(true, temp.bind(permanent))
        assertEquals(mapOf(temp.key.id to permanent.id), server.boundKeys())
        assertEquals("CONNECTION_NOT_INITED", temp.selfId(), "initConnection is needed after the binding")
        assertEquals(permanent.id, temp.selfId(init = true), "the call runs as the permanent key")
        assertEquals(permanent.id, temp.selfId())
        // binding again to the same key is fine, to another one is not
        assertEquals(true, temp.bind(permanent))
        assertEquals("TEMP_AUTH_KEY_ALREADY_BOUND", temp.bind(permanentKey(server)))
    }

    @Test
    fun aCallInInvokeWithLayerAloneNeedsTheSessionsInitConnection() = test { server ->
        val permanent = permanentKey(server)
        val temp = temporary(server)
        assertEquals(true, temp.bind(permanent))
        assertEquals("CONNECTION_LAYER_INVALID", temp.selfId(layer = true), "no initConnection in the session yet")
        assertEquals(permanent.id, temp.selfId(init = true))
        assertEquals(permanent.id, temp.selfId(layer = true), "the session has its initConnection")
    }

    @Test
    fun wrongBindingMessagesAreRejected() = test { server ->
        val permanent = permanentKey(server)
        val other = permanentKey(server)
        val temp = temporary(server)
        val wrong = listOf<(BindRequest) -> BindRequest>(
            { it.copy(innerMessageId = it.innerMessageId + 4) },
            { it.copy(nonce = it.nonce + 1) },
            { it.copy(sessionId = it.sessionId + 1) },
            { it.copy(temporaryKeyId = it.temporaryKeyId + 1) },
            { it.copy(innerExpiresAt = it.innerExpiresAt - 1) },
            { it.copy(encryptWith = other) },
            { it.copy(permAuthKeyId = other.id) },
            { it.copy(permAuthKeyId = 12345L) },
            { it.copy(tamper = { bytes -> bytes.copyOf().also { b -> b[30] = (b[30] + 1).toByte() } }) },
            { it.copy(tamper = { bytes -> bytes.copyOf().also { b -> b[10] = (b[10] + 1).toByte() } }) },
        )
        for ((index, change) in wrong.withIndex()) {
            assertEquals("ENCRYPTED_MESSAGE_INVALID", temp.bind(permanent, change = change), "case $index")
        }
        assertTrue(server.boundKeys().isEmpty())
        assertEquals("EXPIRES_AT_INVALID", temp.bind(permanent, expiresAt = (System.currentTimeMillis() / 1000 - 10).toInt()))
        assertEquals("EXPIRES_AT_INVALID", temp.bind(permanent, expiresAt = temp.expiresAt + 3600))
        assertEquals(true, temp.bind(permanent))
    }

    @Test
    fun onlyTemporaryKeysCanBeBound() = test { server ->
        val permanent = permanentKey(server)
        val transport = connect(server)
        val asTemporary = Temporary(transport, AuthKeyResult(permanent, server.salts.getValue(permanent.id), 0), 0)
        assertEquals("TEMP_AUTH_KEY_EMPTY", asTemporary.bind(permanent, expiresAt = (System.currentTimeMillis() / 1000 + 60).toInt()))
    }

    @Test
    fun forgottenTemporaryKeysAreUnknown() = test { server ->
        val permanent = permanentKey(server)
        val temp = temporary(server)
        assertEquals(true, temp.bind(permanent))
        server.forgetTemporaryKeys()
        val messageId = ids.next()
        temp.transport.send(EncryptedMessages.encrypt(temp.key, 0L, temp.sessionId, messageId, 1, GetUsers(listOf(InputUserSelf)).toByteArray(), random, fromServer = false))
        val packet = withTimeout(10_000) { temp.transport.receive() }
        assertEquals(TransportPacket.Error(-404), packet)
        assertTrue(server.authKeys.containsKey(permanent.id), "the permanent key stays")
    }

    private companion object {
        const val RPC_RESULT = 0xf35c6d01.toInt()
    }
}
