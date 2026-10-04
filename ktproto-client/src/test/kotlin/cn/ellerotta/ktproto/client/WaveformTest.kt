package cn.ellerotta.ktproto.client

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals

class WaveformTest {
    @Test
    fun packsFiveBitsLeastSignificantFirst() {
        // 1 at bits 0-4, 2 at bits 5-9, ...: 1 | 2 << 5 | 3 << 10 | ... | 8 << 35, little endian
        val packed = encodeWaveform(intArrayOf(1, 2, 3, 4, 5, 6, 7, 8))
        assertContentEquals(byteArrayOf(0x41, 0x0c, 0x52, 0xcc.toByte(), 0x41), packed)
        // a sample across a byte boundary: 31 at bits 10-14 is 0b01111100 in the second byte
        assertContentEquals(byteArrayOf(0x1f, 0x7c), encodeWaveform(intArrayOf(31, 0, 31)))
        assertContentEquals(intArrayOf(1, 2, 3, 4, 5, 6, 7, 8), decodeWaveform(packed))
    }

    @Test
    fun hundredSamplesRoundTripIn63Bytes() {
        val samples = IntArray(100) { Random(it).nextInt(32) }
        val packed = encodeWaveform(samples)
        assertEquals(63, packed.size)
        assertContentEquals(samples, decodeWaveform(packed))
    }

    @Test
    fun clampsAndReadsPaddingAsSamples() {
        assertContentEquals(intArrayOf(0, 31, 0), decodeWaveform(encodeWaveform(intArrayOf(-3, 40))))
        assertContentEquals(IntArray(0), decodeWaveform(ByteArray(0)))
        assertContentEquals(ByteArray(0), encodeWaveform(IntArray(0)))
    }
}
