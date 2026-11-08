package cn.ellerotta.ktproto.client

import cn.ellerotta.ktproto.crypto.SecureRandomSource
import cn.ellerotta.ktproto.crypto.SecurityCheckException
import cn.ellerotta.ktproto.crypto.constantTimeEquals
import cn.ellerotta.ktproto.mtproto.functions.ReqPqMulti
import cn.ellerotta.ktproto.mtproto.types.ResPQ
import cn.ellerotta.ktproto.session.MessageIdGenerator
import cn.ellerotta.ktproto.session.MtProtoException
import cn.ellerotta.ktproto.session.PlainMessage
import cn.ellerotta.ktproto.session.TransportErrorException
import cn.ellerotta.ktproto.tl.TlReader
import cn.ellerotta.ktproto.tl.toByteArray
import cn.ellerotta.ktproto.transport.MtProtoTransport
import cn.ellerotta.ktproto.transport.TcpConnection
import cn.ellerotta.ktproto.transport.TransportPacket
import cn.ellerotta.ktproto.transport.TransportProxy
import kotlinx.coroutines.withTimeout

/**
 * checks [proxy] like telegram's proxy list does: a new connection through it to the home dc and
 * an unencrypted `req_pq_multi` (https://core.telegram.org/mtproto/auth_key), without touching the
 * client's own connections. returns the milliseconds from the connect to the answer; throws when
 * the proxy cannot be reached, does not answer within [timeoutMillis] or answers wrongly
 */
public suspend fun TelegramClient.pingProxy(proxy: TransportProxy, timeoutMillis: Long = PROXY_PING_TIMEOUT_MILLIS): Long {
    val address = candidates(dcs, homeDcId, media = false).firstOrNull() ?: throw MtProtoException("no address known for dc $homeDcId")
    val random = SecureRandomSource()
    return withTimeout(timeoutMillis) {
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
    }
}

private const val PROXY_PING_TIMEOUT_MILLIS = 10_000L
