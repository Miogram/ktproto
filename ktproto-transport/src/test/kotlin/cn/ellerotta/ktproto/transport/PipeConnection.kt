package cn.ellerotta.ktproto.transport

import kotlinx.coroutines.channels.Channel

/** In-memory duplex pipe for tests: what one end writes, the other end reads. */
class PipeConnection private constructor(
    private val incoming: Channel<ByteArray>,
    private val outgoing: Channel<ByteArray>,
) : Connection {
    private var buffer = ByteArray(0)

    val written = mutableListOf<ByteArray>()

    override suspend fun write(bytes: ByteArray) {
        written += bytes
        outgoing.send(bytes)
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

    companion object {
        fun pair(): Pair<PipeConnection, PipeConnection> {
            val a = Channel<ByteArray>(Channel.UNLIMITED)
            val b = Channel<ByteArray>(Channel.UNLIMITED)
            return PipeConnection(a, b) to PipeConnection(b, a)
        }
    }
}
