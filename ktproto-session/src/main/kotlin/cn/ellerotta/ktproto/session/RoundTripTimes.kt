package cn.ellerotta.ktproto.session

/**
 * the round trip time of one session, smoothed like tcp's (https://www.rfc-editor.org/rfc/rfc6298), from its pongs, the
 * quick acks of its small payloads and the steps of its key exchanges, and the waits taken from it. one slow answer moves
 * the mean by an eighth and the variation by a quarter, and no wait goes past [cap]: a single answer of 11 s once made
 * every session of a dc wait 44 s for the next. each session keeps its own, a file session's answers behind 128 kb parts
 * say nothing about the main session's path. like telegram android's connections (4 s, 2 s more after each timeout, at most
 * 16 s), every stall in a row adds [STALL_STEP_MILLIS] until an answer comes
 */
internal class RoundTripTimes(private val floor: Long, cap: Long) {
    private val cap = maxOf(cap, floor)
    private var srtt = 0L
    private var rttvar = 0L
    private var samples = 0
    private var stalls = 0

    /** something sent [millis] ago was answered */
    @Synchronized
    fun record(millis: Long) {
        val sample = millis.coerceAtLeast(0L)
        if (samples == 0) {
            srtt = sample
            rttvar = sample / 2
        } else {
            rttvar = (3 * rttvar + kotlin.math.abs(srtt - sample)) / 4
            srtt = (7 * srtt + sample) / 8
        }
        samples++
    }

    /** a wait for an answer ran out */
    @Synchronized
    fun stalled() {
        stalls++
    }

    /** an answer came: the waits start over from the smoothed time */
    @Synchronized
    fun answered() {
        stalls = 0
    }

    /** how long a call's ping may go without its pong: `srtt + 4 rttvar` within the floor and the cap, plus the stalls */
    @Synchronized
    fun answerTimeout(): Long {
        val base = if (samples == 0) floor else (srtt + 4 * rttvar).coerceIn(floor, cap)
        return minOf(base + STALL_STEP_MILLIS * stalls, cap)
    }

    /**
     * how long one step of a key exchange may wait: four round trips within the floor and three quarters of the cap, the
     * most before the first sample. the steps answer at once, without a queue of the session's own messages ahead
     */
    @Synchronized
    fun exchangeStepTimeout(): Long {
        val most = maxOf(floor, cap * 3 / 4)
        return if (samples == 0) most else (4 * srtt).coerceIn(floor, most)
    }

    /** the smoothed time and its variation for the log */
    @Synchronized
    override fun toString(): String = if (samples == 0) "no round trip yet" else "srtt $srtt ms, rttvar $rttvar ms"

    private companion object {
        const val STALL_STEP_MILLIS = 2_000L
    }
}
