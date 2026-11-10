package cn.ellerotta.ktproto.session

import cn.ellerotta.ktproto.crypto.RsaPublicKey
import cn.ellerotta.ktproto.mtproto.types.ResPQ
import cn.ellerotta.ktproto.mtproto.types.ServerDHParamsOk
import cn.ellerotta.ktproto.testing.AuthKeySample
import cn.ellerotta.ktproto.testing.PipeConnection
import cn.ellerotta.ktproto.testing.ScriptedRandom
import cn.ellerotta.ktproto.tl.TlReader
import cn.ellerotta.ktproto.tl.toByteArray
import cn.ellerotta.ktproto.transport.MtProtoTransport
import cn.ellerotta.ktproto.transport.TransportCodec
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** answers of a hostile server or someone on the path during the key exchange (security review 10-11, M2 and L2) */
class AuthKeyExchangeHostileAnswersTest {
    private val sample = PlainMessage.decode(AuthKeySample.resPqPayload)
    private val resPq = ResPQ.decode(TlReader(sample.body))

    private fun plain(body: ByteArray): ByteArray = PlainMessage(sample.messageId, body).encode()

    // runs the client against a server that answers each request with the next of answers, then stays silent
    private fun exchange(answers: List<ByteArray>, keys: List<RsaPublicKey> = TelegramServers.productionKeys()): Throwable? = runBlocking {
        val (clientEnd, serverEnd) = PipeConnection.pair()
        val serverTransport = MtProtoTransport.wrap(serverEnd, TransportCodec.Intermediate())
        coroutineScope {
            val server = async {
                for (answer in answers) {
                    serverTransport.receive()
                    serverTransport.send(answer)
                }
            }
            val error = runCatching {
                AuthKeyExchange(
                    transport = MtProtoTransport.wrap(clientEnd, TransportCodec.Intermediate()),
                    serverKeys = keys,
                    handshakeDcId = 2,
                    random = ScriptedRandom(listOf(AuthKeySample.nonce, AuthKeySample.newNonce, AuthKeySample.rsaPadding)),
                    messageIds = MessageIdGenerator(),
                    stepTimeoutMillis = 2_000,
                ).run()
            }.exceptionOrNull()
            server.await()
            error
        }
    }

    @Test
    fun anAnswerOverTheCapIsRefusedBeforeItIsDecoded() {
        // the sample's resPQ with the production key among 600 fingerprints: valid, but 4.9 kib
        val fingerprints = resPq.serverPublicKeyFingerprints + List(600) { Random.nextLong() }
        val long = plain(ResPQ(resPq.nonce, resPq.serverNonce, resPq.pq, fingerprints).toByteArray())
        assertTrue(long.size > 4096)
        val error = exchange(listOf(long))
        assertIs<AuthKeyExchangeException>(error)
        assertEquals("answer of ${long.size} bytes, more than 4096", error.message)
    }

    @Test
    fun theLargestRealAnswerIsUnderTheCap() {
        // server_DH_params_ok of the sample, with a 2048-bit dh_prime and g_a
        assertEquals(652, AuthKeySample.serverDhParamsOkPayload.size)
    }

    @Test
    fun aShortEncryptedAnswerFailsTheExchange() {
        for (size in listOf(16, 48, 64)) {
            val dhParams = plain(ServerDHParamsOk(resPq.nonce, resPq.serverNonce, ByteArray(size)).toByteArray())
            val error = exchange(listOf(AuthKeySample.resPqPayload, dhParams))
            assertIs<AuthKeyExchangeException>(error, "$size bytes")
            assertEquals("bad encrypted_answer length $size", error.message)
        }
    }

    @Test
    fun aBrokenPlainMessageFailsTheExchange() {
        val error = exchange(listOf(ByteArray(12)))
        assertIs<AuthKeyExchangeException>(error)
        assertEquals("malformed answer: plain message too short: 12 bytes", error.message)
    }

    @Test
    fun theErrorNamesHowManyKeysWereOfferedNotWhich() {
        val fingerprints = List(50) { Random.nextLong() }
        val answer = plain(ResPQ(resPq.nonce, resPq.serverNonce, resPq.pq, fingerprints).toByteArray())
        val error = exchange(listOf(answer))
        assertIs<AuthKeyExchangeException>(error)
        assertEquals("no known server key among 50 offered", error.message)
        for (fingerprint in fingerprints) assertFalse(fingerprint.toString() in error.message.orEmpty())
    }
}
