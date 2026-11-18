package cn.ellerotta.ktproto.client

import cn.ellerotta.ktproto.session.FloodWaitException
import java.util.concurrent.ConcurrentHashMap

/**
 * the flood waits telegram gave per method: after `FLOOD_WAIT_X` or `FLOOD_PREMIUM_WAIT_X` for a
 * call, every call of the same method (constructor number) on the client waits until the wait is
 * over instead of being sent, see https://core.telegram.org/api/errors#420-flood
 */
internal class FloodGate(private val clock: () -> Long = { System.nanoTime() / 1_000_000 }) {
    /** a closed method: [millis] left of a wait of [type] */
    class Closed(val millis: Long, val type: String) {
        /** the rest of the wait as the error the server would answer */
        fun error(): FloodWaitException {
            val seconds = ((millis + 999) / 1000).toInt()
            return FloodWaitException(420, "${type}_$seconds", seconds, local = true)
        }
    }

    private class Wait(val until: Long, val type: String)

    private val waits = ConcurrentHashMap<Int, Wait>()

    /**
     * closes the method [constructorId] for the wait of [e]; false for 420 errors that are no
     * flood wait of the method, such as `SLOWMODE_WAIT_X`, which belongs to a chat
     */
    fun close(constructorId: Int, e: FloodWaitException): Boolean {
        if (e.type !in GATED) return false
        val wait = Wait(clock() + e.waitMillis, e.type)
        waits.merge(constructorId, wait) { old, new -> if (new.until > old.until) new else old }
        return true
    }

    /** the wait left for the method [constructorId], null when its calls may go */
    fun closed(constructorId: Int): Closed? {
        val wait = waits[constructorId] ?: return null
        val left = wait.until - clock()
        if (left > 0) return Closed(left, wait.type)
        waits.remove(constructorId, wait)
        return null
    }

    private companion object {
        val GATED = setOf("FLOOD_WAIT", "FLOOD_PREMIUM_WAIT")
    }
}
