package cn.ellerotta.ktproto.transport

import cn.ellerotta.ktproto.crypto.AesCtr
import cn.ellerotta.ktproto.crypto.SecureRandomSource
import cn.ellerotta.ktproto.crypto.sha256
import cn.ellerotta.ktproto.testing.FakeSocks5Proxy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.lang.management.ManagementFactory
import java.net.InetAddress
import java.net.ServerSocket
import java.util.Base64
import kotlin.math.abs
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** socks5 and mtproxy (plain, `dd`, `ee` fake tls) connections over loopback, with the proxies' side played here */
class ProxyTransportTest {
    private val random = SecureRandomSource()
    private val threads = ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean
    private val key = ByteArray(16) { it.toByte() }
    private val keyHex = key.joinToString("") { "%02x".format(it) }

    @Test
    fun socks5RelaysTheTransportToItsTarget() = runBlocking {
        withTimeout(30_000) {
            ServerSocket(0, 50, InetAddress.getLoopbackAddress()).use { target ->
                FakeSocks5Proxy().use { proxy ->
                    val server = echoServer(target)
                    val options = TransportOptions(proxy = TransportProxy.Socks5("127.0.0.1", proxy.port))
                    val client = MtProtoTransport.connect("127.0.0.1", target.localPort, options, TcpConnection.factory(), random)
                    exchange(client)
                    server.await().close()
                    assertEquals(listOf("127.0.0.1:${target.localPort}"), proxy.connects)
                }
            }
        }
    }

    @Test
    fun socks5SendsTheUsernameAndPasswordAndFailsOnWrongOnes() = runBlocking {
        withTimeout(30_000) {
            ServerSocket(0, 50, InetAddress.getLoopbackAddress()).use { target ->
                FakeSocks5Proxy("user", "pass").use { proxy ->
                    val server = echoServer(target)
                    val right = TransportOptions(proxy = TransportProxy.Socks5("127.0.0.1", proxy.port, "user", "pass"))
                    exchange(MtProtoTransport.connect("127.0.0.1", target.localPort, right, TcpConnection.factory(), random))
                    server.await().close()
                    val wrong = TransportOptions(proxy = TransportProxy.Socks5("127.0.0.1", proxy.port, "user", "nope"))
                    assertFailsWith<TransportClosedException> {
                        MtProtoTransport.connect("127.0.0.1", target.localPort, wrong, TcpConnection.factory(), random)
                    }
                    assertEquals(1, proxy.refused)
                }
            }
        }
    }

    @Test
    fun socks5ConnectRequestsCarryIpAddressesAsTheyAreAndNamesForTheProxy() {
        assertContentEquals(byteArrayOf(5, 1, 0, 1, 149.toByte(), 154.toByte(), 167.toByte(), 50, 1, 187.toByte()), connectRequest("149.154.167.50", 443))
        assertContentEquals(byteArrayOf(5, 1, 0, 3, 7) + "a.b.com".toByteArray() + byteArrayOf(0, 80), connectRequest("a.b.com", 80))
        val v6 = connectRequest("2001:db8::1", 443)
        assertEquals(4, v6[3].toInt())
        assertEquals(4 + 16 + 2, v6.size)
        assertEquals(1, v6[19].toInt())
    }

    @Test
    fun aSocks5HostWithAColonThatIsNoIpv6LiteralIsNotResolvedHere() {
        // security review 11-18, L11: InetAddress would ask the local resolver, outside the proxy
        for (host in listOf("dc2.evil.example:443", "evil:example", "[evil:example]", "fe80::1%en0")) {
            assertFailsWith<TransportClosedException>(host) { connectRequest(host, 443) }
        }
        // an ipv4-mapped literal goes as the ipv4 address it is
        assertContentEquals(byteArrayOf(5, 1, 0, 1, 1, 2, 3, 4, 1, 187.toByte()), connectRequest("[::ffff:1.2.3.4]", 443))
    }

