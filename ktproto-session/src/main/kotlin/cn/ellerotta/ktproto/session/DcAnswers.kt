package cn.ellerotta.ktproto.session

import cn.ellerotta.ktproto.InternalKtprotoApi

/**
 * what the sessions of one dc sent that the server answered (results, pongs, quick acks), shared by them: a file session whose
 * connection gets nothing after a call knows from it whether the dc answers the others on the same path, so only its own
 * connection is gone (a vpn or a nat that dropped that flow), instead of a stall of the whole link. an answer counts once
 * [graceMillis] passed since it came, so the bytes of a stall that ends reach every session before one counts as left behind
 */
@InternalKtprotoApi
public class DcAnswers(private val graceMillis: Long = DEFAULT_GRACE_MILLIS) {
    // the latest send time of an answered message whose answer came at least the grace ago
    private var settledSentAt = 0L

    // the answers of the last grace: when each answered message went out and when its answer came
    private val recent = ArrayDeque<Long>()

    /** something sent at [sentAtMillis] was answered at [nowMillis] */
    @Synchronized
    internal fun answered(sentAtMillis: Long, nowMillis: Long) {
        settle(nowMillis)
        if (sentAtMillis <= settledSentAt) return
        recent.addLast(sentAtMillis)
        recent.addLast(nowMillis)
    }

    /** whether something sent after [sinceMillis] got its answer at least the grace before [nowMillis] */
    @Synchronized
    internal fun answeredSince(sinceMillis: Long, nowMillis: Long): Boolean {
        settle(nowMillis)
        return settledSentAt > sinceMillis
    }

    private fun settle(nowMillis: Long) {
        while (recent.size >= 2 && nowMillis - recent[1] >= graceMillis) {
            settledSentAt = maxOf(settledSentAt, recent.removeFirst())
            recent.removeFirst()
        }
    }

    private companion object {
        const val DEFAULT_GRACE_MILLIS = 1_000L
    }
}
