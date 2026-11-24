package cn.ellerotta.ktproto.client

import cn.ellerotta.ktproto.api.functions.auth.SendCode
import cn.ellerotta.ktproto.api.functions.auth.SignIn
import cn.ellerotta.ktproto.api.functions.users.GetUsers
import cn.ellerotta.ktproto.api.types.CodeSettings
import cn.ellerotta.ktproto.api.types.DcOption
import cn.ellerotta.ktproto.api.types.InputDocumentFileLocation
import cn.ellerotta.ktproto.api.types.InputUserSelf
import cn.ellerotta.ktproto.api.types.auth.SentCode
import cn.ellerotta.ktproto.session.DcAddress
import cn.ellerotta.ktproto.session.SessionConfig
import cn.ellerotta.ktproto.testing.FakeCluster
import cn.ellerotta.ktproto.testing.FakeServerKey
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * telegram ends a login whose main session talks to a non-media dc over two connections at once (`406
 * AUTH_KEY_DUPLICATED`, https://core.telegram.org/api/errors#406-not-acceptable): one main session per key and dc in
 * the process, and the file sessions next to it on the media addresses of its ip version, which may go out another way
 * behind a vpn
 */
class ParallelSessionsTest {
    private val location = InputDocumentFileLocation(FakeCluster.FILE_ID, 1, byteArrayOf(), "")

    private fun config(cluster: FakeCluster, storage: SessionStorage, dcs: List<DcAddress> = cluster.servers.map { it.address }) = ClientConfig(
        apiId = 12345,
        apiHash = "hash",
        testMode = true,
        dcs = dcs,
        serverKeys = listOf(FakeServerKey.shared.publicKey),
        defaultDcId = 2,
        storage = storage,
        session = SessionConfig(fetchFutureSalts = false, reconnectDelayMillis = 100),
    )

    private suspend fun TelegramClient.login() {
        val phone = "9996621234"
        val sent = invoke(SendCode(phone, 12345, "hash", CodeSettings())) as SentCode
        invoke(SignIn(phoneNumber = phone, phoneCodeHash = sent.phoneCodeHash, phoneCode = "22222"))
    }

    @Test
    fun aSecondClientOfALoginIsRefusedWhileTheFirstIsOpen() = runBlocking {
        FakeCluster().use { cluster ->
            withTimeout(90_000) {
                val dc = cluster.dc(2)
                dc.behaviour.rejectParallelMainSessions = true
                val storage = InMemorySessionStorage()
                val first = TelegramClient(config(cluster, storage))
                first.connect()
                first.login()
                val accepted = cluster.connectionsAccepted()
                // a second client of the same login in the process, like a holder some account work left open: refused, and the
                // first keeps its main session (before, the second closed it and the two took turns)
                val second = TelegramClient(config(cluster, storage))
                val self = GetUsers(listOf(InputUserSelf))
                val refused = assertFailsWith<MainSessionTakenException> { second.invoke(self) }
                assertEquals(2, refused.dcId)
                first.invoke(self)
                assertEquals(accepted, cluster.connectionsAccepted(), "the first client's main session was closed and opened again")
                assertTrue(dc.events.none { it.startsWith("parallel main sessions") }, "${dc.events.filter { it.startsWith("parallel") }}")
                // once the first is closed the second goes on
                first.close()
                second.invoke(self)
                second.close()
            }
        }
    }

    @Test
    fun aClientWithoutUpdatesNeverBecomesTheUpdatesTargetNorCatchesUp() = runBlocking {
        FakeCluster().use { cluster ->
            withTimeout(90_000) {
                val dc = cluster.dc(2)
                val storage = InMemorySessionStorage()
                // logged in by a client that is gone, like an account the app does not show
                TelegramClient(config(cluster, storage)).apply {
                    connect()
                    login()
                    close()
                }
                val helper = TelegramClient(config(cluster, storage).copy(receiveUpdates = false))
                val gaps = AtomicInteger()
                val watch = launch(start = CoroutineStart.UNDISPATCHED) { helper.events.collect { if (it == ClientEvent.UpdatesGap) gaps.incrementAndGet() } }
                val self = GetUsers(listOf(InputUserSelf))
                helper.connect()
                helper.invoke(self)
                assertEquals(0, dc.updatesConnections(), "telegram would send the helper updates")
                // a new connection catches nothing up either: no UpdatesGap, no updates.getState
                dc.dropConnections()
                helper.invoke(self)
                delay(300)
                assertEquals(0, gaps.get())
                assertEquals(0, dc.updatesConnections())
                assertFailsWith<IllegalStateException> { UpdatesManager(helper).start() }
                watch.cancel()
                helper.close()
            }
        }
    }

    @Test
    fun fileSessionsTakeTheIpVersionOfTheMainConnectionAndFollowIt() = runBlocking {
        FakeCluster().use { cluster ->
            val dc = cluster.dc(2)
            // each address of dc 2 behind a proxy of its own, so the test sees what is open over which ip version
            val regular4 = LatencyProxy(dc.port, 0).apply { refuse = true }
            val regular6 = LatencyProxy(dc.port, 0)
            val media4 = LatencyProxy(dc.mediaPort, 0)
            val media6 = LatencyProxy(dc.mediaPort, 0)
            val proxies = listOf(regular4, regular6, media4, media6)
            try {
                withTimeout(90_000) {
                    dc.dcOptions = listOf(
                        DcOption(id = 2, ipAddress = "127.0.0.1", port = regular4.port),
                        DcOption(ipv6 = true, id = 2, ipAddress = "127.0.0.1", port = regular6.port),
                        DcOption(mediaOnly = true, id = 2, ipAddress = "127.0.0.1", port = media4.port),
                        DcOption(ipv6 = true, mediaOnly = true, id = 2, ipAddress = "127.0.0.1", port = media6.port),
                    )
                    val builtIn = listOf(
                        cluster.dc(1).address,
                        DcAddress(2, "127.0.0.1", regular4.port, test = true),
                        DcAddress(2, "127.0.0.1", regular6.port, test = true, ipv6 = true),
                    )
                    // how long connections over both ip versions have been open together, from a watcher sampling them
                    val mixedSince = AtomicLong(0)
                    val longestMixed = AtomicLong(0)
                    val watcher = launch(Dispatchers.Default) {
                        while (isActive) {
                            val now = System.nanoTime() / 1_000_000
                            if (regular4.openLinks + media4.openLinks > 0 && regular6.openLinks + media6.openLinks > 0) {
                                mixedSince.compareAndSet(0, now)
                                longestMixed.updateAndGet { maxOf(it, now - mixedSince.get()) }
                            } else {
                                mixedSince.set(0)
                            }
                            delay(2)
                        }
                    }
                    val client = TelegramClient(config(cluster, InMemorySessionStorage(), builtIn))
                    // ipv4 accepts the connect and closes it, like a vpn without a route behind it: the main session goes over ipv6
                    client.connect()
                    client.login()
                    val size = cluster.fileBytes.size.toLong()
                    assertContentEquals(cluster.fileBytes, client.downloadFile(location, dcId = 2, size = size).toList().fold(ByteArray(0)) { a, p -> a + p.bytes })
                    assertTrue(media6.openLinks > 0, "the file sessions are on the ipv6 media address")
                    assertEquals(0, media4.openLinks)

                    // ipv6 goes away and ipv4 works: the main session moves, and the file sessions with it
                    regular4.refuse = false
                    regular6.close()
                    client.invoke(GetUsers(listOf(InputUserSelf)))
                    assertTrue(regular4.openLinks > 0, "the main session is on ipv4 now")
                    assertContentEquals(cluster.fileBytes, client.downloadFile(location, dcId = 2, size = size).toList().fold(ByteArray(0)) { a, p -> a + p.bytes })
                    assertTrue(media4.openLinks > 0, "the file sessions followed to the ipv4 media address")
                    assertEquals(0, media6.openLinks)
                    watcher.cancel()
                    // a few milliseconds while a closed socket reaches the proxy are no parallel use
                    assertTrue(longestMixed.get() < MIXED_TOLERANCE_MILLIS, "connections over ipv4 and ipv6 were open together for ${longestMixed.get()} ms")
                    client.close()
                }
            } finally {
                proxies.forEach { it.close() }
            }
        }
    }

    private companion object {
        const val MIXED_TOLERANCE_MILLIS = 150L
    }
}
