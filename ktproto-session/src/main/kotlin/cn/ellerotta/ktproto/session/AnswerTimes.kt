package cn.ellerotta.ktproto.session

import cn.ellerotta.ktproto.InternalKtprotoApi

/**
 * how long a dc takes to answer: the time from the ping a call takes along to the first message back. a slower answer
 * counts at once, each faster one takes a quarter off. the sessions of a dc share one, so the answer timeout of a new file
 * session starts from what the main session saw
 */
@InternalKtprotoApi
public class AnswerTimes {
    private var recent = 0L

    /** the recent answer time in milliseconds, 0 before the first */
    public val millis: Long
        @Synchronized get() = recent

    /** a call's ping was answered [millis] after it went out */
    @Synchronized
    public fun record(millis: Long) {
        recent = maxOf(millis, recent - recent / 4)
    }
}
