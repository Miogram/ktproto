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
import cn.ellerotta.ktproto.session.ProtocolLogger
import cn.ellerotta.ktproto.session.SessionClosedException
import cn.ellerotta.ktproto.session.SessionConfig
import cn.ellerotta.ktproto.testing.FakeCluster
import cn.ellerotta.ktproto.testing.FakeServerKey
import cn.ellerotta.ktproto.testing.FakeSocks5Proxy
import cn.ellerotta.ktproto.transport.TransportOptions
import cn.ellerotta.ktproto.transport.TransportProxy
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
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
    fun aCallOnAClosedClientOpensNoSessionAndLeavesTheLoginToTheNextClient() = runBlocking {
        // journal 0228: an app's read that outlived its screen called the client its account switch had closed; the call opened a
        // new main session on it, nobody closed that, and the account's next client was refused for good
        FakeCluster().use { cluster ->
            withTimeout(90_000) {
                val storage = InMemorySessionStorage()
                val first = TelegramClient(config(cluster, storage))
                first.connect()
                first.login()
                first.close()
                val self = GetUsers(listOf(InputUserSelf))
                val accepted = cluster.connectionsAccepted()
                val closed = assertFailsWith<SessionClosedException> { first.invoke(self) }
                assertEquals("the client was closed", closed.message)
                assertEquals(accepted, cluster.connectionsAccepted(), "the closed client connected again")
                val second = TelegramClient(config(cluster, storage))
                second.invoke(self)
                second.close()
            }
        }
    }

    @Test
    fun aConnectOnAClosedClientOpensNothingAndLeavesTheLoginToTheNextClient() = runBlocking {
        // journal 0237: an app closed a client it had taken offline while a read it asked again during the close connected that
        // client; the connect made the closed client connecting again, opened a main session on it and kept the login's claim
        FakeCluster().use { cluster ->
            withTimeout(90_000) {
                val storage = InMemorySessionStorage()
                val first = TelegramClient(config(cluster, storage))
                first.connect()
                first.login()
                first.disconnect()
                first.close()
                val accepted = cluster.connectionsAccepted()
                val closed = assertFailsWith<SessionClosedException> { first.connect() }
                assertEquals("the client was closed", closed.message)
                assertEquals(ClientState.Closed, first.state.value)
                assertEquals(accepted, cluster.connectionsAccepted(), "the closed client connected again")
                // no main session of the login is left claimed in the process
                val second = TelegramClient(config(cluster, storage))
                second.invoke(GetUsers(listOf(InputUserSelf)))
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
    fun aFileSessionTheServerStartsIsNoGapInTheUpdates() = runBlocking {
        // journal 0272: every file session of the home dc asked for the account's difference again, 29 of the 33 asked in ten
        // minutes of an app's log, though no update ever comes over one
        FakeCluster().use { cluster ->
            withTimeout(90_000) {
                val dc = cluster.dc(2)
                val client = TelegramClient(config(cluster, InMemorySessionStorage()))
                val gaps = AtomicInteger()
                val watch = launch(start = CoroutineStart.UNDISPATCHED) { client.events.collect { if (it == ClientEvent.UpdatesGap) gaps.incrementAndGet() } }
                client.connect()
                client.login()
                delay(300)
                val before = gaps.get()
                val started = dc.events.count { it == "new_session_created" }
                client.downloadFile(location, dcId = 2, size = cluster.fileBytes.size.toLong()).toList()
                delay(300)
                assertTrue(dc.events.count { it == "new_session_created" } > started, "the download has sessions of its own")
                assertEquals(before, gaps.get(), "the updates were taken for lost")
                // the main session's new one still is a gap
                dc.dropConnections()
                client.invoke(GetUsers(listOf(InputUserSelf)))
                delay(300)
                assertTrue(gaps.get() > before)
                watch.cancel()
                client.close()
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
                    val log = CopyOnWriteArrayList<String>()
                    val client = TelegramClient(config(cluster, InMemorySessionStorage(), builtIn).copy(logger = ProtocolLogger { log += it }))
                    // ipv4 accepts the connect and closes it, like a vpn without a route behind it: the main session goes over ipv6
                    client.connect()
                    client.login()
                    val size = cluster.fileBytes.size.toLong()
                    assertContentEquals(cluster.fileBytes, client.downloadFile(location, dcId = 2, size = size).toList().fold(ByteArray(0)) { a, p -> a + p.bytes })
                    assertTrue(media6.openLinks > 0, "the file sessions are on the ipv6 media address")
                    assertEquals(0, media4.accepted, "a file session dialed the ipv4 media address")
                    val ipv6Files = media6.accepted

                    // ipv6 goes away and ipv4 works: the main session moves, and the file sessions with it
                    regular4.refuse = false
                    regular6.close()
                    client.invoke(GetUsers(listOf(InputUserSelf)))
                    assertTrue(regular4.openLinks > 0, "the main session is on ipv4 now")
                    assertContentEquals(cluster.fileBytes, client.downloadFile(location, dcId = 2, size = size).toList().fold(ByteArray(0)) { a, p -> a + p.bytes })
                    assertTrue(media4.openLinks > 0, "the file sessions followed to the ipv4 media address")
                    // the file sessions on ipv6 closed as the main connection opened over ipv4, before anything went out on it
                    assertTrue(log.any { it.startsWith("the main session of dc 2 connected over ipv4: closing ") }, log.toString())
                    assertEquals(ipv6Files, media6.accepted, "a file session dialed the ipv6 media address after the move")
                    while (media6.openLinks > 0) delay(10)
                    client.close()
                }
            } finally {
                proxies.forEach { it.close() }
            }
        }
    }

    @Test
    fun aMainSessionTryingAnUnreachableIpv6AddressLeavesTheFileSessionsAlone() = runBlocking {
        FakeCluster().use { cluster ->
            val dc = cluster.dc(2)
            val regular4 = LatencyProxy(dc.port, 0)
            val media4 = LatencyProxy(dc.mediaPort, 0)
            try {
                withTimeout(90_000) {
                    // a vpn without an ipv6 route, as in a tester's log: every ipv6 connect fails at once
                    dc.dcOptions = vpnWithoutIpv6(regular4.port, media4.port)
                    val builtIn = listOf(cluster.dc(1).address, DcAddress(2, "127.0.0.1", regular4.port, test = true))
                    val log = CopyOnWriteArrayList<String>()
                    val client = TelegramClient(config(cluster, InMemorySessionStorage(), builtIn).copy(logger = ProtocolLogger { log += it }))
                    client.connect()
                    client.login()
                    assertContentEquals(cluster.fileBytes, client.download(cluster))
                    assertTrue(media4.openLinks > 0, "the file sessions are on the ipv4 media address")
                    val fileConnections = media4.accepted

                    // the vpn ends the main connection and closes the next one before anything comes back: the dial after
                    // it starts with the next address, the unreachable ipv6 one
                    regular4.refuse = true
                    regular4.dropLinks()
                    withTimeout(10_000) { while (log.none { "sent nothing on the last connection" in it }) delay(10) }
                    regular4.refuse = false
                    client.invoke(GetUsers(listOf(InputUserSelf)))
                    assertTrue(log.none { "on the other ip version" in it }, log.filter { "on the other ip version" in it }.toString())
                    // the next download goes over the file sessions that stayed open
                    assertContentEquals(cluster.fileBytes, client.download(cluster))
                    assertEquals(fileConnections, media4.accepted, "the file sessions were closed and dialed again")
                    client.close()
                }
            } finally {
                regular4.close()
                media4.close()
            }
        }
    }

    @Test
    fun fileSessionsTakeTheIpVersionTheMainSessionConnectedOverNotTheLastOneItTried() = runBlocking {
        FakeCluster().use { cluster ->
            val dc = cluster.dc(2)
            val regular4 = LatencyProxy(dc.port, 0)
            val media4 = LatencyProxy(dc.mediaPort, 0)
            FakeSocks5Proxy().use { vpn ->
                try {
                    withTimeout(90_000) {
                        dc.dcOptions = vpnWithoutIpv6(regular4.port, media4.port)
                        // the ipv4 connect takes longer than the 250 ms after which the dial starts the ipv6 address too, which
                        // fails at once; the ipv4 one connects after it
                        vpn.connectDelayMillis = { port -> if (port == regular4.port) 600L else 0L }
                        val builtIn = listOf(cluster.dc(1).address, DcAddress(2, "127.0.0.1", regular4.port, test = true))
                        val config = config(cluster, InMemorySessionStorage(), builtIn).copy(transport = TransportOptions(proxy = TransportProxy.Socks5("127.0.0.1", vpn.port)))
                        val client = TelegramClient(config)
                        client.connect()
                        client.login()
                        // the vpn ends the main connection; the dial after it knows the config's ipv6 address
                        val dials = regular4.accepted
                        regular4.dropLinks()
                        client.invoke(GetUsers(listOf(InputUserSelf)))
                        assertTrue(regular4.accepted > dials, "the main session did not dial again")
                        // the main session is on ipv4: the file sessions take its ipv4 media address, not the unreachable ipv6 one
                        val bytes = withTimeoutOrNull(20_000) { client.download(cluster) }
                        assertNotNull(bytes, "no download in 20 s: the file sessions dial the ipv6 media address")
                        assertContentEquals(cluster.fileBytes, bytes)
                        assertTrue(media4.openLinks > 0, "the file sessions are on the ipv4 media address")
                        client.close()
                    }
                } finally {
                    regular4.close()
                    media4.close()
                }
            }
        }
    }

    @Test
    fun fileSessionsDoNotDialWhileTheMainSessionGetsNoAnswer() = runBlocking {
        FakeCluster().use { cluster ->
            val dc = cluster.dc(2)
            val regular4 = LatencyProxy(dc.port, 0)
            val media4 = LatencyProxy(dc.mediaPort, 0)
            try {
                withTimeout(90_000) {
                    dc.dcOptions = vpnWithoutIpv6(regular4.port, media4.port)
                    val builtIn = listOf(cluster.dc(1).address, DcAddress(2, "127.0.0.1", regular4.port, test = true))
                    val log = CopyOnWriteArrayList<String>()
                    val base = config(cluster, InMemorySessionStorage(), builtIn)
                    // a short answer timeout, so the test need not wait 15 s for each unanswered connection
                    val session = base.session.copy(answerTimeoutMillis = 1_000, maxReconnectDelayMillis = 400)
                    val client = TelegramClient(base.copy(logger = ProtocolLogger { log += it }, session = session))
                    client.connect()
                    client.login()
                    assertEquals(0, media4.accepted)

                    // a throttling network, as on a russian mobile one in an owner's log: every connection to dc 2 is taken and
                    // nothing comes back; there the main session and six file sessions each dialed again a second later
                    regular4.blackhole()
                    regular4.blackholeNew = true
                    val call = async { client.invoke(GetUsers(listOf(InputUserSelf))) }
                    withTimeout(10_000) { while (log.none { it.startsWith("nothing received") }) delay(10) }
                    val download = async { client.download(cluster) }
                    while (log.none { "a file session of dc 2 waits for it before dialing" in it }) delay(10)
                    delay(3_000)
                    assertEquals(0, media4.accepted, "a file session dialed while the main session got no answer")
                    assertTrue(download.isActive)

                    // the main session gets through again, and the file sessions with it
                    regular4.blackholeNew = false
                    withTimeout(20_000) { call.await() }
                    assertContentEquals(cluster.fileBytes, withTimeout(20_000) { download.await() })
                    assertTrue(media4.accepted > 0)
                    client.close()
                }
            } finally {
                regular4.close()
                media4.close()
            }
        }
    }

    @Test
    fun fileSessionsDialOnceTheirWaitForASilentMainSessionIsOver() = runBlocking {
        FakeCluster().use { cluster ->
            val dc = cluster.dc(2)
            val regular4 = LatencyProxy(dc.port, 0)
            val media4 = LatencyProxy(dc.mediaPort, 0)
            try {
                withTimeout(90_000) {
                    dc.dcOptions = vpnWithoutIpv6(regular4.port, media4.port)
                    val builtIn = listOf(cluster.dc(1).address, DcAddress(2, "127.0.0.1", regular4.port, test = true))
                    val log = CopyOnWriteArrayList<String>()
                    val base = config(cluster, InMemorySessionStorage(), builtIn)
                    val session = base.session.copy(answerTimeoutMillis = 1_000, maxReconnectDelayMillis = 400)
                    val client = TelegramClient(base.copy(logger = ProtocolLogger { log += it }, session = session))
                    client.mainSessionWaitMillis = 2_000
                    client.connect()
                    client.login()

                    // a tester's vpn (journal 0268): the main address of dc 2 takes every connection and answers nothing for
                    // minutes, while its media address works. the downloads waited on the main session all that time
                    regular4.blackhole()
                    regular4.blackholeNew = true
                    val call = async { runCatching { client.invoke(GetUsers(listOf(InputUserSelf))) } }
                    withTimeout(10_000) { while (log.none { it.startsWith("nothing received") }) delay(10) }
                    val bytes = withTimeoutOrNull(20_000) { client.download(cluster) }
                    assertNotNull(bytes, "no download in 20 s while the main session gets no answer: ${log.filter { "main session" in it }}")
                    assertContentEquals(cluster.fileBytes, bytes)
                    assertTrue(media4.accepted > 0, "the file sessions went over the media address")
                    assertTrue(log.any { "still gets no answer after" in it && "dials all the same" in it }, log.toString())
                    call.cancel()
                    client.close()
                }
            } finally {
                regular4.close()
                media4.close()
            }
        }
    }

    private suspend fun TelegramClient.download(cluster: FakeCluster): ByteArray =
        downloadFile(location, dcId = 2, size = cluster.fileBytes.size.toLong()).toList().fold(ByteArray(0)) { a, p -> a + p.bytes }

    /** dc 2's options with an ipv6 address of each kind on a port nothing listens on */
    private fun vpnWithoutIpv6(regular4: Int, media4: Int): List<DcOption> = listOf(
        DcOption(id = 2, ipAddress = "127.0.0.1", port = regular4),
        DcOption(ipv6 = true, id = 2, ipAddress = "127.0.0.1", port = closedPort()),
        DcOption(mediaOnly = true, id = 2, ipAddress = "127.0.0.1", port = media4),
        DcOption(ipv6 = true, mediaOnly = true, id = 2, ipAddress = "127.0.0.1", port = closedPort()),
    )

    private fun closedPort(): Int = ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { it.localPort }
}
