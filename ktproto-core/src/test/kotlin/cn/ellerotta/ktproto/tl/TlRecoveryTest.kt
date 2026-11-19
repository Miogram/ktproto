package cn.ellerotta.ktproto.tl

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class TlRecoveryTest {
    // a tiny schema: `plain#1 x:int = T; nested#2 inner:I = T; inner#3 z:int = I; pair#4 x:int y:int = T;`
    private sealed interface T
    private data class Plain(val x: Int) : T
    private data class Pair(val x: Int, val y: Int) : T
    private data class Nested(val z: Int) : T
    private class Skipped(val bytes: ByteArray, val unknown: Int) : T

    private object TDecoder : TlRecoverableDecoder<T> {
        override fun decode(reader: TlReader): T = when (val id = reader.readInt()) {
            PLAIN -> Plain(reader.readInt())
            NESTED -> {
                reader.expectConstructor(INNER, "I")
                Nested(reader.readInt())
            }
            PAIR -> Pair(reader.readInt(), reader.readInt())
            else -> throw TlDecodeException.unexpectedConstructor(id, "T")
        }

        override fun isConstructor(id: Int): Boolean = id == PLAIN || id == NESTED || id == PAIR

        override fun undecodable(bytes: ByteArray, unknownConstructorId: Int): T = Skipped(bytes, unknownConstructorId)
    }

    private fun TlWriter.plain(x: Int) {
        writeInt(PLAIN)
        writeInt(x)
    }

    // a nested element whose inner object has a constructor of a newer layer with two ints
    private fun TlWriter.unknownNested() {
        writeInt(NESTED)
        writeInt(UNKNOWN)
        writeInt(7)
        writeInt(8)
    }

    private fun vector(count: Int, elements: TlWriter.() -> Unit): TlWriter = TlWriter().apply {
        writeInt(TlConstants.VECTOR)
        writeInt(count)
        elements()
    }

    @Test
    fun outsideReadRecoveringAnUnknownConstructorFails() {
        val bytes = vector(3) { plain(1); unknownNested(); plain(2) }.toByteArray()
        val e = assertFailsWith<TlDecodeException> { TlReader(bytes).readVector(TDecoder, followedByVector = false) }
        assertEquals(UNKNOWN, e.constructorId)
    }

    @Test
    fun theElementBeforeTheNextOneIsReplaced() {
        val bytes = vector(3) { plain(1); unknownNested(); plain(2) }.toByteArray()
        val skips = ArrayList<Triple<Int, Int, Int>>()
        val list = TlReader(bytes).readRecovering({ start, end, id -> skips += Triple(start, end, id) }) { readVector(TDecoder, followedByVector = false) }
        assertEquals(Plain(1), list[0])
        assertEquals(Plain(2), list[2])
        val skipped = list[1] as Skipped
        assertEquals(UNKNOWN, skipped.unknown)
        assertContentEquals(TlWriter().apply { unknownNested() }.toByteArray(), skipped.bytes)
        assertEquals(listOf(Triple(16, 32, UNKNOWN)), skips)
    }

    @Test
    fun aLastElementEndsAtTheLimitOrAtTheNextVector() {
        val atEnd = vector(2) { plain(1); unknownNested() }.toByteArray()
        val list = TlReader(atEnd).readRecovering { readVector(TDecoder, followedByVector = false) }
        assertEquals(Plain(1), list[0])
        assertEquals(UNKNOWN, (list[1] as Skipped).unknown)

        // `pair#9 a:Vector<T> b:Vector<int> = Pair;`
        val pair = vector(2) { plain(1); unknownNested() }.apply { writeVector(listOf(5, 6)) { writeInt(it) } }.toByteArray()
        val (a, b) = TlReader(pair).readRecovering { readVector(TDecoder, followedByVector = true) to readVector { readInt() } }
        assertEquals(Plain(1), a[0])
        assertEquals(16, (a[1] as Skipped).bytes.size)
        assertEquals(listOf(5, 6), b)
    }

    @Test
    fun withoutAnEndThatDecodesTheFirstErrorIsThrown() {
        // the decoder wants the int 7 right before the end, which no end of the last element gives
        val bytes = vector(2) { plain(1); unknownNested() }.apply { writeInt(3) }.toByteArray()
        val e = assertFailsWith<TlDecodeException> {
            TlReader(bytes).readRecovering { readVector(TDecoder, followedByVector = false).also { if (readInt() != 7) throw TlDecodeException("bad count") } }
        }
        assertEquals(UNKNOWN, e.constructorId)
    }

    @Test
    fun aStrictPartOfTheValueIsNotRecovered() {
        val bytes = TlWriter().apply { writeInt(UNKNOWN) }.toByteArray()
        val e = assertFailsWith<TlDecodeException> { TlReader(bytes).readRecovering { TDecoder.decode(this) } }
        assertEquals(UNKNOWN, e.constructorId)
    }

    @Test
    fun anEndThatIsNotTheOnlyOneIsNotTaken() {
        // the unknown element ends with bytes its sender chose, `pair` here: from them `pair(1, 2)` decodes
        // to the limit as well as the real next element `plain(2)` does
        val bytes = vector(3) { plain(1); writeInt(NESTED); writeInt(UNKNOWN); writeInt(PAIR); plain(2) }.toByteArray()
        val e = assertFailsWith<TlDecodeException> { TlReader(bytes).readRecovering { readVector(TDecoder, followedByVector = false) } }
        assertEquals(UNKNOWN, e.constructorId)
    }

    @Test
    fun aLargeValueIsDecodedAFewTimesAtMost() {
        // 4 mib of elements that each hold an unknown constructor: every candidate end fails again further on
        val count = (1 shl 19) - 1
        val bytes = vector(count) { repeat(count) { writeInt(NESTED); writeInt(UNKNOWN) } }.toByteArray()
        var decodes = 0
        assertFailsWith<TlDecodeException> {
            TlReader(bytes).readRecovering {
                decodes++
                readVector(TDecoder, followedByVector = false)
            }
        }
        // 64 mib of re-decoding is 16 attempts of 4 mib, after the first decode; it used to be 256
        assertEquals(17, decodes)
    }

    @Test
    fun theVectorsOfOneReaderHoldAMillionElementsAtMost() {
        // 4 mib of ints behind a gzip of a few kib would cost about 25 bytes each when boxed; each vector counts once too
        val half = MAX_TL_VECTOR_ELEMENTS / 2 - 1
        val bytes = TlWriter().apply { repeat(2) { writeVector(List(half) { 0 }) { writeInt(it) } }; writeVector(emptyList<Int>()) { writeInt(it) } }.toByteArray()
        val reader = TlReader(bytes)
        repeat(2) { assertEquals(half, reader.readVector { readInt() }.size) }
        val e = assertFailsWith<TlDecodeException> { reader.readVector { readInt() } }
        assertEquals("more than $MAX_TL_VECTOR_ELEMENTS vectors and vector elements at ${bytes.size}", e.message)
    }

    private companion object {
        const val PLAIN = 1
        const val NESTED = 2
        const val INNER = 3
        const val PAIR = 4
        const val UNKNOWN = 0x0badc0de
    }
}
