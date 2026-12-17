package cn.ellerotta.ktproto.transport

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** the WEB proxy tunnel against a scripted carrier, the relay's side played frame by frame */
class WebProxyTunnelTest {
    private val proxy = TransportProxy.Web("proxy.example.com", "", "000102030405060708090a0b0c0d0e0f")

    /** a carrier whose page and relay the test plays: what the tunnel sends, decoded, and frames handed back */
    private class Script(val bridge: WebProxyBridge, val listener: WebProxyCarrierListener) : WebProxyCarrier {
        private val sent = Channel<WebFrame>(Channel.UNLIMITED)

        @Volatile
        var closed = false

        override fun send(frames: List<ByteArray>) {
            for (frame in frames) WebFrames.decode(frame).forEach { sent.trySend(it) }
        }

        override fun close() {
            closed = true
        }

        fun relay(vararg frames: ByteArray) = listener.onMessage(frames.reduce(ByteArray::plus))

        suspend fun next(): WebFrame = withTimeout(5_000) { sent.receive() }

        fun nothingSent(): Boolean = sent.tryReceive().isFailure

        suspend fun awaitClosed() = withTimeout(5_000) { while (!closed) delay(10) }
    }

    private class Carriers : WebProxyCarriers {
        private val opened = Channel<Script>(Channel.UNLIMITED)
        val openedAt: MutableList<Long> = CopyOnWriteArrayList()

        @Volatile
        var refusal: String? = null

        override suspend fun open(bridge: WebProxyBridge, listener: WebProxyCarrierListener): WebProxyCarrier {
            openedAt += System.nanoTime()
            refusal?.let { throw TransportClosedException(it) }
            return Script(bridge, listener).also { opened.trySend(it) }
        }

        suspend fun next(): Script = withTimeout(5_000) { opened.receive() }
    }

    private fun test(timings: WebProxyTimings = WebProxyTimings(), block: suspend CoroutineScope.(WebProxyTunnel, Carriers) -> Unit) = runBlocking {
        val carriers = Carriers()
        WebProxyTunnel(carriers, timings).use { tunnel -> withTimeout(30_000) { block(tunnel, carriers) } }
    }

    /** a stream through a new carrier to [to]: the tunnel says HELLO, the relay WELCOME, then the stream's OPEN goes out */
    private suspend fun CoroutineScope.welcomed(tunnel: WebProxyTunnel, carriers: Carriers, to: TransportProxy.Web = proxy): Pair<Script, Connection> {
        val opening = async { tunnel.open(to) }
        val script = carriers.next()
        val hello = script.next()
        assertEquals(WebFrames.HELLO, hello.type)
        assertContentEquals(byteArrayOf(1), hello.payload)
        script.relay(WebFrames.encode(WebFrames.WELCOME, 0))
        val stream = opening.await()
        val open = script.next()
        assertEquals(WebFrames.OPEN, open.type)
        return script to stream
    }

    private fun data(stream: Int, vararg bytes: Byte) = WebFrames.encode(WebFrames.DATA, stream, bytes)

    @Test
    fun aStreamOpensAfterTheWelcomeAndCarriesBytesBothWays() = test { tunnel, carriers ->
        val (script, stream) = welcomed(tunnel, carriers)
        assertEquals(WebProxyBridge.of(proxy).url, script.bridge.url)
        assertEquals(WebProxyState.Connected(proxy), tunnel.state.value)

        stream.write(byteArrayOf(1, 2, 3))
        val sent = script.next()
        assertEquals(WebFrames.DATA, sent.type)
        assertEquals(1, sent.streamId)
        assertContentEquals(byteArrayOf(1, 2, 3), sent.payload)

        script.relay(data(1, 4, 5), data(1, 6))
        assertContentEquals(byteArrayOf(4, 5, 6), stream.readExactly(3))
        assertEquals(3, stream.bytesRead)
    }

