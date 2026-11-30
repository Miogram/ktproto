package cn.ellerotta.ktproto.client

import java.io.IOException
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread

/**
 * a tcp proxy in front of [targetPort] that delivers every chunk [oneWayMillis] late in each
 * direction, so a round trip costs twice that like on a real network; [blackhole] makes the open
 * connections drop everything without closing, like a network that went away under them, [dropLinks] closes them, and
 * [refuse] closes new connections at once, like a vpn that accepts a connect and has no route behind it, [refuseNext] only
 * the next ones, and [blackholeNew] takes new ones and lets nothing through them, like a throttling network.
 * [upBytesPerSecond] caps what all its connections together deliver toward the server, like a slow mobile uplink
 */
class LatencyProxy(private val targetPort: Int, private val oneWayMillis: Long) : AutoCloseable {
    private val server = ServerSocket(0, 50, java.net.InetAddress.getLoopbackAddress())
    private val links = CopyOnWriteArrayList<Link>()

    /** the port clients connect to */
    val port: Int get() = server.localPort

    /** while true, a new connection is closed as soon as it is accepted */
    @Volatile var refuse: Boolean = false

    /** this many of the next new connections are closed as soon as they are accepted */
    val refuseNext: AtomicInteger = AtomicInteger()

    /** while true, a new connection is taken and delivers nothing in either direction, like [blackhole] from its start */
    @Volatile var blackholeNew: Boolean = false

    /** connections through the proxy open now */
    val openLinks: Int get() = links.count { it.open }

    /** connections open now that have not delivered a byte to the client yet */
    val quietLinks: Int get() = links.count { it.open && !it.answered }

    private val acceptedCount = AtomicInteger()

    /** connections the proxy accepted so far, the refused ones too */
    val accepted: Int get() = acceptedCount.get()

    /** bytes per second all connections together deliver toward the server; 0 for no cap */
    @Volatile var upBytesPerSecond: Long = 0

    private val upSent = AtomicLong()

    /** bytes delivered toward the server so far */
    val upBytes: Long get() = upSent.get()

    // System.nanoTime() at which the capped uplink is free for the next bytes
    private var upFreeAt = 0L

    /** waits until the capped uplink has carried [count] more bytes */
    private fun uplink(count: Int) {
        val rate = upBytesPerSecond
        if (rate <= 0) return
        val done = synchronized(this) {
            upFreeAt = maxOf(upFreeAt, System.nanoTime()) + count * 1_000_000_000L / rate
            upFreeAt
        }
        val wait = done - System.nanoTime()
        if (wait > 0) Thread.sleep(wait / 1_000_000, (wait % 1_000_000).toInt())
    }

    init {
        thread(isDaemon = true, name = "latency-proxy") {
            while (true) {
                val client = try {
                    server.accept()
                } catch (_: IOException) {
                    break
                }
                acceptedCount.incrementAndGet()
                if (refuse || refuseNext.getAndUpdate { maxOf(it - 1, 0) } > 0) {
                    client.close()
                    continue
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
                links += Link(client, upstream).also {
                    it.dead = blackholeNew
                    it.start()
                }
            }
        }
    }

    /** the open connections stop delivering anything in both directions, and stay open */
    fun blackhole() {
        links.forEach { it.dead = true }
    }

    /** closes the open connections, as a network path that ended them; new ones are taken as before */
    fun dropLinks() {
        links.forEach { it.close() }
    }

    override fun close() {
        server.close()
        links.forEach { it.close() }
    }

    private inner class Link(private val client: Socket, private val upstream: Socket) {
        @Volatile var dead = false
        @Volatile var answered = false
        val open: Boolean get() = !client.isClosed && !upstream.isClosed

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
                        if (!dead) {
                            if (to === upstream) {
                                var sent = 0
                                while (sent < bytes.size) {
                                    val n = minOf(UPLINK_SLICE, bytes.size - sent)
                                    uplink(n)
                                    to.getOutputStream().write(bytes, sent, n)
                                    upSent.addAndGet(n.toLong())
                                    sent += n
                                }
                            } else {
                                to.getOutputStream().write(bytes)
                                answered = true
                            }
                        }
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

/** the pieces a capped uplink delivers its bytes in */
private const val UPLINK_SLICE = 4 * 1024
