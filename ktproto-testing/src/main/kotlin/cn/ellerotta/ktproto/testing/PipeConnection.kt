package cn.ellerotta.ktproto.testing

import cn.ellerotta.ktproto.transport.Connection
import cn.ellerotta.ktproto.transport.TransportClosedException
import kotlinx.coroutines.channels.Channel

/** In-memory duplex pipe: what one end writes, the other end reads. */
public class PipeConnection private constructor(
    private val incoming: Channel<ByteArray>,
    private val outgoing: Channel<ByteArray>,
) : Connection {
    private var buffer = ByteArray(0)

    /** Every chunk written through this end, in order. */
    public val written: MutableList<ByteArray> = java.util.Collections.synchronizedList(mutableListOf())

    override suspend fun write(bytes: ByteArray) {
        written += bytes
        try {
            outgoing.send(bytes)
        } catch (e: Exception) {
            throw TransportClosedException("pipe closed", e)
        }
    }

    override suspend fun readExactly(count: Int): ByteArray {
        while (buffer.size < count) {
            val next = incoming.receiveCatching().getOrNull() ?: throw TransportClosedException("pipe closed")
            buffer += next
        }
        val out = buffer.copyOfRange(0, count)
        buffer = buffer.copyOfRange(count, buffer.size)
        return out
    }

    override fun close() {
        outgoing.close()
        incoming.cancel()
    }

    public companion object {
        /** Creates two connected ends. */
        public fun pair(): Pair<PipeConnection, PipeConnection> {
            val a = Channel<ByteArray>(Channel.UNLIMITED)
            val b = Channel<ByteArray>(Channel.UNLIMITED)
            return PipeConnection(a, b) to PipeConnection(b, a)
        }
    }
}
