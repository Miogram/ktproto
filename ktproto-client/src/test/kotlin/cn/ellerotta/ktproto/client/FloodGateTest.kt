package cn.ellerotta.ktproto.client

import cn.ellerotta.ktproto.session.FloodWaitException
import cn.ellerotta.ktproto.session.RpcException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FloodGateTest {
    private var now = 1_000L
    private val gate = FloodGate { now }

    private fun error(message: String) = RpcException.of(420, message) as FloodWaitException

    @Test
    fun aFloodWaitClosesItsMethodUntilItIsOver() {
        assertTrue(gate.close(1, error("FLOOD_WAIT_6")))
        assertNull(gate.closed(2), "other methods stay open")
        now += 300
        val closed = assertNotNull(gate.closed(1))
        assertEquals(5_700, closed.millis)
        assertEquals("FLOOD_WAIT_6", closed.error().errorMessage)
        now += 5_000
        assertEquals("FLOOD_WAIT_1", assertNotNull(gate.closed(1)).error().errorMessage)
        now += 700
        assertNull(gate.closed(1))
    }

    @Test
    fun theLongerWaitWins() {
        gate.close(1, error("FLOOD_WAIT_10"))
        gate.close(1, error("FLOOD_WAIT_2"))
        assertEquals(10_000, assertNotNull(gate.closed(1)).millis)
        gate.close(1, error("FLOOD_PREMIUM_WAIT_30"))
        val closed = assertNotNull(gate.closed(1))
        assertEquals(30_000, closed.millis)
        assertEquals("FLOOD_PREMIUM_WAIT", closed.type)
    }

    @Test
    fun floodWaitZeroClosesForASecond() {
        gate.close(1, error("FLOOD_WAIT_0"))
        assertEquals(1_000, assertNotNull(gate.closed(1)).millis)
    }

    @Test
    fun waitsOfAChatOrAnActionCloseNothing() {
        assertFalse(gate.close(1, error("SLOWMODE_WAIT_5")))
        assertFalse(gate.close(1, error("2FA_CONFIRM_WAIT_604800")))
        assertNull(gate.closed(1))
    }
}