    @Test
    fun secretsParseFromHexAndBase64url() {
        val plain = assertNotNull(MtProxySecret.parse(keyHex))
        assertContentEquals(key, plain.key)
        assertFalse(plain.padded)
        assertNull(plain.domain)

        val dd = assertNotNull(MtProxySecret.parse("dd$keyHex"))
        assertContentEquals(key, dd.key)
        assertTrue(dd.padded)

        val domainHex = "example.com".toByteArray().joinToString("") { "%02x".format(it) }
        val ee = assertNotNull(MtProxySecret.parse("ee$keyHex$domainHex"))
        assertContentEquals(key, ee.key)
        assertTrue(ee.padded)
        assertEquals("example.com", ee.domain)

        val base64 = Base64.getUrlEncoder().withoutPadding().encodeToString(byteArrayOf(0xee.toByte()) + key + "example.com".toByteArray())
        assertEquals("example.com", MtProxySecret.parse(base64)?.domain)

        assertNull(MtProxySecret.parse(""))
        assertNull(MtProxySecret.parse("00ff"))
        assertNull(MtProxySecret.parse("aa$keyHex"))
        assertNull(MtProxySecret.parse("not a secret!"))
    }

    @Test
    fun ddSecretObfuscatesWithTheKeyAndNamesTheDc() = runBlocking {
        withTimeout(30_000) {
            ServerSocket(0, 50, InetAddress.getLoopbackAddress()).use { listener ->
                coroutineScope {
                    val server = async(Dispatchers.IO) {
                        val recording = Recording(TcpConnection.wrap(listener.accept()))
                        val (obfuscated, tag) = ObfuscatedConnection.accept(recording, key)
                        assertContentEquals(ByteArray(4) { 0xdd.toByte() }, tag)
                        val init = recording.first
                        val plainInit = AesCtr(sha256(init.copyOfRange(8, 40), key), init.copyOfRange(40, 56)).process(init)
                        val dc = ((plainInit[60].toInt() and 0xff) or (plainInit[61].toInt() shl 8)).toShort()
                        assertEquals((-10002).toShort(), dc)
                        echo(MtProtoTransport.wrap(obfuscated, TransportCodec.PaddedIntermediate(random)))
                    }
                    val options = TransportOptions(proxy = TransportProxy.MtProxy("127.0.0.1", listener.localPort, "dd$keyHex"))
                    val client = MtProtoTransport.connect("149.154.167.40", 443, options, TcpConnection.factory(), random, dcId = -10002)
                    assertEquals(TransportProtocol.PaddedIntermediate, client.protocol)
                    exchange(client)
                    server.await().close()
                }
            }
        }
    }

    @Test
    fun eeSecretSpeaksFakeTlsSignedWithTheKey() = runBlocking {
        withTimeout(30_000) {
            ServerSocket(0, 50, InetAddress.getLoopbackAddress()).use { listener ->
                coroutineScope {
                    val server = async(Dispatchers.IO) {
                        val raw = TcpConnection.wrap(listener.accept())
                        val digest = acceptHello(raw, "example.com")
                        raw.write(serverAnswer(digest, signed = true))
                        val (obfuscated, tag) = ObfuscatedConnection.accept(ServerTls(raw), key)
                        assertContentEquals(ByteArray(4) { 0xdd.toByte() }, tag)
                        echo(MtProtoTransport.wrap(obfuscated, TransportCodec.PaddedIntermediate(random)))
                    }
                    val domain = "example.com".toByteArray().joinToString("") { "%02x".format(it) }
                    val options = TransportOptions(proxy = TransportProxy.MtProxy("127.0.0.1", listener.localPort, "ee$keyHex$domain"))
                    exchange(MtProtoTransport.connect("149.154.167.40", 443, options, TcpConnection.factory(), random, dcId = 2))
                    server.await().close()
                }
            }
        }
    }

    @Test
    fun eeSecretRejectsAnAnswerNotSignedWithTheKey() = runBlocking {
        withTimeout(30_000) {
            ServerSocket(0, 50, InetAddress.getLoopbackAddress()).use { listener ->
                coroutineScope {
                    val server = async(Dispatchers.IO) {
                        val raw = TcpConnection.wrap(listener.accept())
                        raw.write(serverAnswer(acceptHello(raw, "example.com"), signed = false))
                        raw
                    }
                    val domain = "example.com".toByteArray().joinToString("") { "%02x".format(it) }
                    val options = TransportOptions(proxy = TransportProxy.MtProxy("127.0.0.1", listener.localPort, "ee$keyHex$domain"))
                    val error = assertFailsWith<TransportClosedException> {
                        MtProtoTransport.connect("149.154.167.40", 443, options, TcpConnection.factory(), random, dcId = 2)
                    }
                    assertTrue("secret" in error.message.orEmpty())
                    server.await().close()
                }
            }
        }
    }

