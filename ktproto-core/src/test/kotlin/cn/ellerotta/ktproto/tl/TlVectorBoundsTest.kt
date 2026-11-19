package cn.ellerotta.ktproto.tl

import java.lang.management.ManagementFactory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** a vector's count costs no memory before its elements arrive (security review 10-11, M2) */
class TlVectorBoundsTest {
    private val threads = ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean

    // bytes this thread allocated while running block
    private fun allocatedBy(block: () -> Unit): Long {
        val before = threads.currentThreadAllocatedBytes
        block()
        return threads.currentThreadAllocatedBytes - before
    }

    private fun frame(count: Int, fill: Byte): ByteArray = ByteArray(FRAME).also {
        it.fill(fill)
        it[0] = count.toByte()
        it[1] = (count shr 8).toByte()
        it[2] = (count shr 16).toByte()
        it[3] = (count shr 24).toByte()
    }

    @Test
    fun aCountOverAQuarterOfTheBytesLeftIsRefusedBeforeAnyAllocation() {
        // the review's reproduction: 16 mib of 0x5a announcing 16777212 longs, an OutOfMemoryError in a 128 mib heap
        val bytes = frame(FRAME - 4, 0x5a)
        var error: TlDecodeException? = null
        val allocated = allocatedBy { error = assertFailsWith<TlDecodeException> { TlReader(bytes).readBareVector { readLong() } } }
        assertEquals("invalid vector size ${FRAME - 4} with ${FRAME - 4} bytes left", error?.message)
        assertTrue(allocated < 1 shl 20, "allocated $allocated bytes")
    }

    @Test
    fun aCountTheBytesAllowWithFewElementsPresizesLittle() {
        // as many ints as fit, but the third element is no Bool: ArrayList(count) used to cost 16 mib here
        val count = (FRAME - 4) / 4
        val bytes = frame(count, 0)
        val w = TlWriter()
        w.writeInt(TlConstants.BOOL_TRUE)
        w.writeInt(TlConstants.BOOL_TRUE)
        w.toByteArray().copyInto(bytes, 4)
        val allocated = allocatedBy { assertFailsWith<TlDecodeException> { TlReader(bytes).readBareVector { readBool() } } }
        assertTrue(allocated < 1 shl 20, "allocated $allocated bytes")
    }

    @Test
    fun aRecoverableVectorIsBoundedTheSameWay() {
        val bytes = ByteArray(FRAME)
        val w = TlWriter()
        w.writeInt(TlConstants.VECTOR)
        w.writeInt((FRAME - 8) / 4)
        w.writeInt(TlConstants.BOOL_TRUE)
        w.toByteArray().copyInto(bytes)
        val allocated = allocatedBy {
            assertFailsWith<TlDecodeException> { TlReader(bytes).readRecovering { readVector(BoolDecoder, followedByVector = false) } }
        }
        assertTrue(allocated < 1 shl 20, "allocated $allocated bytes")
        val over = TlWriter().apply {
            writeInt(TlConstants.VECTOR)
            writeInt(3)
            writeInt(TlConstants.BOOL_TRUE)
            writeInt(TlConstants.BOOL_TRUE)
        }.toByteArray()
        assertFailsWith<TlDecodeException> { TlReader(over).readRecovering { readVector(BoolDecoder, followedByVector = false) } }
    }

    @Test
    fun vectorsLongerThanThePresizeStillDecode() {
        val values = List(10_000) { it * 3L }
        val w = TlWriter()
        w.writeInt(TlConstants.VECTOR)
        w.writeInt(values.size)
        values.forEach(w::writeLong)
        assertEquals(values, TlReader(w.toByteArray()).readVector { readLong() })
        assertEquals(emptyList(), TlReader(TlWriter().apply { writeInt(0) }.toByteArray()).readBareVector { readInt() })
    }

    @Test
    fun aValueTakesAtMostAMillionVectorsAndElements() {
        // half a million empty vectors are 4 mib, a list object each; they used to count as no element at all
        val count = MAX_TL_VECTOR_ELEMENTS / 2 + 1
        val many = TlWriter().apply { writeVector(List(count) { 0 }) { writeVector(emptyList<Int>()) { writeInt(it) } } }.toByteArray()
        val e = assertFailsWith<TlDecodeException> { TlReader(many).readVector { readVector { readInt() } } }
        assertTrue("vectors and vector elements" in e.message.orEmpty(), e.message)
        // a vector of a real size still reads
        val ids = TlWriter().apply { writeVector(List(200_000) { it }) { writeInt(it) } }.toByteArray()
        assertEquals(200_000, TlReader(ids).readVector { readInt() }.size)
    }

    private object BoolDecoder : TlRecoverableDecoder<Boolean> {
        override fun decode(reader: TlReader): Boolean = reader.readBool()

        override fun isConstructor(id: Int): Boolean = id == TlConstants.BOOL_TRUE || id == TlConstants.BOOL_FALSE

        override fun undecodable(bytes: ByteArray, unknownConstructorId: Int): Boolean = false
    }

    private companion object {
        const val FRAME = 16 shl 20
    }
}
