package cn.ellerotta.ktproto.client

import cn.ellerotta.ktproto.crypto.SecureRandomSource
import cn.ellerotta.ktproto.crypto.SecurityCheckException
import cn.ellerotta.ktproto.crypto.constantTimeEquals
import cn.ellerotta.ktproto.mtproto.functions.ReqPqMulti
import cn.ellerotta.ktproto.mtproto.types.ResPQ
import cn.ellerotta.ktproto.session.MAX_PLAIN_ANSWER_BYTES
import cn.ellerotta.ktproto.session.MessageIdGenerator
import cn.ellerotta.ktproto.session.MtProtoException
import cn.ellerotta.ktproto.session.PlainMessage
import cn.ellerotta.ktproto.session.TransportErrorException
import cn.ellerotta.ktproto.tl.TlReader
import cn.ellerotta.ktproto.tl.toByteArray
import cn.ellerotta.ktproto.transport.MtProtoTransport
import cn.ellerotta.ktproto.transport.TcpConnection
import cn.ellerotta.ktproto.transport.TransportClosedException
import cn.ellerotta.ktproto.transport.TransportPacket
import cn.ellerotta.ktproto.transport.TransportProxy
import kotlinx.coroutines.withTimeoutOrNull

/**
 * checks [proxy] like telegram's proxy list does: a new connection through it to the home dc and
 * an unencrypted `req_pq_multi` (https://core.telegram.org/mtproto/auth_key), without touching the
 * client's own connections. returns the milliseconds from the connect to the answer; throws when
 * the proxy cannot be reached or answers wrongly, and [TransportClosedException] when it does not
 * answer within [timeoutMillis] (a timeout is no cancellation of the caller). a WEB proxy is not
 * checked ([IllegalArgumentException]): a check would start the process's one carrier for it
 */
public suspend fun TelegramClient.pingProxy(proxy: TransportProxy, timeoutMillis: Long = PROXY_PING_TIMEOUT_MILLIS): Long {
    require(proxy !is TransportProxy.Web) { "a web proxy is not checked" }
    val address = candidates(dcs, homeDcId, media = false).firstOrNull() ?: throw MtProtoException("no address known for dc $homeDcId")
    val random = SecureRandomSource()
    return withTimeoutOrNull(timeoutMillis) {
        val started = System.nanoTime()
        val connection = MtProtoTransport.connect(address.host, address.port, transport.copy(proxy = proxy), TcpConnection.factory(), random, address.handshakeDcId)
        try {
            val nonce = random.bytes(16)
            connection.send(PlainMessage(MessageIdGenerator().next(), ReqPqMulti(nonce).toByteArray()).encode())
            while (true) {
                when (val packet = connection.receive()) {
                    is TransportPacket.QuickAck -> continue
                    is TransportPacket.Error -> throw TransportErrorException(-packet.code)
                    is TransportPacket.Payload -> {
                        // unauthenticated, so refused before it is decoded, like the key exchange does
                        if (packet.bytes.size > MAX_PLAIN_ANSWER_BYTES) {
                            throw MtProtoException("answer of ${packet.bytes.size} bytes, more than $MAX_PLAIN_ANSWER_BYTES")
                        }
                        val answer = ResPQ.decode(TlReader(PlainMessage.decode(packet.bytes).body))
                        if (!constantTimeEquals(nonce, answer.nonce)) throw SecurityCheckException("nonce mismatch")
                        break
                    }
                }
            }
        } finally {
            connection.close()
        }
        (System.nanoTime() - started) / 1_000_000
    } ?: throw TransportClosedException("the proxy ${proxy.host}:${proxy.port} did not answer within $timeoutMillis ms")
}

private const val PROXY_PING_TIMEOUT_MILLIS = 10_000L
