package cn.ellerotta.ktproto.client

import cn.ellerotta.ktproto.api.functions.help.GetConfig
import cn.ellerotta.ktproto.session.SessionConfig
import cn.ellerotta.ktproto.testing.FakeCluster
import cn.ellerotta.ktproto.testing.FakeServerKey
import cn.ellerotta.ktproto.testing.FakeSocks5Proxy
import cn.ellerotta.ktproto.transport.TransportOptions
import cn.ellerotta.ktproto.transport.TransportProxy
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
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
}
