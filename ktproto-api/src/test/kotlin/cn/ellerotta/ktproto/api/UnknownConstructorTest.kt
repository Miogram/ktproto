package cn.ellerotta.ktproto.api

import cn.ellerotta.ktproto.api.types.ChatEmpty
import cn.ellerotta.ktproto.api.types.Message
import cn.ellerotta.ktproto.api.types.MessageMediaContact
import cn.ellerotta.ktproto.api.types.PeerUser
import cn.ellerotta.ktproto.api.types.TypeMessage
import cn.ellerotta.ktproto.api.types.TypeMessageMedia
import cn.ellerotta.ktproto.api.types.TypeUpdate
import cn.ellerotta.ktproto.api.types.TypeUpdates
import cn.ellerotta.ktproto.api.types.UpdateDeleteMessages
import cn.ellerotta.ktproto.api.types.UpdateMessageID
import cn.ellerotta.ktproto.api.types.UpdateNewMessage
import cn.ellerotta.ktproto.api.types.Updates
import cn.ellerotta.ktproto.api.types.UserEmpty
import cn.ellerotta.ktproto.api.types.messages.Messages
import cn.ellerotta.ktproto.api.types.messages.TypeMessages
import cn.ellerotta.ktproto.tl.TlDecodeException
import cn.ellerotta.ktproto.tl.TlReader
import cn.ellerotta.ktproto.tl.TlWriter
import cn.ellerotta.ktproto.tl.toByteArray
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** results of a newer layer: an unknown constructor costs the message or update that holds it */
class UnknownConstructorTest {
    private val contact = MessageMediaContact("+0", "a", "b", "", 7L)

    private fun message(id: Int, media: TypeMessageMedia? = null, out: Boolean = false) =
        Message(id = id, peerId = PeerUser(501), date = 1_700_000_000 + id, message = "text $id", media = media, out = out)

    private fun page(vararg messages: TypeMessage) =
        Messages(messages = messages.toList(), topics = emptyList(), chats = listOf(ChatEmpty(9)), users = listOf(UserEmpty(501), UserEmpty(502)))

    /** [bytes] with the 4-aligned occurrences [which] (all by default) of constructor [from] changed to [UNKNOWN] */
    private fun unknown(bytes: ByteArray, from: Int, which: Set<Int>? = null): ByteArray {
        val out = bytes.copyOf()
        val reader = TlReader(bytes)
        var seen = 0
        while (reader.remaining >= 4) {
            val at = reader.position
            if (reader.readInt() == from) {
                if (which == null || seen in which) TlWriter().apply { writeInt(UNKNOWN) }.toByteArray().copyInto(out, at)
                seen++
            }
        }
        return out
    }

    private fun recovered(bytes: ByteArray): Pair<TypeMessages, List<Pair<Int, Int>>> {
        val skips = ArrayList<Pair<Int, Int>>()
        val result = TlReader(bytes).readRecovering({ start, end, id ->
            assertEquals(UNKNOWN, id)
            skips += start to end
        }) { TypeMessages.decode(this) }
        return result to skips
    }

    @Test
    fun anUnknownMediaCostsOnlyItsMessage() {
        val original = page(message(1), message(2, contact, out = true), message(3))
        val bytes = unknown(original.toByteArray(), MessageMediaContact.CONSTRUCTOR_ID)
        // without recovery the whole page fails, naming the constructor
        assertEquals(UNKNOWN, assertFailsWith<TlDecodeException> { TypeMessages.decode(TlReader(bytes)) }.constructorId)

        val (result, skips) = recovered(bytes)
        assertIs<Messages>(result)
        assertEquals(original.messages[0], result.messages[0])
        assertEquals(original.messages[2], result.messages[2])
        val skipped = assertIs<TypeMessage.Undecodable>(result.messages[1])
        assertEquals(2, skipped.id)
        assertTrue(skipped.out)
        assertEquals(UNKNOWN, skipped.unknownConstructorId)
        assertEquals(Message.CONSTRUCTOR_ID, skipped.constructorId)
        assertEquals(original.users, result.users)
        assertEquals(original.chats, result.chats)
        // the stand-in keeps the bytes, so the result serializes back to what came in
        assertContentEquals(bytes, result.toByteArray())
        assertEquals(1, skips.size)
        assertEquals(skipped.bytes.size, skips[0].second - skips[0].first)
    }

    @Test
    fun aLastMessageEndsWhereTheTopicsStart() {
        val original = page(message(1), message(2, contact))
        val (result, _) = recovered(unknown(original.toByteArray(), MessageMediaContact.CONSTRUCTOR_ID))
        result as Messages
        assertEquals(original.messages[0], result.messages[0])
        assertEquals(2, assertIs<TypeMessage.Undecodable>(result.messages[1]).id)
        assertEquals(original.users, result.users)
    }

    @Test
    fun everyBadMessageOfAPageIsReplaced() {
        val original = page(message(1, contact), message(2), message(3, contact), message(4), message(5, contact))
        val (result, skips) = recovered(unknown(original.toByteArray(), MessageMediaContact.CONSTRUCTOR_ID))
        result as Messages
        assertEquals(listOf(1, 3, 5), result.messages.filterIsInstance<TypeMessage.Undecodable>().map { it.id })
        assertEquals(listOf(original.messages[1], original.messages[3]), result.messages.filterIsInstance<Message>())
        assertEquals(3, skips.size)
    }

    @Test
    fun aMessageConstructorOfANewerLayerHasNoId() {
        val original = page(message(1), message(2), message(3))
        val (result, _) = recovered(unknown(original.toByteArray(), Message.CONSTRUCTOR_ID, setOf(1)))
        result as Messages
        val skipped = assertIs<TypeMessage.Undecodable>(result.messages[1])
        assertEquals(UNKNOWN, skipped.constructorId)
        assertNull(skipped.id)
        assertEquals(original.messages[2], result.messages[2])
    }

    @Test
    fun anUnknownUpdateCostsOnlyItself() {
        val original = Updates(
            updates = listOf(
                UpdateMessageID(1, 11L),
                UpdateDeleteMessages(listOf(5, 6), pts = 10, ptsCount = 2),
                UpdateNewMessage(message(3, contact), pts = 11, ptsCount = 1),
                UpdateMessageID(4, 44L),
            ),
            users = listOf(UserEmpty(501)),
            chats = emptyList(),
            date = 1_700_000_000,
            seq = 0,
        )
        var bytes = unknown(original.toByteArray(), UpdateDeleteMessages.CONSTRUCTOR_ID)
        bytes = unknown(bytes, MessageMediaContact.CONSTRUCTOR_ID)
        val result = TlReader(bytes).readRecovering { TypeUpdates.decode(this) }
        result as Updates
        assertEquals(original.updates[0], result.updates[0])
        assertIs<TypeUpdate.Undecodable>(result.updates[1])
        // a message outside of a vector of messages takes its update with it
        assertIs<TypeUpdate.Undecodable>(result.updates[2])
        assertEquals(original.updates[3], result.updates[3])
        assertEquals(original.users, result.users)
    }

    @Test
    fun anUnknownUserStillFailsThePage() {
        val bytes = unknown(page(message(1)).toByteArray(), UserEmpty.CONSTRUCTOR_ID, setOf(1))
        val e = assertFailsWith<TlDecodeException> { recovered(bytes) }
        assertEquals(UNKNOWN, e.constructorId)
    }

    private companion object {
        const val UNKNOWN = 0x0badc0de
    }
}