    @Test
    fun aStalledProxyHandshakeEndsAtTheDeadline() = runBlocking {
        val domain = "example.com".toByteArray().joinToString("") { "%02x".format(it) }
        val proxies = listOf<(Int) -> TransportProxy>(
            { TransportProxy.Socks5("127.0.0.1", it) },
            { TransportProxy.MtProxy("127.0.0.1", it, "ee$keyHex$domain") },
        )
        for (proxy in proxies) {
            tarpit { port ->
                val options = TransportOptions(proxy = proxy(port))
                val started = System.nanoTime()
                val error = assertFailsWith<TransportClosedException> {
                    MtProtoTransport.connect("149.154.167.40", 443, options, TcpConnection.factory(), random, dcId = 2, handshakeTimeoutMillis = 500)
                }
                val millis = (System.nanoTime() - started) / 1_000_000
                // the socks5 reply or the tls server hello was awaited until the proxy closed (10 s)
                assertTrue("within 500 ms" in error.message.orEmpty(), error.message)
                assertTrue(millis < 3_000, "${options.proxy}: $millis ms")
            }
        }
    }

    @Test
    fun fakeTlsDoesNotAllocateTheLengthAFrameAnnounces() = runBlocking {
        // an application data record of 4 bytes, then the stream ends
        val record = byteArrayOf(0x17, 0x03, 0x03, 0x00, 0x04, 1, 2, 3, 4)
        suspend fun allocatedByAShortFrame(): Long {
            val wire = Scripted { hello -> serverAnswer(hello.copyOfRange(11, 43), signed = true) + record }
            val tls = FakeTlsConnection.open(wire, key, "example.com", random, (System.currentTimeMillis() / 1000).toInt())
            val before = threads.currentThreadAllocatedBytes
            // the frame header in front, decrypted by the obfuscation, announced MAX_PACKET_SIZE
            assertFailsWith<TransportClosedException> { tls.readExactly(MAX_PACKET_SIZE) }
            return threads.currentThreadAllocatedBytes - before
        }
        // the first round loads the classes
        allocatedByAShortFrame()
        val allocated = allocatedByAShortFrame()
        // 16 mib used to be allocated before the first record
        assertTrue(allocated < 256 * 1024, "$allocated bytes for 4 bytes of a frame announced as 16 mib")
    }

    @Test
    fun clientHelloLooksLikeTelegramAndroidsWithTheDomainAndAValidLength() {
        val hello = FakeTlsConnection.clientHello("example.com", random)
        assertContentEquals(byteArrayOf(0x16, 0x03, 0x01), hello.copyOfRange(0, 3))
        assertEquals(hello.size - 5, ((hello[3].toInt() and 0xff) shl 8) or (hello[4].toInt() and 0xff))
        assertEquals(0x01, hello[5].toInt())
        assertContentEquals(ByteArray(32), hello.copyOfRange(11, 43))
        assertTrue(hello.size > 517)
        assertTrue(indexOf(hello, "example.com".toByteArray()) > 0)
        repeat(4) { assertEquals(0, FakeTlsConnection.x25519Key(random)[31].toInt() and 0x80) }
    }

    /** reads the client hello, checks its signature and time, returns its 32 byte digest */
    private suspend fun acceptHello(raw: Connection, domain: String): ByteArray {
        val head = raw.readExactly(5)
        assertContentEquals(byteArrayOf(0x16, 0x03, 0x01), head.copyOfRange(0, 3))
        val hello = head + raw.readExactly(((head[3].toInt() and 0xff) shl 8) or (head[4].toInt() and 0xff))
        assertTrue(indexOf(hello, domain.toByteArray()) > 0)
        val digest = hello.copyOfRange(11, 43)
        hello.fill(0, 11, 43)
        val expected = FakeTlsConnection.hmac(key, hello)
        assertContentEquals(expected.copyOf(28), digest.copyOf(28))
        var time = 0
        for (i in 0 until 4) time = time or (((expected[28 + i].toInt() xor digest[28 + i].toInt()) and 0xff) shl (8 * i))
        assertTrue(abs(time - System.currentTimeMillis() / 1000) < 60)
        return digest
    }

