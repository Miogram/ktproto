package cn.ellerotta.ktproto.transport

import cn.ellerotta.ktproto.InternalKtprotoApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.DataInputStream
import java.io.EOFException
import java.io.IOException
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket

/** a bidirectional byte stream (a TCP socket, possibly wrapped by obfuscation) */
@InternalKtprotoApi
public interface Connection {
    /** writes all of [bytes] */
    public suspend fun write(bytes: ByteArray)

    /** reads exactly [count] bytes or throws [TransportClosedException] */
    public suspend fun readExactly(count: Int): ByteArray

    /** closes the stream; pending reads fail with [TransportClosedException] */
    public fun close()
}

/** opens [Connection]s */
@InternalKtprotoApi
public fun interface ConnectionFactory {
    /** connects to [host]:[port] */
    public suspend fun connect(host: String, port: Int): Connection
}

/** thrown when the connection is closed or fails while reading or writing */
public class TransportClosedException(message: String, cause: Throwable? = null) : IOException(message, cause)

/**
 * plain TCP connection over a blocking [Socket], used on [Dispatchers.IO]
 * see https://core.telegram.org/mtproto/transports#tcp
 */
@InternalKtprotoApi
public class TcpConnection private constructor(private val socket: Socket) : Connection {
    private val input = DataInputStream(socket.getInputStream().buffered(64 * 1024))
    private val output: OutputStream = socket.getOutputStream()

    override suspend fun write(bytes: ByteArray) {
        withContext(Dispatchers.IO) {
            try {
                output.write(bytes)
                output.flush()
            } catch (e: IOException) {
                throw TransportClosedException("write failed: ${e.message}", e)
            }
        }
    }

    override suspend fun readExactly(count: Int): ByteArray = withContext(Dispatchers.IO) {
        val buffer = ByteArray(count)
        try {
            input.readFully(buffer)
        } catch (e: EOFException) {
            throw TransportClosedException("connection closed by peer", e)
        } catch (e: IOException) {
            throw TransportClosedException("read failed: ${e.message}", e)
        }
        buffer
    }

    override fun close() {
        try {
            socket.close()
        } catch (_: IOException) {
        }
    }

    public companion object {
        /** [ConnectionFactory] that opens TCP connections with the given timeout */
        public fun factory(connectTimeoutMillis: Int = 10_000): ConnectionFactory = ConnectionFactory { host, port ->
            withContext(Dispatchers.IO) {
                val socket = Socket()
                try {
                    socket.tcpNoDelay = true
                    socket.keepAlive = true
                    socket.connect(InetSocketAddress(host, port), connectTimeoutMillis)
                } catch (e: IOException) {
                    socket.close()
                    throw TransportClosedException("cannot connect to $host:$port: ${e.message}", e)
                }
                TcpConnection(socket)
            }
        }

        /** wraps an already connected [socket] (used by the in-process test server) */
        public fun wrap(socket: Socket): Connection = TcpConnection(socket)
    }
}
