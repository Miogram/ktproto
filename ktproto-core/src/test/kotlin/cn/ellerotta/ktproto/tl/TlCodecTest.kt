package cn.ellerotta.ktproto.tl

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TlCodecTest {
    private fun hex(s: String): ByteArray = s.replace(" ", "").hexToByteArray()

    @Test
    fun intsAreLittleEndian() {
        val w = TlWriter()
        w.writeInt(0x01020304)
        w.writeInt(-1)
        assertContentEquals(hex("04030201 ffffffff"), w.toByteArray())
        val r = TlReader(w.toByteArray())
        assertEquals(0x01020304, r.readInt())
        assertEquals(-1, r.readInt())
        assertEquals(0, r.remaining)
    }

    @Test
    fun longAndDoubleRoundTrip() {
        val values = listOf(0L, 1L, -1L, Long.MIN_VALUE, Long.MAX_VALUE, 0x6A467061_0004F478L)
        val w = TlWriter()
        values.forEach(w::writeLong)
        w.writeDouble(3.25)
        w.writeDouble(-0.0)
        val r = TlReader(w.toByteArray())
        values.forEach { assertEquals(it, r.readLong()) }
        assertEquals(3.25, r.readDouble())
        assertEquals((-0.0).toRawBits(), r.readDouble().toRawBits())
    }

    @Test
    fun longMatchesDocsMessageId() {
        // message_id 78F404006170466A from https://core.telegram.org/mtproto/samples-auth_key
        val r = TlReader(hex("78F404006170466A"))
        assertEquals(0x6A467061_0004F478L, r.readLong())
    }

    @Test
    fun bytesLengthBoundaries() {
        for (length in listOf(0, 1, 2, 3, 4, 252, 253, 254, 255, 256, 1000, 65536, 100_003)) {
            val data = Random(length).nextBytes(length)
            val w = TlWriter()
            w.writeBytes(data)
            val encoded = w.toByteArray()
            assertEquals(0, encoded.size % 4, "length $length must be padded to 4")
            val header = if (length <= 253) 1 else 4
            assertEquals((header + length + 3) / 4 * 4, encoded.size)
            if (length <= 253) {
                assertEquals(length, encoded[0].toInt() and 0xFF)
            } else {
                assertEquals(254, encoded[0].toInt() and 0xFF)
            }
            // padding bytes are zero
            for (i in header + length until encoded.size) assertEquals(0, encoded[i].toInt())
            val r = TlReader(encoded)
            assertContentEquals(data, r.readBytes())
            assertEquals(0, r.remaining)
        }
    }

    @Test
    fun stringIsUtf8() {
        val text = "Привет, 世界 😀"
        val w = TlWriter()
        w.writeString(text)
        assertEquals(text, TlReader(w.toByteArray()).readString())
    }

    @Test
    fun boolAndVector() {
        val w = TlWriter()
        w.writeBool(true)
        w.writeBool(false)
        w.writeVector(listOf(1L, 2L, 3L)) { writeLong(it) }
        w.writeBareVector(listOf("a", "bc")) { writeString(it) }
        val r = TlReader(w.toByteArray())
        assertTrue(r.readBool())
        assertFalse(r.readBool())
        assertEquals(listOf(1L, 2L, 3L), r.readVector { readLong() })
        assertEquals(listOf("a", "bc"), r.readBareVector { readString() })
        assertEquals(0, r.remaining)
    }

    @Test
    fun int128AndInt256() {
        val a = Random(1).nextBytes(16)
        val b = Random(2).nextBytes(32)
        val w = TlWriter()
        w.writeInt128(a)
        w.writeInt256(b)
        val r = TlReader(w.toByteArray())
        assertContentEquals(a, r.readInt128())
        assertContentEquals(b, r.readInt256())
        assertFailsWith<IllegalArgumentException> { w.writeInt128(ByteArray(15)) }
    }

    @Test
    fun resPqGoldenSample() {
        // Body of the resPQ answer from https://core.telegram.org/mtproto/samples-auth_key
        val body = hex(
            "63241605 51A1143FC7A3666BE4BE54D6890A02DC 63248F6748214EAB8A2F4CC876E11974" +
                "082E9CDB98C80CDA4B000000 15C4B51C 03000000 85FD64DE851D9DD0" +
                "A5B7F709355FC30B 216BE86C022BB4C3",
        )
        val r = TlReader(body)
        assertEquals(0x05162463, r.readInt())
        assertContentEquals(hex("51A1143FC7A3666BE4BE54D6890A02DC"), r.readInt128())
        assertContentEquals(hex("63248F6748214EAB8A2F4CC876E11974"), r.readInt128())
        val pq = r.readBytes()
        assertEquals(3358800871349344843L, java.math.BigInteger(1, pq).toLong())
        val fingerprints = r.readVector { readLong() }
        assertEquals(3, fingerprints.size)
        assertEquals(0xD09D1D85DE64FD85uL.toLong(), fingerprints[0])
        assertEquals(0, r.remaining)

        // Re-encoding gives the same bytes.
        val w = TlWriter()
        w.writeInt(0x05162463)
        w.writeInt128(hex("51A1143FC7A3666BE4BE54D6890A02DC"))
        w.writeInt128(hex("63248F6748214EAB8A2F4CC876E11974"))
        w.writeBytes(pq)
        w.writeVector(fingerprints) { writeLong(it) }
        assertContentEquals(body, w.toByteArray())
    }

    @Test
    fun truncatedInputIsRejected() {
        assertFailsWith<TlDecodeException> { TlReader(ByteArray(3)).readInt() }
        assertFailsWith<TlDecodeException> { TlReader(byteArrayOf(10, 1, 2)).readBytes() }
        assertFailsWith<TlDecodeException> { TlReader(byteArrayOf(254.toByte(), 0, 1, 0)).readBytes() }
        assertFailsWith<TlDecodeException> { TlReader(byteArrayOf(255.toByte(), 0, 0, 0)).readBytes() }
        // vector claiming more elements than bytes available
        val w = TlWriter()
        w.writeInt(TlConstants.VECTOR)
        w.writeInt(1_000_000)
        assertFailsWith<TlDecodeException> { TlReader(w.toByteArray()).readVector { readInt() } }
        assertFailsWith<TlDecodeException> { TlReader(hex("00000000")).readBool() }
    }

    @Test
    fun readerRespectsOffsetAndLimit() {
        val data = hex("01000000 02000000 03000000")
        val r = TlReader(data, 4, 8)
        assertEquals(2, r.readInt())
        assertFailsWith<TlDecodeException> { r.readInt() }
        assertFailsWith<IllegalArgumentException> { TlReader(data, 8, 4) }
    }

    @Test
    fun setIntPatchesWrittenData() {
        val w = TlWriter()
        w.writeInt(0)
        w.writeInt(7)
        w.setInt(0, 5)
        val r = TlReader(w.toByteArray())
        assertEquals(5, r.readInt())
        assertEquals(7, r.readInt())
    }

    @Test
    fun writerGrows() {
        val w = TlWriter(1)
        repeat(10_000) { w.writeInt(it) }
        assertEquals(40_000, w.size)
        val r = TlReader(w.toByteArray())
        repeat(10_000) { assertEquals(it, r.readInt()) }
    }
}
