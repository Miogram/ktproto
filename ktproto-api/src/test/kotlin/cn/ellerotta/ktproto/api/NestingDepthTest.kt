package cn.ellerotta.ktproto.api

import cn.ellerotta.ktproto.api.types.JsonArray
import cn.ellerotta.ktproto.api.types.PageBlockParagraph
import cn.ellerotta.ktproto.api.types.TextBold
import cn.ellerotta.ktproto.api.types.TextPlain
import cn.ellerotta.ktproto.api.types.TypeJSONValue
import cn.ellerotta.ktproto.api.types.TypePageBlock
import cn.ellerotta.ktproto.api.types.TypeRichText
import cn.ellerotta.ktproto.tl.MAX_TL_NESTING
import cn.ellerotta.ktproto.tl.TlConstants
import cn.ellerotta.ktproto.tl.TlDecodeException
import cn.ellerotta.ktproto.tl.TlReader
import cn.ellerotta.ktproto.tl.TlWriter
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** recursive types nested by a hostile server fail to decode instead of overflowing the stack */
class NestingDepthTest {
    /** `textBold` [levels] times around `textPlain "x"` */
    private fun boldText(levels: Int): ByteArray {
        val w = TlWriter()
        repeat(levels) { w.writeInt(TextBold.CONSTRUCTOR_ID) }
        w.writeInt(TextPlain.CONSTRUCTOR_ID)
        w.writeString("x")
        return w.toByteArray()
    }

    @Test
    fun formattedTextUpToTheLimitDecodes() {
        // textPlain is one level itself
        val text = TypeRichText.decode(TlReader(boldText(MAX_TL_NESTING - 1)))
        var depth = 0
        var inner = text
        while (inner is TextBold) {
            depth++
            inner = inner.text
        }
        assertEquals(MAX_TL_NESTING - 1, depth)
        assertEquals(TextPlain("x"), inner)
    }

    @Test
    fun deeperTextFailsToDecode() {
        assertFailsWith<TlDecodeException> { TypeRichText.decode(TlReader(boldText(MAX_TL_NESTING))) }
        // a million levels: 4 mb that used to end in a StackOverflowError
        val e = assertFailsWith<TlDecodeException> { TypeRichText.decode(TlReader(boldText(1_000_000))) }
        assertTrue(e.message!!.contains("nested deeper"), e.message)
    }

    @Test
    fun theDepthIsCountedPerValueNotPerReader() {
        // two values side by side, each close to the limit
        val w = TlWriter()
        w.writeRaw(boldText(MAX_TL_NESTING - 1))
        w.writeRaw(boldText(MAX_TL_NESTING - 1))
        val reader = TlReader(w.toByteArray())
        TypeRichText.decode(reader)
        TypeRichText.decode(reader)
        assertEquals(0, reader.remaining)
    }

    @Test
    fun nestedJsonAndPageBlocksFailToDecode() {
        val json = TlWriter()
        repeat(100_000) {
            json.writeInt(JsonArray.CONSTRUCTOR_ID)
            json.writeInt(TlConstants.VECTOR)
            json.writeInt(1)
        }
        json.writeInt(JsonArray.CONSTRUCTOR_ID)
        json.writeInt(TlConstants.VECTOR)
        json.writeInt(0)
        assertFailsWith<TlDecodeException> { TypeJSONValue.decode(TlReader(json.toByteArray())) }

        val block = TlWriter()
        block.writeInt(PageBlockParagraph.CONSTRUCTOR_ID)
        block.writeRaw(boldText(1_000_000))
        assertFailsWith<TlDecodeException> { TypePageBlock.decode(TlReader(block.toByteArray())) }
    }
}
