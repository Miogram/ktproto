package cn.ellerotta.ktproto.client

import cn.ellerotta.ktproto.api.functions.help.GetConfig
import cn.ellerotta.ktproto.session.AuthKeyExchangeException
import cn.ellerotta.ktproto.session.SessionConfig
import cn.ellerotta.ktproto.testing.FakeCluster
import cn.ellerotta.ktproto.testing.FakeServerKey
import cn.ellerotta.ktproto.testing.FakeSocks5Proxy
import cn.ellerotta.ktproto.transport.TransportClosedException
import cn.ellerotta.ktproto.transport.TransportOptions
import cn.ellerotta.ktproto.transport.TransportProxy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** the client's connections through a socks5 proxy: from the config, switched on and off while connected, and the proxy list's ping */
class ProxyTest {
    private fun config(cluster: FakeCluster, proxy: TransportProxy? = null) = ClientConfig(
        apiId = 12345,
        apiHash = "hash",
        testMode = true,
        dcs = cluster.servers.map { it.address },
        serverKeys = listOf(FakeServerKey.shared.publicKey),
        transport = TransportOptions(proxy = proxy),
        session = SessionConfig(fetchFutureSalts = false, reconnectDelayMillis = 100),
    )

    private fun test(block: suspend (FakeCluster, FakeSocks5Proxy) -> Unit) = runBlocking {
        FakeCluster().use { cluster -> FakeSocks5Proxy().use { proxy -> withTimeout(60_000) { block(cluster, proxy) } } }
    }

    @Test
    fun aProxyInTheConfigCarriesEveryConnection() = test { cluster, proxy ->
        val client = TelegramClient(config(cluster, TransportProxy.Socks5("127.0.0.1", proxy.port)))
        client.connect()
        assertEquals(listOf("127.0.0.1:${cluster.dc(2).port}"), proxy.connects.distinct())
        client.close()
    }

    @Test
    fun useProxyMovesOpenConnectionsThroughTheProxyAndBack() = test { cluster, proxy ->
        val client = TelegramClient(config(cluster))
        client.connect()
        assertTrue(proxy.connects.isEmpty())

        client.useProxy(TransportProxy.Socks5("127.0.0.1", proxy.port))
        while (proxy.connects.isEmpty()) delay(20)
        client.invoke(GetConfig)
        assertEquals(TransportProxy.Socks5("127.0.0.1", proxy.port), client.proxy)

        val through = proxy.connects.size
        client.useProxy(null)
        assertNull(client.proxy)
        client.invoke(GetConfig)
        assertEquals(through, proxy.connects.size)
        client.close()
    }

    @Test
    fun pingProxyAnswersThroughAWorkingProxyAndFailsOnADeadOne() = test { cluster, proxy ->
        val client = TelegramClient(config(cluster))
        client.connect()
        val millis = client.pingProxy(TransportProxy.Socks5("127.0.0.1", proxy.port))
        assertTrue(millis >= 0)
        assertEquals(listOf("127.0.0.1:${cluster.dc(2).port}"), proxy.connects)

        val dead = ServerSocket(0, 50, InetAddress.getLoopbackAddress()).use { it.localPort }
        assertFails { client.pingProxy(TransportProxy.Socks5("127.0.0.1", dead), timeoutMillis = 5_000) }
        // the client's own connection never left
        client.invoke(GetConfig)
        assertEquals(1, proxy.connects.size)
        client.close()
    }

    @Test
    fun pingProxyRefusesALongAnswerBeforeDecodingIt() = test { cluster, proxy ->
        val client = TelegramClient(config(cluster))
        client.connect()
        // security review 11-18, M1: the proxy's operator answers with a resPQ of 600 fingerprints
        cluster.dc(2).extraResPqFingerprints = 600
        val error = assertFailsWith<AuthKeyExchangeException> { client.pingProxy(TransportProxy.Socks5("127.0.0.1", proxy.port)) }
        assertTrue(error.message.orEmpty().endsWith("more than 4096"), error.message)
        cluster.dc(2).extraResPqFingerprints = 0
        client.invoke(GetConfig)
        client.close()
    }

    @Test
    fun pingProxyToATarpitFailsWithinItsTimeout() = test { cluster, _ ->
        val client = TelegramClient(config(cluster))
        client.connect()
        val secret = "ee" + "00".repeat(16) + "example.com".toByteArray().joinToString("") { "%02x".format(it) }
        for (proxy in listOf<(Int) -> TransportProxy>({ TransportProxy.Socks5("127.0.0.1", it) }, { TransportProxy.MtProxy("127.0.0.1", it, secret) })) {
            val millis = tarpit { port ->
                val started = System.nanoTime()
                // a typed failure, no cancellation: the app's proxy list shows the proxy as unavailable
                val error = assertFailsWith<TransportClosedException> { client.pingProxy(proxy(port), timeoutMillis = 1_000) }
                assertTrue("within 1000 ms" in error.message.orEmpty(), error.message)
                (System.nanoTime() - started) / 1_000_000
            }
            // the ping waited until the tarpit closed (10 s), its timeout could not fire
            assertTrue(millis < 3_000, "$millis ms")
        }
        client.invoke(GetConfig)
        client.close()
    }

    /** a proxy on loopback that accepts one connection and then neither sends nor reads for 10 s; [body] gets its port */
    private suspend fun <T> tarpit(body: suspend (port: Int) -> T): T = coroutineScope {
        ServerSocket(0, 50, InetAddress.getLoopbackAddress()).use { listener ->
            val peer = launch(Dispatchers.IO) { runCatching { listener.accept() }.getOrNull()?.use { delay(10_000) } }
            try {
                body(listener.localPort)
            } finally {
                peer.cancel()
            }
        }
    }
}
