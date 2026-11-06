package cn.ellerotta.ktproto.client

import java.io.IOException
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import kotlin.concurrent.thread

/**
 * a tcp proxy in front of [targetPort] that delivers every chunk [oneWayMillis] late in each
 * direction, so a round trip costs twice that like on a real network; [blackhole] makes the open
 * connections drop everything without closing, like a network that went away under them
 */
class LatencyProxy(private val targetPort: Int, private val oneWayMillis: Long) : AutoCloseable {
    private val server = ServerSocket(0, 50, java.net.InetAddress.getLoopbackAddress())
    private val links = CopyOnWriteArrayList<Link>()

    /** the port clients connect to */
    val port: Int get() = server.localPort

    init {
        thread(isDaemon = true, name = "latency-proxy") {
            while (true) {
                val client = try {
                    server.accept()
                } catch (_: IOException) {
                    break
                }
                val upstream = Socket()
                try {
                    upstream.connect(InetSocketAddress("127.0.0.1", targetPort))
                } catch (_: IOException) {
                    client.close()
                    continue
                }
                client.tcpNoDelay = true
                upstream.tcpNoDelay = true
                links += Link(client, upstream).also { it.start() }
            }
        }
    }

    /** the open connections stop delivering anything in both directions, and stay open */
    fun blackhole() {
        links.forEach { it.dead = true }
    }

    override fun close() {
        server.close()
        links.forEach { it.close() }
    }

    private inner class Link(private val client: Socket, private val upstream: Socket) {
        @Volatile var dead = false

        fun start() {
            pipe(client, upstream)
            pipe(upstream, client)
        }

        private fun pipe(from: Socket, to: Socket) {
            val queue = LinkedBlockingQueue<Pair<Long, ByteArray>>()
            thread(isDaemon = true) {
                val buffer = ByteArray(64 * 1024)
                try {
                    while (true) {
                        val read = from.getInputStream().read(buffer)
                        if (read < 0) break
                        if (!dead) queue.put(System.nanoTime() / 1_000_000 + oneWayMillis to buffer.copyOf(read))
                    }
                } catch (_: IOException) {
                }
                queue.put(0L to ByteArray(0))
            }
            thread(isDaemon = true) {
                try {
                    while (true) {
                        val (at, bytes) = queue.take()
                        if (bytes.isEmpty()) break
                        val wait = at - System.nanoTime() / 1_000_000
                        if (wait > 0) Thread.sleep(wait)
                        if (!dead) to.getOutputStream().write(bytes)
                    }
                } catch (_: IOException) {
                }
                if (!dead) close()
            }
        }

        fun close() {
            runCatching { client.close() }
            runCatching { upstream.close() }
        }
    }
}
