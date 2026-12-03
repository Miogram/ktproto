package cn.ellerotta.ktproto.client

import cn.ellerotta.ktproto.crypto.AuthKey
import cn.ellerotta.ktproto.crypto.SecureRandomSource
import cn.ellerotta.ktproto.session.DcAddress
import cn.ellerotta.ktproto.session.MessageIdGenerator
import cn.ellerotta.ktproto.session.MtProtoSession
import cn.ellerotta.ktproto.session.SessionConfig
import cn.ellerotta.ktproto.testing.FakeTelegramServer
import cn.ellerotta.ktproto.transport.Connection
import cn.ellerotta.ktproto.transport.MtProtoTransport
import cn.ellerotta.ktproto.transport.TcpConnection
import cn.ellerotta.ktproto.transport.TransportClosedException
import cn.ellerotta.ktproto.transport.TransportCodec
import cn.ellerotta.ktproto.transport.TransportOptions
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** the dialer races the addresses of a dc (happy eyeballs) on the virtual clock and leaves no connection of a dial given up open */
@OptIn(ExperimentalCoroutinesApi::class)
class DialerTest {
    private val ipv4 = DcAddress(2, "149.154.167.51", 443)
    private val ipv6 = DcAddress(2, "2001:67c:4e8:f002::a", 443, ipv6 = true)

    // answered: the server sent something on it, as telegram always does on a working connection
    private class Line(val address: DcAddress, val answered: Boolean = true) : Connection {
        @Volatile var closed = false

        override suspend fun write(bytes: ByteArray) = Unit

        override suspend fun readExactly(count: Int): ByteArray = awaitCancellation()

        override val bytesRead: Long get() = if (answered) 1L else 0L

        override fun close() {
            closed = true
        }
    }

    private val lines = CopyOnWriteArrayList<Line>()

    private fun transport(address: DcAddress, answered: Boolean = true) = MtProtoTransport.wrap(Line(address, answered).also { lines += it }, TransportCodec.Intermediate())

    @Test
    fun anAddressThatHangsDoesNotHoldUpTheNext() = runTest {
        val dialer = Dialer({ listOf(ipv4, ipv6) }, { address ->
            // the ipv4 route black-holes its syns until the connect timeout, ipv6 works
            if (address == ipv4) {
                delay(5_000)
                throw TransportClosedException("connect timed out")
            }
            delay(50)
            transport(address)
        }, {})
        dialer.dial()
        // before the race: 5 s of the connect timeout, then ipv6
        assertEquals(250 + 50, currentTime)
        assertSame(ipv6, dialer.address)
        assertEquals(listOf(ipv6), lines.map { it.address })
    }

    @Test
    fun aFailureStartsTheNextAddressAtOnceAndTheLastThatWorkedGoesFirst() = runTest {
        val tried = CopyOnWriteArrayList<DcAddress>()
        val dialer = Dialer({ listOf(ipv4, ipv6) }, { address ->
            tried += address
            delay(10)
            if (address == ipv4) throw TransportClosedException("network unreachable")
            transport(address)
        }, {})
        dialer.dial()
        assertEquals(10 + 10, currentTime)
        assertEquals(listOf(ipv4, ipv6), tried)
        tried.clear()
        dialer.dial()
        assertEquals(listOf(ipv6), tried, "the address that worked last is tried first")
    }

    @Test
    fun anAddressThatConnectsButSendsNothingGoesLastOnTheNextDial() = runTest {
        // a vpn accepts the tcp connect to ipv4 at once and resets it later without a byte from telegram
        val tried = CopyOnWriteArrayList<DcAddress>()
        val dialer = Dialer({ listOf(ipv4, ipv6) }, { address ->
            tried += address
            delay(if (address == ipv4) 1 else 10)
            transport(address, answered = address != ipv4)
        }, {})
        dialer.dial().close()
        assertSame(ipv4, dialer.address)
        tried.clear()
        dialer.dial()
        assertEquals(ipv6, tried.first(), "the silent address is not tried first again")
        assertSame(ipv6, dialer.address)
        tried.clear()
        dialer.dial()
        assertEquals(ipv6, tried.first(), "an address that answered stays first")
    }

    @Test
    fun anAddressThatTookALargeWriteAndSentNothingBackStaysFirst() = runTest {
        // a phone vpn takes a 128 kb upload part at once and its uplink stops: the connection read nothing because nothing
        // of the part got through yet, which says nothing about the address
        val tried = CopyOnWriteArrayList<DcAddress>()
        val dialer = Dialer({ listOf(ipv4, ipv6) }, { address ->
            tried += address
            transport(address, answered = false)
        }, {})
        val first = dialer.dial()
        first.send(ByteArray(128 * 1024))
        first.close()
        tried.clear()
        dialer.dial()
        assertEquals(ipv4, tried.first(), "the address was passed over for a write still on its way")
    }

