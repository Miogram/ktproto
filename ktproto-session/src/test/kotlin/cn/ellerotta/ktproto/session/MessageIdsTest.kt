package cn.ellerotta.ktproto.session

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class MessageIdsTest {
    @Test
    fun messageIdsFollowTheRules() {
        var now = 1_700_000_000_123L
        val generator = MessageIdGenerator { now }
        var previous = 0L
        repeat(10_000) {
            val id = generator.next()
            assertEquals(0L, id % 4, "divisible by 4")
            assertTrue(id > previous, "strictly increasing")
            assertNotEquals(0L, id and 0xFFFFFFFFL, "lower 32 bits not empty")
            assertEquals(now / 1000, id ushr 32, "upper 32 bits are the unix time")
            previous = id
            if (it % 100 == 0) now += 7
        }
    }

    @Test
    fun clockGoingBackwardsStillIncreases() {
        var now = 1_700_000_000_000L
        val generator = MessageIdGenerator { now }
        val first = generator.next()
        now -= 5_000
        assertTrue(generator.next() > first)
    }

    @Test
    fun fractionIsEncodedInLowerBits() {
        val generator = MessageIdGenerator { 1_700_000_000_500L }
        val id = generator.next()
        // 0.5 s -> 2^31
        assertEquals(0x80000000L, id and 0xFFFFFFFFL)
    }

    @Test
    fun syncWithServerTime() {
        var now = 1_000_000_000_000L
        val generator = MessageIdGenerator { now }
        assertFalse(generator.synced)
        generator.syncWithServerTime(1_000_000_100L)
        assertTrue(generator.synced)
        assertEquals(100_000L, generator.timeOffsetMillis)
        assertEquals(1_000_000_100L, generator.next() ushr 32)
        generator.syncWithServerMessageId((1_000_000_050L shl 32) or 1L)
        assertEquals(50_000L, generator.timeOffsetMillis)
        now += 1000
        assertEquals(1_000_000_051L, generator.serverTimeSeconds())
    }

    @Test
    fun advanceMovesOnlyForward() {
        val generator = MessageIdGenerator { 1_000_000_000_000L }
        generator.advanceTo((1_000_000_120L shl 32) or 1L)
        assertEquals(120_000L, generator.timeOffsetMillis)
        generator.advanceTo((999_999_000L shl 32) or 1L)
        assertEquals(120_000L, generator.timeOffsetMillis, "an older msg_id does not move the clock back")
        assertFalse(generator.synced, "only a server time or a bad_msg_notification syncs")
    }

    @Test
    fun newSessionFollowsAnOffsetThatMovedBack() {
        val generator = MessageIdGenerator { 1_000_000_000_000L }
        val fast = generator.next()
        generator.syncWithServerTime(1_000_000_000L - 60)
        assertEquals(fast + 4, generator.next(), "within a session ids keep increasing")
        generator.newSession()
        assertEquals(1_000_000_000L - 60, generator.next() ushr 32)
    }

    @Test
    fun seqNoRules() {
        val seq = SeqNoGenerator()
        assertEquals(1, seq.next(contentRelated = true))
        assertEquals(2, seq.next(contentRelated = false))
        assertEquals(3, seq.next(contentRelated = true))
        assertEquals(5, seq.next(contentRelated = true))
        assertEquals(6, seq.next(contentRelated = false))
        assertEquals(6, seq.next(contentRelated = false))
        seq.reset()
        assertEquals(0, seq.next(contentRelated = false))
    }

    @Test
    fun plainMessageCodec() {
        val message = PlainMessage(0x6A467061_0004F478L, "F18E7EBE51A1143FC7A3666BE4BE54D6890A02DC".hexToByteArray())
        val encoded = message.encode()
        // https://core.telegram.org/mtproto/samples-auth_key step 1
        assertEquals(
            "000000000000000078F404006170466A14000000F18E7EBE51A1143FC7A3666BE4BE54D6890A02DC",
            encoded.toHexString().uppercase(),
        )
        val decoded = PlainMessage.decode(encoded + ByteArray(7)) // padding is ignored
        assertEquals(message.messageId, decoded.messageId)
        assertFailsWith<MtProtoException> { PlainMessage.decode(ByteArray(10)) }
        assertFailsWith<MtProtoException> { PlainMessage.decode(ByteArray(8) { 1 } + ByteArray(16)) }
        val badLength = encoded.copyOf().also { it[16] = 100 }
        assertFailsWith<MtProtoException> { PlainMessage.decode(badLength) }
    }

    @Test
    fun rpcErrorsAreClassified() {
        val flood = RpcException.of(420, "FLOOD_WAIT_17")
        assertTrue(flood is FloodWaitException)
        assertEquals(17, flood.seconds)
        assertEquals("FLOOD_WAIT", flood.type)
        val migrate = RpcException.of(303, "PHONE_MIGRATE_3")
        assertTrue(migrate is MigrateException)
        assertEquals("PHONE", migrate.kind)
        assertEquals(3, migrate.dcId)
        val plain = RpcException.of(400, "PHONE_NUMBER_INVALID")
        assertEquals(RpcException::class, plain::class)
        assertEquals(null, plain.parameter)
        assertEquals("400 PHONE_NUMBER_INVALID", plain.message)
        val named = RpcException.of(400, "CHANNEL_PRIVATE", "channels.getFullChannel")
        assertEquals("400 CHANNEL_PRIVATE (channels.getFullChannel)", named.message)
        assertEquals("channels.getFullChannel", named.method)
        assertEquals("help.getConfig", (RpcException.of(420, "FLOOD_WAIT_3", "help.getConfig") as FloodWaitException).method)
    }

    @Test
    fun handshakeDcIds() {
        assertEquals(2, DcAddress(2, "h").handshakeDcId)
        assertEquals(10002, DcAddress(2, "h", test = true).handshakeDcId)
        assertEquals(-4, DcAddress(4, "h", media = true).handshakeDcId)
        assertEquals(-10002, DcAddress(2, "h", test = true, media = true).handshakeDcId)
    }

    @Test
    fun builtInKeys() {
        assertEquals(0xd09d1d85de64fd85uL.toLong(), TelegramServers.productionKeys().single().fingerprint)
        assertEquals(0xb25898df208d2603uL.toLong(), TelegramServers.testKeys().single().fingerprint)
        assertEquals(3, TelegramServers.testDcs().size)
    }
}
