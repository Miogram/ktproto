package cn.ellerotta.ktproto.transport

import cn.ellerotta.ktproto.crypto.RandomSource
import cn.ellerotta.ktproto.crypto.SecureRandomSource
import cn.ellerotta.ktproto.testing.PipeConnection
import kotlinx.coroutines.test.runTest
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

class TransportCodecTest {
    private val random = SecureRandomSource()

    private suspend fun roundTrip(codec: TransportCodec, payload: ByteArray): TransportPacket {
        val (a, b) = PipeConnection.pair()
        a.write(codec.encode(payload))
        return codec.read(b)
    }

    @Test
    fun abridgedLengthEncoding() = runTest {
        val codec = TransportCodec.Abridged()
        assertContentEquals(byteArrayOf(0xef.toByte()), codec.header)
        // 126 words still fit in one byte, 127 words need the 0x7f form
        val small = codec.encode(ByteArray(126 * 4))
        assertEquals(126, small[0].toInt())
        assertEquals(1 + 126 * 4, small.size)
        val large = codec.encode(ByteArray(127 * 4))
        assertContentEquals(byteArrayOf(0x7f, 127, 0, 0), large.copyOfRange(0, 4))
        val huge = codec.encode(ByteArray(0x012345 * 4))
        assertContentEquals(byteArrayOf(0x7f, 0x45, 0x23, 0x01), huge.copyOfRange(0, 4))
        // quick ack sets the most significant bit of the length byte
        assertEquals(0x80 or 2, codec.encode(ByteArray(8), quickAck = true)[0].toInt() and 0xFF)
        assertEquals(0xff, codec.encode(ByteArray(127 * 4), quickAck = true)[0].toInt() and 0xFF)
        assertFailsWith<IllegalArgumentException> { codec.encode(ByteArray(5)) }
    }

    @Test
    fun intermediateAndPaddedEncoding() = runTest {
        val intermediate = TransportCodec.Intermediate()
        assertContentEquals(ByteArray(4) { 0xee.toByte() }, intermediate.header)
        assertContentEquals(byteArrayOf(8, 0, 0, 0), intermediate.encode(ByteArray(8)).copyOfRange(0, 4))
        assertContentEquals(byteArrayOf(8, 0, 0, 0x80.toByte()), intermediate.encode(ByteArray(8), true).copyOfRange(0, 4))

        val padded = TransportCodec.PaddedIntermediate(random)
        assertContentEquals(ByteArray(4) { 0xdd.toByte() }, padded.header)
        repeat(50) {
            val frame = padded.encode(ByteArray(40))
            val total = readIntLe(frame)
            assertTrue(total in 40..55, "total $total")
            assertEquals(4 + total, frame.size)
        }
    }

    @Test
    fun roundTripsForAllProtocols() = runTest {
        for (protocol in TransportProtocol.entries) {
            val codec = TransportCodec.of(protocol, random)
            // MTProto payloads are at least 24 bytes long
            for (size in listOf(24, 40, 504, 508, 4096, 100_000)) {
                val payload = Random(size).nextBytes(size)
                val packet = roundTrip(codec, payload)
                assertIs<TransportPacket.Payload>(packet, "$protocol $size")
                if (protocol == TransportProtocol.PaddedIntermediate) {
                    assertContentEquals(payload, packet.bytes.copyOfRange(0, size))
                    assertTrue(packet.bytes.size - size in 0..15)
                } else {
                    assertContentEquals(payload, packet.bytes, "$protocol $size")
                }
            }
        }
    }

    @Test
    fun transportErrorsAreRecognised() = runTest {
        val error = intLe(-404)
        for (protocol in TransportProtocol.entries) {
            val packet = roundTrip(TransportCodec.of(protocol, random), error)
            assertEquals(TransportPacket.Error(-404), packet, protocol.name)
        }
        // a positive 4-byte payload is not an error
        assertIs<TransportPacket.Payload>(roundTrip(TransportCodec.Intermediate(), intLe(5)))
    }