    @Test
    fun aMediaConnectionThatReadNothingAfterALargeWriteCountsHalfTowardTheFallback() = runTest {
        // the session ended each connection for want of an answer while its part was still in the vpn: such connections move
        // a file session off its media address only after twice as many in a row as connections that read nothing otherwise
        val media = DcAddress(2, "149.154.167.151", media = true)
        val route = MediaRoute(2) {}
        val dialer = Dialer({ listOf(media) }, { address -> transport(address, answered = false) }, {})
        suspend fun connection(written: Int) {
            val t = route.dial(dialer)
            route.opened(t, media)
            t.send(ByteArray(written))
            t.close()
        }
        repeat(3) { connection(128 * 1024) }
        // its dial judges the third
        connection(100)
        assertFalse(route.regular, "three connections that ended with a part on its way moved the session")
        // its dial judges a small write that got no answer: the fallback
        connection(100)
        assertTrue(route.regular, "the media address was never given up")
    }

    @Test
    fun theSlowerConnectionOfARaceIsClosed() = runTest {
        val dialer = Dialer({ listOf(ipv4, ipv6) }, { address ->
            // ipv4 answers after 300 ms, ipv6 (started at 250 ms) 60 ms later: both connect
            delay(if (address == ipv4) 300 else 110)
            transport(address)
        }, {})
        val winner = dialer.dial()
        assertEquals(300, currentTime)
        assertSame(ipv4, dialer.address)
        delay(1_000)
        // the loser was given up: it either never connected or was closed
        assertTrue(lines.filter { it.address == ipv6 }.all { it.closed })
        assertTrue(lines.single { it.address == ipv4 }.closed.not())
        winner.close()
    }

    @Test
    fun everyAddressFailingFailsTheDial() = runTest {
        val dialer = Dialer({ listOf(ipv4, ipv6) }, { address -> throw TransportClosedException("no route to ${address.host}") }, {})
        assertFailsWith<TransportClosedException> { dialer.dial() }
    }

    @Test
    fun aConnectionThatOpensAsTheNextAddressIsDueWins() = runTest {
        val first = DcAddress(2, "149.154.167.51", 443)
        val second = DcAddress(2, "149.154.167.50", 443)
        val third = DcAddress(2, "149.154.167.49", 443)
        val dialer = Dialer({ listOf(first, second, third) }, { address ->
            when (address) {
                // connects at 500 ms, the moment the wait after the second address (started at 250 ms) runs out
                first -> {
                    delay(500)
                    transport(address)
                }
                second -> {
                    delay(1_000)
                    throw TransportClosedException("connect timed out")
                }
                else -> {
                    delay(10)
                    throw TransportClosedException("network unreachable")
                }
            }
        }, {})
        val winner = withTimeoutOrNull(10_000) { dialer.dial() }
        assertNotNull(winner, "the dial waits for an attempt it lost")
        assertEquals(500, currentTime)
        assertSame(first, dialer.address)
        assertTrue(lines.single().closed.not())
        winner.close()
    }

    @Test
    fun theWinnerOfADialGivenUpWhileAnotherAttemptEndsIsClosed() = runTest {
        val dialer = Dialer({ listOf(ipv4, ipv6) }, { address ->
            if (address == ipv4) {
                // a blocking connect takes a moment to end once it is given up
                withContext(NonCancellable) { delay(1_000) }
                throw TransportClosedException("connect timed out")
            }
            delay(50)
            transport(address)
        }, {})
        val dialing = launch { dialer.dial() }
        // ipv6 wins at 300 ms; the dial is given up while it waits for the ipv4 attempt to end
        delay(400)
        dialing.cancel()
        dialing.join()
        assertTrue(lines.single().closed, "the connection that won a dial given up stays open")
    }

    @Test
    fun aConnectionThatOpensAsTheSessionClosesIsClosed() = runBlocking {
        FakeTelegramServer().use { server ->
            val random = SecureRandomSource()
            lateinit var session: MtProtoSession
            val dialer = Dialer({ listOf(server.address) }, { address ->
                val transport = MtProtoTransport.connect(address.host, address.port, TransportOptions(), TcpConnection.factory(), random)
                // the session closes as the connect returns: the dial is given up before the race takes the connection
                session.close()
                val attempt = currentCoroutineContext().job
                while (attempt.isActive) Thread.sleep(1)
                transport
            }, {})
            session = MtProtoSession(AuthKey(random.bytes(256)), 0L, MessageIdGenerator(), random, dialer::dial, SessionConfig(fetchFutureSalts = false))
            session.start()
            // the test's only guard against a hang, not a bound: the server sees the close within milliseconds
            val ended = withTimeoutOrNull(60_000) {
                while (server.connectionsAccepted() == 0 || server.openConnections() > 0) delay(10)
            }
            assertNotNull(ended, "the connection that opened as the session closed stays open (${server.openConnections()} open)")
            assertEquals(1, server.connectionsAccepted())
        }
    }
}