    @Test
    fun aWriteGoesOutIn64KibChunksWithinTheRelaysCreditAndWaitsForMore() = test { tunnel, carriers ->
        val (script, stream) = welcomed(tunnel, carriers)
        val bytes = Random(1).nextBytes(WebFrames.INITIAL_WINDOW + 100)
        val writing = async { stream.write(bytes) }
        val first = List(WebFrames.INITIAL_WINDOW / WebFrames.MAX_DATA) { script.next() }
        assertTrue(first.all { it.type == WebFrames.DATA && it.payload.size == WebFrames.MAX_DATA })
        delay(200)
        assertFalse(writing.isCompleted, "the 4 MiB of credit are spent")
        assertTrue(script.nothingSent())

        script.relay(WebFrames.window(1, 100))
        val last = script.next()
        assertEquals(100, last.payload.size)
        writing.await()
        assertContentEquals(bytes, (first + last).map { it.payload }.reduce(ByteArray::plus))
    }

    @Test
    fun readsGiveTheRelayItsCreditBackInSteps() = test { tunnel, carriers ->
        val (script, stream) = welcomed(tunnel, carriers)
        val chunk = ByteArray(WebFrames.MAX_DATA) { it.toByte() }
        script.relay(*Array(4) { WebFrames.encode(WebFrames.DATA, 1, chunk) })
        stream.readExactly(128 * 1024)
        assertTrue(script.nothingSent(), "half a step read")
        stream.readExactly(128 * 1024)
        val window = script.next()
        assertEquals(WebFrames.WINDOW, window.type)
        assertEquals(256L * 1024, WebFrames.credit(window))
    }

    @Test
    fun dataPastTheWindowIsAProtocolErrorThatEndsTheCarrier() = test { tunnel, carriers ->
        val (script, stream) = welcomed(tunnel, carriers)
        val chunk = ByteArray(WebFrames.MAX_DATA)
        script.relay(*Array(WebFrames.INITIAL_WINDOW / WebFrames.MAX_DATA) { WebFrames.encode(WebFrames.DATA, 1, chunk) })
        script.relay(data(1, 1))
        val error = assertFailsWith<TransportClosedException> { stream.readExactly(WebFrames.INITIAL_WINDOW + 1) }
        assertTrue("past the window" in error.message.orEmpty(), error.message)
        assertTrue(script.closed)
        assertEquals(WebProxyState.Connecting(proxy), tunnel.state.value)
    }

    @Test
    fun framesForARecentlyClosedStreamAreDroppedAndForAnUnknownOneEndTheCarrier() = test { tunnel, carriers ->
        val (script, stream) = welcomed(tunnel, carriers)
        stream.close()
        val close = script.next()
        assertEquals(WebFrames.CLOSE, close.type)
        assertEquals(1, close.streamId)
        // what the relay had sent before it saw the CLOSE
        script.relay(data(1, 1), WebFrames.window(1, 10), WebFrames.encode(WebFrames.CLOSE, 1))
        val second = tunnel.open(proxy)
        assertEquals(2, script.next().streamId)
        assertFalse(script.closed)

        script.relay(data(9, 1))
        assertFailsWith<TransportClosedException> { second.readExactly(1) }
        assertTrue(script.closed)
    }

    @Test
    fun aPingIsAnsweredWithItsExactToken() = test { tunnel, carriers ->
        val (script, _) = welcomed(tunnel, carriers)
        script.relay(WebFrames.encode(WebFrames.PING, 0, byteArrayOf(7, 8, 9)))
        val pong = script.next()
        assertEquals(WebFrames.PONG, pong.type)
        assertContentEquals(byteArrayOf(7, 8, 9), pong.payload)
    }

    @Test
    fun aRelayCloseEndsOneStreamAndTheOthersGoOn() = test { tunnel, carriers ->
        val (script, first) = welcomed(tunnel, carriers)
        val second = tunnel.open(proxy)
        assertEquals(2, script.next().streamId)
        script.relay(data(1, 1), WebFrames.encode(WebFrames.CLOSE, 1))
        val error = assertFailsWith<TransportClosedException> { first.readExactly(1) }
        assertTrue("closed by the relay" in error.message.orEmpty(), error.message)

        second.write(byteArrayOf(5))
        assertEquals(2, script.next().streamId)
        script.relay(data(2, 6))
        assertContentEquals(byteArrayOf(6), second.readExactly(1))
    }

    @Test
    fun aByeEndsEveryStreamWithItsReason() = test { tunnel, carriers ->
        val (script, stream) = welcomed(tunnel, carriers)
        script.relay(WebFrames.encode(WebFrames.BYE, 0, "maintenance".toByteArray()))
        val error = assertFailsWith<TransportClosedException> { stream.readExactly(1) }
        assertTrue("maintenance" in error.message.orEmpty(), error.message)
        assertTrue(script.closed)
    }