    // a server hello record, the change cipher spec and some application data, signed over the client's digest
    private fun serverAnswer(digest: ByteArray, signed: Boolean): ByteArray {
        val serverHello = byteArrayOf(0x16, 0x03, 0x03, 0x00, 0x7a) + Random.nextBytes(0x7a)
        val answer = serverHello + byteArrayOf(0x14, 0x03, 0x03, 0x00, 0x01, 0x01, 0x17, 0x03, 0x03, 0x00, 0x20) + Random.nextBytes(0x20)
        answer.fill(0, 11, 43)
        val signature = if (signed) FakeTlsConnection.hmac(key, digest + answer) else Random.nextBytes(32)
        signature.copyInto(answer, 11)
        return answer
    }

    /** the target behind a proxy: accepts one transport and answers its frame */
    private fun CoroutineScope.echoServer(target: ServerSocket): Deferred<MtProtoTransport> =
        async(Dispatchers.IO) { echo(MtProtoTransport.accept(TcpConnection.wrap(target.accept()), random)) }

    /** answers one frame with its first 64 bytes reversed */
    private suspend fun echo(transport: MtProtoTransport): MtProtoTransport {
        val packet = transport.receive()
        assertIs<TransportPacket.Payload>(packet)
        transport.send(packet.bytes.copyOfRange(0, 64).reversedArray())
        return transport
    }

    /** sends a frame and expects it back reversed, then closes */
    private suspend fun exchange(client: MtProtoTransport) {
        val payload = Random.nextBytes(64)
        client.send(payload)
        val reply = client.receive()
        assertIs<TransportPacket.Payload>(reply)
        assertContentEquals(payload.reversedArray(), reply.bytes.copyOfRange(0, 64))
        client.close()
    }

    private fun indexOf(bytes: ByteArray, part: ByteArray): Int =
        (0..bytes.size - part.size).firstOrNull { at -> part.indices.all { bytes[at + it] == part[it] } } ?: -1

    /** keeps the first 64 bytes read, the obfuscation's init */
    private class Recording(private val inner: Connection) : Connection {
        var first = ByteArray(0)

        override suspend fun write(bytes: ByteArray) = inner.write(bytes)

        override suspend fun readExactly(count: Int): ByteArray = inner.readExactly(count).also { if (first.size < 64) first += it }

        override fun close() = inner.close()
    }

    /** a connection in memory: the bytes to read come from [answer], called with what was written once the first read finds none */
    private class Scripted(private val answer: (written: ByteArray) -> ByteArray) : Connection {
        private var written = ByteArray(0)
        private var input: ByteArray? = null
        private var position = 0

        override suspend fun write(bytes: ByteArray) {
            written += bytes
        }

        override suspend fun readExactly(count: Int): ByteArray {
            val bytes = input ?: answer(written).also { input = it }
            if (bytes.size - position < count) throw TransportClosedException("${bytes.size - position} of $count bytes left")
            position += count
            return bytes.copyOfRange(position - count, position)
        }

        override fun close() = Unit
    }

    /** the proxy's side of fake tls after the hello: the client's change cipher spec dropped, application data records unwrapped and wrapped */
    private class ServerTls(private val inner: Connection) : Connection {
        private var record = ByteArray(0)
        private var position = 0

        override suspend fun write(bytes: ByteArray) {
            inner.write(byteArrayOf(0x17, 0x03, 0x03, (bytes.size shr 8).toByte(), bytes.size.toByte()) + bytes)
        }

        override suspend fun readExactly(count: Int): ByteArray {
            val out = ByteArray(count)
            var filled = 0
            while (filled < count) {
                if (position == record.size) {
                    val header = inner.readExactly(5)
                    val body = inner.readExactly(((header[3].toInt() and 0xff) shl 8) or (header[4].toInt() and 0xff))
                    if (header[0] == 0x14.toByte()) continue
                    assertEquals(0x17, header[0].toInt())
                    record = body
                    position = 0
                }
                val take = minOf(count - filled, record.size - position)
                record.copyInto(out, filled, position, position + take)
                position += take
                filled += take
            }
            return out
        }

        override fun close() = inner.close()
    }
}
