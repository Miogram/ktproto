package cn.ellerotta.ktproto.testing

import cn.ellerotta.ktproto.crypto.AesCtr
import cn.ellerotta.ktproto.crypto.sha256
import cn.ellerotta.ktproto.transport.Connection
import cn.ellerotta.ktproto.transport.MtProxySecret
import cn.ellerotta.ktproto.transport.ObfuscatedConnection
import cn.ellerotta.ktproto.transport.TcpConnection
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread
import kotlin.math.abs

/**
 * an mtproxy on loopback in front of [cluster] (https://core.telegram.org/mtproto/mtproto-transports#transport-obfuscation):
 * it takes the obfuscation keyed with [secret] (16 bytes or `dd` and 16), reads the dc a connection names and relays its
 * intermediate or padded intermediate frames to that dc's fake server, its media address for a negative dc id
 */
public class FakeMtProxy(private val cluster: FakeCluster, secret: String) : AutoCloseable {
    private val key = requireNotNull(MtProxySecret.parse(secret)?.takeIf { it.domain == null }) { "a plain or dd secret" }.key
    private val server = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** the port clients connect to */
    public val port: Int get() = server.localPort

    /** the handshake dc id of every connection relayed, in order */
    public val connects: MutableList<Int> = CopyOnWriteArrayList()

    init {
        thread(isDaemon = true, name = "fake-mtproxy") {
            while (true) {
                val client = try {
                    server.accept()
                } catch (_: IOException) {
                    break
                }
                scope.launch { serve(TcpConnection.wrap(client)) }
            }
        }
    }

    private suspend fun serve(raw: Connection) {
        val client = FirstBytes(raw)
        var upstream: Connection? = null
        try {
            val (obfuscated, tag) = ObfuscatedConnection.accept(client, key)
            val init = client.first
            val plain = AesCtr(sha256(init.copyOfRange(8, 40), key), init.copyOfRange(40, 56)).process(init)
            val dc = (plain[60].toInt() and 0xff) or (plain[61].toInt() shl 8)
            val server = cluster.dc(abs(dc) % 10_000)
            val dcConnection = TcpConnection.factory().connect("127.0.0.1", if (dc < 0) server.mediaPort else server.port)
            upstream = dcConnection
            connects += dc
            // the dc sees the protocol tag the client chose, without obfuscation
            dcConnection.write(tag)
            coroutineScope {
                val up = launch { pump(obfuscated, dcConnection, fromServer = false) }
                try {
                    pump(dcConnection, obfuscated, fromServer = true)
                } finally {
                    up.cancel()
                }
            }
        } catch (_: Exception) {
            // a side closed
        } finally {
            raw.close()
            upstream?.close()
        }
    }

    // frames of intermediate and padded intermediate: a little endian length (the high bit a quick ack flag) and its body;
    // from the server a word with the high bit is a quick ack token without a body
    private suspend fun pump(from: Connection, to: Connection, fromServer: Boolean) {
        while (true) {
            val head = from.readExactly(4)
            val word = (head[0].toInt() and 0xff) or ((head[1].toInt() and 0xff) shl 8) or ((head[2].toInt() and 0xff) shl 16) or ((head[3].toInt() and 0xff) shl 24)
            if (fromServer && word < 0) {
                to.write(head)
                continue
            }
            to.write(head + from.readExactly(word and 0x7fffffff))
        }
    }

    override fun close() {
        server.close()
        scope.cancel()
    }

    /** keeps the first 64 bytes read through it: the obfuscation's init, which names the dc */
    private class FirstBytes(private val inner: Connection) : Connection {
        var first = ByteArray(0)
            private set

        override suspend fun write(bytes: ByteArray) = inner.write(bytes)

        override suspend fun readExactly(count: Int): ByteArray = inner.readExactly(count).also { if (first.size < 64) first += it }

        override fun close() = inner.close()
    }
}
