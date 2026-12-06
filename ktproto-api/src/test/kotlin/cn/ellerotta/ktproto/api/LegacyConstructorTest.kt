package cn.ellerotta.ktproto.api

import cn.ellerotta.ktproto.api.functions.messages.SendMessage
import cn.ellerotta.ktproto.api.types.InputPeerSelf
import cn.ellerotta.ktproto.api.types.InputReplyToMessage
import cn.ellerotta.ktproto.api.types.Message
import cn.ellerotta.ktproto.api.types.MessageReplyHeader
import cn.ellerotta.ktproto.api.types.PeerUser
import cn.ellerotta.ktproto.api.types.TypeInputReplyTo
import cn.ellerotta.ktproto.api.types.TypeMessage
import cn.ellerotta.ktproto.api.types.TypeMessageReplyHeader
import cn.ellerotta.ktproto.tl.TlDecodeException
import cn.ellerotta.ktproto.tl.TlReader
import cn.ellerotta.ktproto.tl.TlWriter
import cn.ellerotta.ktproto.tl.decode
import cn.ellerotta.ktproto.tl.toByteArray
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** bytes an app stored at layers 225 to 229 (`schema/legacy.tl`) decode as the current constructors */
class LegacyConstructorTest {
    /** [bytes] with the one 4-aligned occurrence of constructor [from] changed to [to] */
    private fun swapped(bytes: ByteArray, from: Int, to: Int): ByteArray {
        val out = bytes.copyOf()
        val reader = TlReader(bytes)
        val at = ArrayList<Int>()
        while (reader.remaining >= 4) {
            val position = reader.position
            if (reader.readInt() == from) at += position
        }
        assertEquals(1, at.size, "one occurrence of the constructor")
        TlWriter().apply { writeInt(to) }.toByteArray().copyInto(out, at.single())
        return out
    }

    @Test
    fun aReplyHeaderOfLayer229DecodesAsTheCurrentOne() {
        val old = TlWriter().apply {
            writeInt(OLD_REPLY_HEADER)
            writeInt((1 shl 4) or (1 shl 6) or (1 shl 9))
            writeInt(42)
            writeString("quoted")
        }.toByteArray()
        val expected = MessageReplyHeader(quote = true, replyToMsgId = 42, quoteText = "quoted")
        assertEquals(expected, TypeMessageReplyHeader.decode(old))
        assertEquals(expected, MessageReplyHeader.decode(old))
        assertEquals(MessageReplyHeader.CONSTRUCTOR_ID, TlReader(expected.toByteArray()).readInt(), "written back in this layer")
    }

    @Test
    fun aMessageOfLayer229ThatRepliesDecodes() {
        val message = Message(out = true, id = 0, fromId = PeerUser(1), peerId = PeerUser(501), date = 1_700_000_000, message = "a reply", replyTo = MessageReplyHeader(replyToMsgId = 42, replyToTopId = 7))
        val old = swapped(message.toByteArray(), MessageReplyHeader.CONSTRUCTOR_ID, OLD_REPLY_HEADER)
        assertEquals(message, TypeMessage.decode(old))
    }

    @Test
    fun aSendOfLayer229ThatRepliesDecodes() {
        val send = SendMessage(peer = InputPeerSelf, replyTo = InputReplyToMessage(replyToMsgId = 42, topMsgId = 7, quoteText = "q"), message = "a reply", randomId = 5)
        val old = swapped(send.toByteArray(), InputReplyToMessage.CONSTRUCTOR_ID, OLD_INPUT_REPLY_TO)
        assertContentEquals(send.toByteArray(), SendMessage.decode(old).toByteArray())
        assertEquals(send.replyTo, TypeInputReplyTo.decode(swapped(send.replyTo!!.toByteArray(), InputReplyToMessage.CONSTRUCTOR_ID, OLD_INPUT_REPLY_TO)))
    }

    @Test
    fun anOlderIdNotListedStillFails() {
        val old = TlWriter().apply {
            writeInt(0x0badc0de)
            writeInt(0)
        }.toByteArray()
        assertFailsWith<TlDecodeException> { TypeMessageReplyHeader.decode(old) }
    }

    private companion object {
        const val OLD_REPLY_HEADER = 0x1b97dd66
        const val OLD_INPUT_REPLY_TO = 0x3bd4b7c2
    }
}
