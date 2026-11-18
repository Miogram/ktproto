package cn.ellerotta.ktproto.transport

import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import java.net.InetAddress
import java.net.ServerSocket
import java.net.UnknownHostException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** names are looked up only where asked, and a lookup that hangs holds no connect (security review 18 november, L11 and L12) */
class AddressLookupTest {
    @Test
    fun aSocks5AddressWithAColonIsAnIpv6LiteralOrRefused() {
        val v6 = connectRequest("[2001:db8::1]", 443)
        assertContentEquals(byteArrayOf(0x20, 0x01, 0x0d, 0xb8.toByte()) + ByteArray(11) + byteArrayOf(1), v6.copyOfRange(4, 20))
        // InetAddress.getByName looked these up with the local resolver, outside the proxy
        for (host in listOf("dc.example:443", "2001:db8::zz", "1::2::3")) {
            val e = assertFailsWith<TransportClosedException> { connectRequest(host, 443) }
            assertTrue("not an ipv6 address" in e.message.orEmpty(), e.message)
        }
    }

    @Test
    fun ipLiteralsParseWithoutAResolver() {
        assertContentEquals(byteArrayOf(127, 0, 0, 1), ipLiteral("127.0.0.1"))
        assertContentEquals(ByteArray(15) + byteArrayOf(1), ipLiteral("::1"))
        assertContentEquals(ByteArray(16), ipLiteral("::"))
        assertContentEquals(ByteArray(10) + byteArrayOf(-1, -1, 149.toByte(), 154.toByte(), 167.toByte(), 50), ipLiteral("::ffff:149.154.167.50"))
        assertContentEquals(InetAddress.getByName("2001:67c:4e8:f002::a").address, ipLiteral("2001:67c:4e8:f002::a"))
        for (bad in listOf("dc.example", "1.2.3", "256.1.1.1", "1:2:3:4:5:6:7:8:9", "1:2:3:4:5:6:7::8:9", ":1", "1::2::3", "12345::", "1.2.3.4::")) {
            assertNull(ipLiteral(bad), bad)
        }
    }

    @Test
    fun aLookupThatHangsEndsAtTheConnectTimeout() = runBlocking {
        val release = CountDownLatch(1)
        val factory = TcpConnection.factory(500, 30_000) { release.await(5, TimeUnit.SECONDS); throw UnknownHostException(it) }
        val started = System.nanoTime()
        val e = assertFailsWith<TransportClosedException> { factory.connect("dc.example", 443) }
        val millis = (System.nanoTime() - started) / 1_000_000
        release.countDown()
        assertTrue("dc.example" in e.message.orEmpty(), e.message)
        assertTrue(millis < 2_000, "$millis ms")
    }

    @Test
    fun aCancelledConnectDoesNotWaitForItsLookup() = runBlocking {
        val release = CountDownLatch(1)
        val factory = TcpConnection.factory(30_000, 30_000) { release.await(5, TimeUnit.SECONDS); throw UnknownHostException(it) }
        val started = System.nanoTime()
        assertNull(withTimeoutOrNull(300) { factory.connect("dc.example", 443) })
        val millis = (System.nanoTime() - started) / 1_000_000
        release.countDown()
        assertTrue(millis < 2_000, "$millis ms")
    }

    @Test
    fun anIpLiteralIsNotLookedUp() = runBlocking {
        val lookups = AtomicInteger()
        ServerSocket(0, 50, InetAddress.getLoopbackAddress()).use { listener ->
            val factory = TcpConnection.factory(5_000, 30_000) { lookups.incrementAndGet(); InetAddress.getByName(it) }
            factory.connect("127.0.0.1", listener.localPort).close()
        }
        assertEquals(0, lookups.get())
    }
}
