package cn.ellerotta.ktproto.testing

import java.io.DataInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/**
 * a socks5 proxy on loopback (https://www.rfc-editor.org/rfc/rfc1928) that relays `CONNECT`s to
 * their targets; with [username] and [password] it asks for them (https://www.rfc-editor.org/rfc/rfc1929)
 * and refuses other ones
 */
public class FakeSocks5Proxy(private val username: String? = null, private val password: String? = null) : AutoCloseable {
    private val server = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
    private val sockets = CopyOnWriteArrayList<Socket>()

    /** the port clients connect to */
    public val port: Int get() = server.localPort

    /** `host:port` of every relayed `CONNECT`, in order */
    public val connects: MutableList<String> = CopyOnWriteArrayList()

    /** how many clients gave a wrong username or password */
    @Volatile
    public var refused: Int = 0
        private set

    /** how long the proxy waits before it connects to a target port, like a vpn whose connects take a while; 0 by default */
    @Volatile
    public var connectDelayMillis: (port: Int) -> Long = { 0L }

    init {
        thread(isDaemon = true, name = "fake-socks5") {
            while (true) {
                val client = try {
                    server.accept()
                } catch (_: IOException) {
                    break
                }
                sockets += client
                thread(isDaemon = true) { serve(client) }
            }
        }
    }

    private fun serve(client: Socket) {
        try {
            val input = DataInputStream(client.getInputStream())
            val output = client.getOutputStream()
            check(input.readUnsignedByte() == 5) { "not socks5" }
            val methods = ByteArray(input.readUnsignedByte()).also { input.readFully(it) }
            val wanted: Byte = if (username != null) 2 else 0
            if (wanted !in methods) {
                output.write(byteArrayOf(5, 0xff.toByte()))
                client.close()
                return
            }
            output.write(byteArrayOf(5, wanted))
            if (username != null) {
                check(input.readUnsignedByte() == 1) { "not the username and password version" }
                val user = String(ByteArray(input.readUnsignedByte()).also { input.readFully(it) })
                val pass = String(ByteArray(input.readUnsignedByte()).also { input.readFully(it) })
                if (user != username || pass != password) {
                    refused++
                    output.write(byteArrayOf(1, 1))
                    client.close()
                    return
                }
                output.write(byteArrayOf(1, 0))
            }
            val head = ByteArray(4).also { input.readFully(it) }
            check(head[0] == 5.toByte() && head[1] == 1.toByte()) { "not a connect" }
            val host = when (head[3].toInt()) {
                1 -> InetAddress.getByAddress(ByteArray(4).also { input.readFully(it) }).hostAddress
                4 -> InetAddress.getByAddress(ByteArray(16).also { input.readFully(it) }).hostAddress
                3 -> String(ByteArray(input.readUnsignedByte()).also { input.readFully(it) })
                else -> error("unknown address type")
            }
            val port = input.readUnsignedShort()
            connectDelayMillis(port).takeIf { it > 0 }?.let { Thread.sleep(it) }
            val upstream = Socket()
            try {
                upstream.connect(InetSocketAddress(host, port), 5_000)
            } catch (_: IOException) {
                output.write(byteArrayOf(5, 5, 0, 1, 0, 0, 0, 0, 0, 0))
                client.close()
                return
            }
            sockets += upstream
            connects += "$host:$port"
            output.write(byteArrayOf(5, 0, 0, 1, 127, 0, 0, 1, 0, 0))
            thread(isDaemon = true) { pipe(upstream.getInputStream(), output, client, upstream) }
            pipe(input, upstream.getOutputStream(), client, upstream)
        } catch (_: Exception) {
            client.close()
        }
    }

    private fun pipe(from: InputStream, to: OutputStream, vararg ends: Socket) {
        val buffer = ByteArray(64 * 1024)
        try {
            while (true) {
                val read = from.read(buffer)
                if (read < 0) break
                to.write(buffer, 0, read)
            }
        } catch (_: IOException) {
        }
        ends.forEach { runCatching { it.close() } }
    }

    override fun close() {
        server.close()
        sockets.forEach { runCatching { it.close() } }
    }
}
