package cn.ellerotta.ktproto.tl

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

/** the shared `equals` and `hashCode` of the generated classes (journal 0265) */
class TlCombinatorTest {
    // r8 merges classes of one shape (fieldless objects, constructors with the same field types) into one class that
    // tells them apart by a hidden id: two constructors are then instances of one java class with no field to tell
    private class Merged(override val constructorId: Int, private val shape: String, private val value: Int? = null) : TlCombinator() {
        override fun serializeBare(writer: TlWriter) {}
        override fun tlFields(): Array<Any?> = if (value == null) arrayOf(shape) else arrayOf("$shape(value", value)
    }

    @Test
    fun twoFieldlessConstructorsOfOneMergedClassAreNotEqual() {
        assertNotEquals<Any>(Merged(0x16bf744e, "SendMessageTypingAction"), Merged(-0x2ae4d4e0, "SendMessageRecordAudioAction"))
        assertEquals<Any>(Merged(0x16bf744e, "SendMessageTypingAction"), Merged(0x16bf744e, "SendMessageTypingAction"))
    }

    @Test
    fun twoConstructorsWithTheSameFieldsOfOneMergedClassAreNotEqual() {
        assertNotEquals<Any>(Merged(1, "A", 5), Merged(2, "B", 5))
        assertEquals<Any>(Merged(1, "A", 5), Merged(1, "A", 5))
        assertNotEquals<Any>(Merged(1, "A", 5), Merged(1, "A", 6))
    }
}
