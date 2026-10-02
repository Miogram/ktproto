package cn.ellerotta.ktproto.testing

import cn.ellerotta.ktproto.crypto.RandomSource
import cn.ellerotta.ktproto.session.PlainMessage
import cn.ellerotta.ktproto.tl.TlObject
import cn.ellerotta.ktproto.tl.TlWriter
import cn.ellerotta.ktproto.tl.toByteArray
import cn.ellerotta.ktproto.transport.MtProtoTransport

/** One client connection of the [FakeTelegramServer]. */
internal class ServerConnection(
    private val server: FakeTelegramServer,
    val transport: MtProtoTransport,
    @Suppress("unused") private val random: RandomSource,
) {
    val handshake = HandshakeState()

    @Volatile
    var serverSalt: Long = 0L

    private var lastMessageId = 0L

    /** Server message ids: unixtime * 2^32 + fraction, `% 4 == 1` for answers, `3` otherwise. */
    @Synchronized
    fun nextMessageId(response: Boolean): Long {
        val now = System.currentTimeMillis()
        var id = ((now / 1000) shl 32) or (((now % 1000) shl 32) / 1000 and 0xFFFFFFFCL)
        if (id <= lastMessageId) id = (lastMessageId and 3L.inv()) + 4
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

    suspend fun onEncrypted(payload: ByteArray) {
        server.events += "encrypted message of ${payload.size} bytes (not supported yet)"
        sendTransportError(-404)
    }
}
