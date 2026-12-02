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
 * connections drop everything without closing, like a network that went away under them, [dropLastOnItsNextWrite] only the
 * newest one from its next write, like a vpn that dropped one flow, [dropLinks] closes them, and
 * [refuse] closes new connections at once, like a vpn that accepts a connect and has no route behind it, [refuseNext] only
 * the next ones, and [blackholeNew] takes new ones and lets nothing through them, like a throttling network.
 * [upBytesPerSecond] caps what all its connections together deliver toward the server, like a slow mobile uplink;
 * with [oneUplink] that goes through one queue, first in first out, like a phone vpn's tunnel, and [upStalled] holds it.
 * [downBytesPerSecond] caps what they deliver toward the client, [downBytes] counts it. [stall] holds everything of every connection, new ones
 * too, and then lets it through in order, like a radio or vpn buffer that releases a burst; [uplinkStall] holds only what
 * goes toward the server while the downlink goes on, like a tester's link (download 4.45 mbit/s, upload 0).
 * [dropAfterUpBytes] ends each connection with a fin once that many bytes went toward the server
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

    /** bytes per second all connections together deliver toward the client; 0 for no cap */
    @Volatile var downBytesPerSecond: Long = 0

    /** a connection is closed once it delivered this many bytes toward the server; 0 for never */
    @Volatile var dropAfterUpBytes: Long = 0

    // System.nanoTime() in ms until which nothing goes in either direction, and until which nothing goes toward the server
    @Volatile private var stalledUntil = 0L
    @Volatile private var uplinkStalledUntil = 0L

    /** holds every byte of every connection, also of the ones opened meanwhile, for [millis], then delivers them in order */
    fun stall(millis: Long) {
        stalledUntil = System.nanoTime() / 1_000_000 + millis
    }

    /** holds every byte toward the server for [millis], then delivers them in order; the downlink goes on */
    fun uplinkStall(millis: Long) {
        uplinkStalledUntil = System.nanoTime() / 1_000_000 + millis
    }

    /** waits out a [stall], and an [uplinkStall] for bytes toward the server */
    private fun awaitFlow(up: Boolean) {
        while (true) {
            val until = if (up) maxOf(stalledUntil, uplinkStalledUntil) else stalledUntil
            val wait = until - System.nanoTime() / 1_000_000
            if (wait <= 0) return
            Thread.sleep(minOf(wait, 50))
        }
    }

    // System.nanoTime() at which the capped downlink is free for the next bytes
    private var downFreeAt = 0L
    private val downLock = Any()

    /** waits until the capped downlink has carried [count] more bytes */
    private fun downlink(count: Int) {
        val rate = downBytesPerSecond
        if (rate <= 0) return
        val done = synchronized(downLock) {
            downFreeAt = maxOf(downFreeAt, System.nanoTime()) + count * 1_000_000_000L / rate
            downFreeAt
        }
        val wait = done - System.nanoTime()
        if (wait > 0) Thread.sleep(wait / 1_000_000, (wait % 1_000_000).toInt())
    }

    private val downSent = AtomicLong()

    /** bytes delivered toward the client so far */
    val downBytes: Long get() = downSent.get()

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

    /**
     * while true when a connection opens, what it sends toward the server goes through one queue with what the other such
     * connections send, first in first out at [upBytesPerSecond]: a phone vpn whose local stack takes every write at once
     * and whose tunnel carries the bytes in the order they were written, so a small call waits behind every part before it
     */
    @Volatile var oneUplink: Boolean = false

    /** while true, the one uplink ([oneUplink]) carries nothing and what is written waits, like a radio stall */
    @Volatile var upStalled: Boolean = false

    private class Chunk(val link: Link?, val at: Long, val bytes: ByteArray)

    private val upQueue = LinkedBlockingQueue<Chunk>()

    // bytes the one uplink may carry now, at most a slice, and when it last counted them
    private var upCredit = 0.0
    private var upCounted = 0L

    /** waits until the one uplink has carried [count] more bytes, at the rate and stall of each moment */
    private fun carry(count: Int) {
        while (true) {
            val now = System.nanoTime()
            val rate = upBytesPerSecond
            if (rate <= 0 && !upStalled) return
            // a stall carries nothing, not even the credit left from before it
            upCredit = if (upStalled) 0.0 else minOf(upCredit + (now - upCounted) * rate / 1e9, UPLINK_SLICE.toDouble())
            upCounted = now
            if (!upStalled && upCredit >= count) {
                upCredit -= count
                return
            }
            Thread.sleep(2)
        }
    }

    init {
        thread(isDaemon = true, name = "latency-proxy-uplink") {
            while (true) {
                val chunk = upQueue.take()
                val link = chunk.link ?: break
                if (chunk.bytes.isEmpty()) {
                    if (!link.dead) link.close()
                    continue
                }
                val wait = chunk.at - System.nanoTime() / 1_000_000
                if (wait > 0) Thread.sleep(wait)
                var sent = 0
                while (sent < chunk.bytes.size) {
                    val n = minOf(UPLINK_SLICE, chunk.bytes.size - sent)
                    awaitFlow(up = true)
                    carry(n)
                    // a closed connection's bytes went through the tunnel all the same
                    if (!link.dead) runCatching { link.upstream.getOutputStream().write(chunk.bytes, sent, n) }
                    upSent.addAndGet(n.toLong())
                    sent += n
                    val limit = dropAfterUpBytes
                    if (limit > 0 && link.upDelivered.addAndGet(n.toLong()) >= limit) link.close()
                }
            }
        }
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

    /**
     * from the next bytes the client writes on the open connection accepted last, it delivers nothing more in either
     * direction and stays open: one flow that a vpn or a nat dropped as a call went out, while the others go on
     */
    fun dropLastOnItsNextWrite() {
        links.lastOrNull { it.open }?.dropOnWrite = true
    }

    /** closes the open connections, as a network path that ended them; new ones are taken as before */
    fun dropLinks() {
        links.forEach { it.close() }
    }

    override fun close() {
        upQueue.put(Chunk(null, 0, ByteArray(0)))
        server.close()
        links.forEach { it.close() }
    }

    private inner class Link(private val client: Socket, val upstream: Socket) {
        @Volatile var dead = false
        @Volatile var dropOnWrite = false
        @Volatile var answered = false
        val upDelivered = AtomicLong()
        val open: Boolean get() = !client.isClosed && !upstream.isClosed

        fun start() {
            pipe(client, upstream)
            pipe(upstream, client)
        }

        private fun pipe(from: Socket, to: Socket) {
            val shared = to === upstream && oneUplink
            val queue = LinkedBlockingQueue<Pair<Long, ByteArray>>()
            thread(isDaemon = true) {
                val buffer = ByteArray(64 * 1024)
                try {
                    while (true) {
                        val read = from.getInputStream().read(buffer)
                        if (read < 0) break
                        val at = System.nanoTime() / 1_000_000 + oneWayMillis
                        if (dropOnWrite && from === client) dead = true
                        if (dead) continue
                        if (shared) upQueue.put(Chunk(this, at, buffer.copyOf(read))) else queue.put(at to buffer.copyOf(read))
                    }
                } catch (_: IOException) {
                }
                if (shared) upQueue.put(Chunk(this, 0, ByteArray(0))) else queue.put(0L to ByteArray(0))
            }
            if (shared) return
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
                                    awaitFlow(up = true)
                                    uplink(n)
                                    to.getOutputStream().write(bytes, sent, n)
                                    upSent.addAndGet(n.toLong())
                                    sent += n
                                    val limit = dropAfterUpBytes
                                    if (limit > 0 && upDelivered.addAndGet(n.toLong()) >= limit) throw IOException("dropped after $limit bytes")
                                }
                            } else {
                                var sent = 0
                                while (sent < bytes.size) {
                                    val n = minOf(UPLINK_SLICE, bytes.size - sent)
                                    awaitFlow(up = false)
                                    downlink(n)
                                    to.getOutputStream().write(bytes, sent, n)
                                    downSent.addAndGet(n.toLong())
                                    sent += n
                                }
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
