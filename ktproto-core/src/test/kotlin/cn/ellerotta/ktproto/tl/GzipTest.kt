package cn.ellerotta.ktproto.tl

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame

class GzipTest {
    @Test
    fun gzipRoundTrip() {
        val data = ByteArray(10_000) { (it % 7).toByte() }
        assertContentEquals(data, gunzip(gzip(data)))
    }

    @Test
    fun unwrapGzipPackedObject() {
        val inner = TlWriter().apply {
            writeInt(0x12345678)
            writeString("hello")
        }.toByteArray()
        val reader = TlReader(gzipPacked(inner)).unwrapGzipPacked()
        assertEquals(0x12345678, reader.readInt())
        assertEquals("hello", reader.readString())
        assertEquals(0, reader.remaining)
    }

    @Test
    fun unwrapLeavesPlainObjectAlone() {
        val reader = TlReader(byteArrayOf(1, 0, 0, 0))
        assertSame(reader, reader.unwrapGzipPacked())
    }

    @Test
    fun gunzipLimitIsEnforced() {
        val data = ByteArray(100_000)
        assertFailsWith<TlDecodeException> { gunzip(gzip(data), maxSize = 1000) }
        assertFailsWith<TlDecodeException> { gunzip(byteArrayOf(1, 2, 3)) }
    }

    @Test
    fun decodeRejectsTrailingBytes() {
        val decoder = TlDecoder { it.readInt() }
        assertEquals(5, decoder.decode(byteArrayOf(5, 0, 0, 0)))
        assertFailsWith<TlDecodeException> { decoder.decode(byteArrayOf(5, 0, 0, 0, 0)) }
    }
}