    @Test
    fun quickAcksAreRecognised() = runTest {
        val token = 0x8123_4567.toInt()
        val (a, b) = PipeConnection.pair()
        // abridged: the token is byte-swapped and sent without a length
        a.write(byteArrayOf(0x81.toByte(), 0x23, 0x45, 0x67))
        assertEquals(TransportPacket.QuickAck(token), TransportCodec.Abridged().read(b))
        // intermediate: the token is a little-endian int with the top bit set
        a.write(intLe(token))
        assertEquals(TransportPacket.QuickAck(token), TransportCodec.Intermediate().read(b))
        // padded intermediate: length, 0xffffffff, token, padding
        a.write(intLe(12) + intLe(-1) + intLe(token) + ByteArray(4))
        assertEquals(TransportPacket.QuickAck(token), TransportCodec.PaddedIntermediate(random).read(b))
    }

    @Test
    fun aClientsQuickAckRequestAndTheServersTokenRoundTrip() = runTest {
        val token = 0x8123_4567.toInt()
        for (protocol in TransportProtocol.entries) {
            val codec = TransportCodec.of(protocol, random)
            for (size in listOf(24, 600)) {
                val payload = Random(size).nextBytes(size)
                val (a, b) = PipeConnection.pair()
                a.write(codec.encode(payload, quickAck = true) + codec.encode(payload))
                val asked = codec.readFromClient(b)
                assertTrue(asked.quickAck, protocol.name)
                assertContentEquals(payload, asked.bytes.copyOf(size), protocol.name)
                assertTrue(!codec.readFromClient(b).quickAck, protocol.name)
            }
            val (a, b) = PipeConnection.pair()
            a.write(codec.encodeQuickAck(token))
            assertEquals(TransportPacket.QuickAck(token), codec.read(b), protocol.name)
        }
        // padded intermediate also takes the bare token of intermediate, as tdlib reads both alike
        val (a, b) = PipeConnection.pair()
        a.write(intLe(token))
        assertEquals(TransportPacket.QuickAck(token), TransportCodec.PaddedIntermediate(random).read(b))
    }

    @Test
    fun oversizedFramesAreRejected() = runTest {
        val (a, b) = PipeConnection.pair()
        a.write(intLe(MAX_PACKET_SIZE + 4))
        assertFailsWith<TransportClosedException> { TransportCodec.Intermediate().read(b) }
    }

    @Test
    fun obfuscationInitAvoidsReservedPrefixes() {
        val queue = ArrayDeque(
            listOf(
                ByteArray(64) { 0xef.toByte() }, // first byte 0xef
                intLe(0xeeeeeeee.toInt()) + ByteArray(60) { 1 }, // intermediate tag
                ByteArray(4) { 1 } + ByteArray(4) + ByteArray(56) { 1 }, // zero second int
                ByteArray(64) { 7 }, // valid
            ),
        )
        val scripted = RandomSource { bytes -> queue.removeFirst().copyInto(bytes) }
        val init = ObfuscatedConnection.generateInit(byteArrayOf(1, 2, 3, 4), scripted, dcId = -2)
        assertTrue(queue.isEmpty())
        assertContentEquals(byteArrayOf(1, 2, 3, 4), init.copyOfRange(56, 60))
        assertContentEquals(byteArrayOf(0xfe.toByte(), 0xff.toByte()), init.copyOfRange(60, 62))
    }

    @Test
    fun obfuscatedPipeCarriesTrafficBothWays() = runTest {
        for (secret in listOf(null, ByteArray(16) { it.toByte() })) {
            val (clientRaw, serverRaw) = PipeConnection.pair()
            val client = ObfuscatedConnection.open(clientRaw, ByteArray(4) { 0xdd.toByte() }, random, secret = secret)
            val (server, tag) = ObfuscatedConnection.accept(serverRaw, secret)
            assertContentEquals(ByteArray(4) { 0xdd.toByte() }, tag)
            // the tag is not visible on the wire
            val wire = clientRaw.written.first()
            assertEquals(64, wire.size)
            for (i in 1..3) {
                val up = Random(i).nextBytes(100 * i)
                client.write(up)
                assertContentEquals(up, server.readExactly(up.size))
                val down = Random(-i).nextBytes(37 * i)
                server.write(down)
                assertContentEquals(down, client.readExactly(down.size))
            }
        }
    }
}
