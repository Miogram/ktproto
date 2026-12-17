package cn.ellerotta.ktproto.client

import cn.ellerotta.ktproto.api.functions.auth.SendCode
import cn.ellerotta.ktproto.api.functions.auth.SignIn
import cn.ellerotta.ktproto.api.functions.help.GetConfig
import cn.ellerotta.ktproto.api.types.CodeSettings
import cn.ellerotta.ktproto.api.types.InputDocumentFileLocation
import cn.ellerotta.ktproto.api.types.auth.SentCode
import cn.ellerotta.ktproto.crypto.SecureRandomSource
import cn.ellerotta.ktproto.session.SessionConfig
import cn.ellerotta.ktproto.testing.FakeCluster
import cn.ellerotta.ktproto.testing.FakeMtProxy
import cn.ellerotta.ktproto.testing.FakeServerKey
import cn.ellerotta.ktproto.testing.FakeWebProxyRelay
import cn.ellerotta.ktproto.transport.ConnectionFactory
import cn.ellerotta.ktproto.transport.MtProtoTransport
import cn.ellerotta.ktproto.transport.TransportClosedException
import cn.ellerotta.ktproto.transport.TransportOptions
import cn.ellerotta.ktproto.transport.TransportProxy
import cn.ellerotta.ktproto.transport.WebProxyState
import cn.ellerotta.ktproto.transport.WebProxyTunnel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * the client through a WEB proxy end to end: the tunnel's streams over an in-memory carrier to a fake relay, which
 * dials a fake mtproxy that takes the client's obfuscation and relays to the fake dcs; nothing reaches a dc directly
 */
class WebProxyTest {
    private class Setup(val cluster: FakeCluster, val mtproxy: FakeMtProxy, val relay: FakeWebProxyRelay, val tunnel: WebProxyTunnel, val web: TransportProxy.Web)

    private fun test(path: String = "", secret: String = "dd000102030405060708090a0b0c0d0e0f", block: suspend (Setup) -> Unit) = runBlocking {
        FakeCluster(fileSize = 9 * LARGE_DOWNLOAD_PART_SIZE + 4321).use { cluster ->
            FakeMtProxy(cluster, secret).use { mtproxy ->
                val web = TransportProxy.Web("proxy.example.com", path, secret)
                FakeWebProxyRelay(web, mtproxy.port).use { relay ->
                    WebProxyTunnel(relay.carriers).use { tunnel ->
                        withTimeout(120_000) { block(Setup(cluster, mtproxy, relay, tunnel, web)) }
                    }
                }
            }
        }
    }

    private fun client(setup: Setup, proxy: TransportProxy?) = TelegramClient(
        ClientConfig(
            apiId = 12345,
            apiHash = "hash",
            testMode = true,
            dcs = setup.cluster.servers.map { it.address },
            serverKeys = listOf(FakeServerKey.shared.publicKey),
            transport = TransportOptions(proxy = proxy, webTunnel = setup.tunnel),
            session = SessionConfig(fetchFutureSalts = false, reconnectDelayMillis = 100),
        ),
    )

    private fun Setup.dcConnections(): Int = cluster.servers.sumOf { it.connectionsAccepted() }

    @Test
    fun aClientLogsInAndDownloadsMoreThanAWindowThroughTheRelayWithoutASocketToTheDcs() = test { setup ->
        val client = client(setup, setup.web)
        client.connect()
        val sent = client.invoke(SendCode("9996621234", 12345, "hash", CodeSettings())) as SentCode
        client.invoke(SignIn(phoneNumber = "9996621234", phoneCodeHash = sent.phoneCodeHash, phoneCode = "22222"))
        assertTrue(client.userId != null)

        // more than the 4 MiB window of a stream, so the relay waits for the credit reads give back
        val size = setup.cluster.fileBytes.size.toLong()
        val parts = client.downloadFile(InputDocumentFileLocation(FakeCluster.FILE_ID, 1, byteArrayOf(), ""), dcId = 2, size = size).toList()
        assertContentEquals(setup.cluster.fileBytes, parts.fold(ByteArray(0)) { all, part -> all + part.bytes })

        assertTrue(setup.mtproxy.connects.isNotEmpty())
        assertEquals(setup.dcConnections(), setup.mtproxy.connects.size, "every connection to a dc came from the mtproxy")
        assertTrue(setup.relay.streamsOpened.get() >= setup.mtproxy.connects.size)
        assertEquals(1, setup.relay.carriersOpened.get())
        assertEquals(emptyList(), setup.relay.violations)
        assertEquals(WebProxyState.Connected(setup.web), setup.tunnel.state.value)
        client.close()
    }

    @Test
    fun aRelayUnderABasePathWithAPlainSecretCarriesTheClient() = test(path = "dobry-cola-super-app", secret = "000102030405060708090a0b0c0d0e0f") { setup ->
        val client = client(setup, setup.web)
        client.connect()
        client.invoke(GetConfig)
        assertEquals(setup.dcConnections(), setup.mtproxy.connects.size)
        assertTrue(setup.mtproxy.connects.isNotEmpty())
        client.close()
    }

    @Test
    fun useProxyMovesARunningClientOntoTheRelayAndBack() = test { setup ->
        val client = client(setup, null)
        client.connect()
        val direct = setup.dcConnections()
        assertEquals(0, setup.relay.carriersOpened.get())

        client.useProxy(setup.web)
        client.invoke(GetConfig)
        withTimeout(10_000) { while (setup.mtproxy.connects.isEmpty()) delay(20) }
        assertEquals(setup.web, client.proxy)

        client.useProxy(null)
        setup.tunnel.stop()
        assertEquals(1, setup.relay.carriersClosed.get())
        client.invoke(GetConfig)
        assertTrue(setup.dcConnections() > direct + setup.mtproxy.connects.size, "a direct connection again")
        client.close()
    }

    @Test
    fun aCapabilityOfAnotherSecretGetsNoCarrierAndNoSocketOpens() = test { setup ->
        val wrong = setup.web.copy(secret = "dd0f0e0d0c0b0a09080706050403020100")
        val noSockets = ConnectionFactory { host, port -> fail("a socket to $host:$port") }
        val error = assertFailsWith<TransportClosedException> {
            MtProtoTransport.connect("149.154.167.50", 443, TransportOptions(proxy = wrong, webTunnel = setup.tunnel), noSockets, SecureRandomSource(), dcId = 2)
        }
        assertTrue("capability" in error.message.orEmpty(), error.message)
        assertEquals(0, setup.relay.carriersOpened.get())
        assertEquals(0, setup.dcConnections())
    }

    @Test
    fun aWebProxyWithoutATunnelFailsInsteadOfOpeningASocketAndIsNeverPinged() = test { setup ->
        val noSockets = ConnectionFactory { host, port -> fail("a socket to $host:$port") }
        assertFailsWith<TransportClosedException> {
            MtProtoTransport.connect("149.154.167.50", 443, TransportOptions(proxy = setup.web), noSockets, SecureRandomSource(), dcId = 2)
        }
        val client = client(setup, null)
        client.connect()
        assertFailsWith<IllegalArgumentException> { client.pingProxy(setup.web) }
        assertEquals(0, setup.relay.carriersOpened.get())
        client.close()
    }
}
