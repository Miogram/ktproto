package cn.ellerotta.ktproto.client

import cn.ellerotta.ktproto.api.functions.auth.SendCode
import cn.ellerotta.ktproto.api.functions.auth.SignIn
import cn.ellerotta.ktproto.api.functions.help.GetNearestDc
import cn.ellerotta.ktproto.api.types.CodeSettings
import cn.ellerotta.ktproto.api.types.DcOption
import cn.ellerotta.ktproto.api.types.Message
import cn.ellerotta.ktproto.api.types.UpdateNewMessage
import cn.ellerotta.ktproto.api.types.auth.SentCode
import cn.ellerotta.ktproto.session.DcAddress
import cn.ellerotta.ktproto.session.SessionConfig
import cn.ellerotta.ktproto.testing.FakeCluster
import cn.ellerotta.ktproto.testing.FakeServerKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * how long the ways back to a working connection take over a network with a 100 ms round trip
 * ([LatencyProxy]; its connects are local, so a tcp handshake costs nothing here), with the default
 * session settings, on connections that have been up for a while
 */
class ReconnectTimingTest {
    private class Setup(val cluster: FakeCluster, val proxies: List<LatencyProxy>, val client: TelegramClient, val manager: UpdatesManager, val texts: Channel<String>)

    private fun test(block: suspend CoroutineScope.(Setup) -> Unit) = runBlocking {
        FakeCluster().use { cluster ->
            val proxies = cluster.servers.map { LatencyProxy(it.port, ONE_WAY_MILLIS) }
            // help.getConfig names the proxies, so every later dial goes through them too
            cluster.servers.zip(proxies).forEach { (server, proxy) -> server.dcOptions = listOf(DcOption(id = server.dcId, ipAddress = "127.0.0.1", port = proxy.port)) }
            val client = TelegramClient(
                ClientConfig(
                    apiId = 12345,
                    apiHash = "hash",
                    testMode = true,
                    dcs = cluster.servers.zip(proxies).map { (server, proxy) -> DcAddress(server.dcId, "127.0.0.1", proxy.port, test = true) },
                    serverKeys = listOf(FakeServerKey.shared.publicKey),
                    session = SessionConfig(),
                ),
            )
            withTimeout(120_000) {
                client.connect()
                val sent = client.invoke(SendCode("9996621234", 12345, "hash", CodeSettings())) as SentCode
                client.invoke(SignIn(phoneNumber = "9996621234", phoneCodeHash = sent.phoneCodeHash, phoneCode = "22222"))
                val manager = UpdatesManager(client, InMemoryUpdateStateStorage())
                val texts = Channel<String>(Channel.UNLIMITED)
                val collector = launch(start = CoroutineStart.UNDISPATCHED) {
                    manager.events.collect { event ->
                        if (event is UpdateEvent.Batch) event.updates.forEach { ((it as? UpdateNewMessage)?.message as? Message)?.let { m -> texts.send(m.message) } }
                    }
                }
                manager.start()
                manager.state.first { it != null }
                delay(1_500)
                block(Setup(cluster, proxies, client, manager, texts))
                manager.close()
                collector.cancel()
                client.close()
            }
            proxies.forEach { it.close() }
        }
    }

    private fun report(name: String, millis: Long) = println("reconnect timing: $name $millis ms at a ${2 * ONE_WAY_MILLIS} ms round trip")

    private fun now() = System.nanoTime() / 1_000_000

    @Test
    fun resumeAfterDisconnect() = test { s ->
        s.client.disconnect()
        s.cluster.updates.message(7, "missed", push = false)
        val start = now()
        s.client.connect()
        report("resume: connect() returned", now() - start)
        assertEquals("missed", withTimeout(30_000) { s.texts.receive() })
        val caughtUp = now() - start
        report("resume: missed message caught up", caughtUp)
        s.client.invoke(GetNearestDc)
        report("resume: first call after connect() answered", now() - start)
        // the difference goes out with the first message: about one round trip (683 ms before journal 0141)
        assertTrue(caughtUp < 4 * 2 * ONE_WAY_MILLIS, "$caughtUp ms")
    }

    @Test
    fun serverDropsTheConnection() = test { s ->
        s.cluster.updates.message(7, "missed", push = false)
        val start = now()
        s.cluster.servers.forEach { it.dropConnections() }
        assertEquals("missed", withTimeout(30_000) { s.texts.receive() })
        val caughtUp = now() - start
        report("dropped connection: missed message caught up", caughtUp)
        // no 1 s backoff before the first try (1250 ms before journal 0141)
        assertTrue(caughtUp < 800, "$caughtUp ms")
    }

    @Test
    fun deadSocketUnderACall() = test { s ->
        s.proxies.forEach { it.blackhole() }
        val start = now()
        withTimeout(60_000) { s.client.invoke(GetNearestDc) }
        val answered = now() - start
        report("dead socket: call answered", answered)
        // the answer timeout, not the ping interval and its grace (31142 ms before journal 0141)
        assertTrue(answered < SessionConfig().answerTimeoutMillis + 2_000, "$answered ms")
    }

    @Test
    fun networkChange() = test { s ->
        s.proxies.forEach { it.blackhole() }
        s.cluster.updates.message(7, "missed", push = false)
        val start = now()
        s.client.reconnectNow()
        assertEquals("missed", withTimeout(30_000) { s.texts.receive() })
        val caughtUp = now() - start
        report("network change: missed message caught up", caughtUp)
        assertTrue(caughtUp < 800, "$caughtUp ms")
    }

    private companion object {
        const val ONE_WAY_MILLIS = 50L
    }
}
