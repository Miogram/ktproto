package cn.ellerotta.ktproto.session

import cn.ellerotta.ktproto.mtproto.types.ResPQ
import cn.ellerotta.ktproto.testing.AuthKeySample
import cn.ellerotta.ktproto.testing.PipeConnection
import cn.ellerotta.ktproto.testing.ScriptedRandom
import cn.ellerotta.ktproto.tl.TlReader
import cn.ellerotta.ktproto.tl.toByteArray
import cn.ellerotta.ktproto.transport.MtProtoTransport
import cn.ellerotta.ktproto.transport.TransportCodec
import cn.ellerotta.ktproto.transport.TransportPacket
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs

/**
 * runs the client side of the auth key exchange against the server messages published
 * see https://core.telegram.org/mtproto/samples-auth_key
 */
class AuthKeyExchangeGoldenTest {
    @Test
    fun replaysTheOfficialSample() = runBlocking {
        val (clientEnd, serverEnd) = PipeConnection.pair()
        val random = ScriptedRandom(
            listOf(
                AuthKeySample.nonce,
                AuthKeySample.newNonce,
                AuthKeySample.rsaPadding,
                AuthKeySample.b,
                AuthKeySample.clientDhPadding,
            ),
        )
        val clientTransport = MtProtoTransport.wrap(clientEnd, TransportCodec.Intermediate())
        val serverTransport = MtProtoTransport.wrap(serverEnd, TransportCodec.Intermediate())
        coroutineScope {
            val server = async {
                val reqPq = (serverTransport.receive() as TransportPacket.Payload).bytes
                assertContentEquals("F18E7EBE".hexToByteArray() + AuthKeySample.nonce, reqPq.copyOfRange(20, reqPq.size))
                serverTransport.send(AuthKeySample.resPqPayload)

                val reqDh = (serverTransport.receive() as TransportPacket.Payload).bytes
                assertEquals(20 + 320, reqDh.size)
                // nonce, server_nonce, p, q and the fingerprint of the production key
                assertContentEquals(
                    "BEE412D751A1143FC7A3666BE4BE54D6890A02DC63248F6748214EAB8A2F4CC876E11974046A794259000000047012C54300000085FD64DE851D9DD0"
                        .hexToByteArray(),
                    reqDh.copyOfRange(20, 20 + 60),
                )
                serverTransport.send(AuthKeySample.serverDhParamsOkPayload)

                val setParams = (serverTransport.receive() as TransportPacket.Payload).bytes
                // everything except the client message_id must match the sample
                assertContentEquals(
                    AuthKeySample.setClientDhParamsPayload.copyOfRange(16, AuthKeySample.setClientDhParamsPayload.size),
                    setParams.copyOfRange(16, setParams.size),
                )
                serverTransport.send(AuthKeySample.dhGenOkPayload)
            }
            val result = AuthKeyExchange(
                transport = clientTransport,
                serverKeys = TelegramServers.productionKeys(),
                handshakeDcId = 2,
                random = random,
                messageIds = MessageIdGenerator(),
            ).run()
            server.await()
            assertContentEquals(AuthKeySample.authKey, result.authKey.toByteArray())
            assertEquals(5476793676472166620L, result.serverSalt)
            assertEquals(0, random.remaining)
        }
    }

    @Test
    fun unknownServerKeyIsRejected(): Unit = runBlocking {
        val (clientEnd, serverEnd) = PipeConnection.pair()
        val serverTransport = MtProtoTransport.wrap(serverEnd, TransportCodec.Intermediate())
        coroutineScope {
            val server = async {
                serverTransport.receive()
                serverTransport.send(AuthKeySample.resPqPayload)
            }
            val error = runCatching {
                AuthKeyExchange(
                    transport = MtProtoTransport.wrap(clientEnd, TransportCodec.Intermediate()),
                    serverKeys = TelegramServers.testKeys(), // the sample offers only production keys
                    handshakeDcId = 2,
                    random = ScriptedRandom(listOf(AuthKeySample.nonce)),
                    messageIds = MessageIdGenerator(),
                ).run()
            }.exceptionOrNull()
            server.await()
            assertIs<AuthKeyExchangeException>(error)
        }
    }

    @Test
    fun wrongNonceIsRejected() = runBlocking {
        val (clientEnd, serverEnd) = PipeConnection.pair()
        val serverTransport = MtProtoTransport.wrap(serverEnd, TransportCodec.Intermediate())
        coroutineScope {
            val server = async {
                serverTransport.receive()
                serverTransport.send(AuthKeySample.resPqPayload)
            }
            val error = runCatching {
                AuthKeyExchange(
                    transport = MtProtoTransport.wrap(clientEnd, TransportCodec.Intermediate()),
                    serverKeys = TelegramServers.productionKeys(),
                    handshakeDcId = 2,
                    random = ScriptedRandom(listOf(ByteArray(16))), // a nonce different from the sample
                    messageIds = MessageIdGenerator(),
                ).run()
            }.exceptionOrNull()
            server.await()
            assertIs<AuthKeyExchangeException>(error)
            assertEquals("security check failed: nonce mismatch", error.message)
        }
    }

    @Test
    fun aPrimePqFailsTheHandshake() = runBlocking {
        val (clientEnd, serverEnd) = PipeConnection.pair()
        val serverTransport = MtProtoTransport.wrap(serverEnd, TransportCodec.Intermediate())
        val sample = PlainMessage.decode(AuthKeySample.resPqPayload)
        val resPq = ResPQ.decode(TlReader(sample.body))
        // the largest prime below 2^63 has no factors for the proof of work
        val prime = ResPQ(resPq.nonce, resPq.serverNonce, "7FFFFFFFFFFFFFE7".hexToByteArray(), resPq.serverPublicKeyFingerprints)
        coroutineScope {
            val server = async {
                serverTransport.receive()
                serverTransport.send(PlainMessage(sample.messageId, prime.toByteArray()).encode())
            }
            val error = runCatching {
                AuthKeyExchange(
                    transport = MtProtoTransport.wrap(clientEnd, TransportCodec.Intermediate()),
                    serverKeys = TelegramServers.productionKeys(),
                    handshakeDcId = 2,
                    random = ScriptedRandom(listOf(AuthKeySample.nonce)),
                    messageIds = MessageIdGenerator(),
                ).run()
            }.exceptionOrNull()
            server.await()
            assertIs<AuthKeyExchangeException>(error)
            assertEquals("security check failed: pq is prime", error.message)
        }
    }

    @Test
    fun transportErrorIsReported() = runBlocking {
        val (clientEnd, serverEnd) = PipeConnection.pair()
        val serverTransport = MtProtoTransport.wrap(serverEnd, TransportCodec.Intermediate())
        coroutineScope {
            val server = async {
                serverTransport.receive()
                serverTransport.send(byteArrayOf(0x6c, 0xfe.toByte(), 0xff.toByte(), 0xff.toByte())) // -404
            }
            val error = runCatching {
                AuthKeyExchange(
                    transport = MtProtoTransport.wrap(clientEnd, TransportCodec.Intermediate()),
                    serverKeys = TelegramServers.productionKeys(),
                    handshakeDcId = 2,
                    random = ScriptedRandom(emptyList()),
                    messageIds = MessageIdGenerator(),
                ).run()
            }.exceptionOrNull()
            server.await()
            assertIs<TransportErrorException>(error)
            assertEquals(404, error.code)
        }
    }
}