    @Test
    fun aCarrierFailureEndsItsStreams() = test { tunnel, carriers ->
        val (script, stream) = welcomed(tunnel, carriers)
        script.listener.onFailure("the renderer is gone")
        val error = assertFailsWith<TransportClosedException> { stream.write(byteArrayOf(1)) }
        assertTrue("the renderer is gone" in error.message.orEmpty(), error.message)
        assertTrue(script.closed)
    }

    @Test
    fun framesBeforeTheWelcomeFailTheStart() = test { tunnel, carriers ->
        val opening = async { runCatching { tunnel.open(proxy) } }
        val script = carriers.next()
        script.relay(data(1, 1))
        val error = assertIs<TransportClosedException>(opening.await().exceptionOrNull())
        assertTrue("before WELCOME" in error.message.orEmpty(), error.message)
        assertTrue(script.closed)
    }

    @Test
    fun noWelcomeInTimeFailsTheStartAndTheNextOneWaitsTheBackOff() = test(WebProxyTimings(startupMillis = 300, firstRetryMillis = 700)) { tunnel, carriers ->
        val opening = async { runCatching { tunnel.open(proxy) } }
        val first = carriers.next()
        val error = assertIs<TransportClosedException>(opening.await().exceptionOrNull())
        assertTrue("no welcome" in error.message.orEmpty(), error.message)
        val failedAt = System.nanoTime()
        assertTrue(first.closed)
        assertEquals(WebProxyState.Connecting(proxy), tunnel.state.value)

        val again = async { tunnel.open(proxy) }
        val second = carriers.next()
        val waited = (carriers.openedAt[1] - failedAt) / 1_000_000
        assertTrue(waited >= 600, "the second carrier started after $waited ms")
        assertEquals(WebFrames.HELLO, second.next().type)
        second.relay(WebFrames.encode(WebFrames.WELCOME, 0))
        again.await()
        assertEquals(WebProxyState.Connected(proxy), tunnel.state.value)
    }

    @Test
    fun theThirdFailureInARowSaysFailedAndAWelcomeResetsIt() = test(WebProxyTimings(firstRetryMillis = 20, maxRetryMillis = 40)) { tunnel, carriers ->
        carriers.refusal = "the page did not load"
        repeat(2) {
            assertFailsWith<TransportClosedException> { tunnel.open(proxy) }
            assertEquals(WebProxyState.Connecting(proxy), tunnel.state.value)
        }
        assertFailsWith<TransportClosedException> { tunnel.open(proxy) }
        assertEquals(WebProxyState.Failed(proxy, "the page did not load"), tunnel.state.value)

        carriers.refusal = null
        welcomed(tunnel, carriers)
        assertEquals(WebProxyState.Connected(proxy), tunnel.state.value)
    }

    @Test
    fun stopEndsTheCarrierAndItsStreams() = test { tunnel, carriers ->
        val (script, stream) = welcomed(tunnel, carriers)
        tunnel.stop()
        assertTrue(script.closed)
        assertFailsWith<TransportClosedException> { stream.readExactly(1) }
        assertEquals(WebProxyState.Idle, tunnel.state.value)
    }

    @Test
    fun anotherProxyReplacesTheCarrier() = test { tunnel, carriers ->
        val (first, stream) = welcomed(tunnel, carriers)
        val other = TransportProxy.Web("relay.example.org", "app", "dd000102030405060708090a0b0c0d0e0f")
        val (second, _) = welcomed(tunnel, carriers, other)
        assertTrue(first.closed)
        assertEquals(WebProxyBridge.of(other).url, second.bridge.url)
        assertFailsWith<TransportClosedException> { stream.readExactly(1) }
        assertEquals(WebProxyState.Connected(other), tunnel.state.value)
    }

    @Test
    fun aCarrierWithoutStreamsClosesAfterTheIdleTimeAndTheNextStreamStartsAnother() = test(WebProxyTimings(idleMillis = 200)) { tunnel, carriers ->
        val (script, stream) = welcomed(tunnel, carriers)
        stream.close()
        script.awaitClosed()
        assertEquals(WebProxyState.Idle, tunnel.state.value)
        welcomed(tunnel, carriers)
    }
}
