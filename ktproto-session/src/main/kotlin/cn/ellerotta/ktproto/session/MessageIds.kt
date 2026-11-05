package cn.ellerotta.ktproto.session

import cn.ellerotta.ktproto.InternalKtprotoApi
import kotlinx.coroutines.delay

/** wall clock in milliseconds; replaced in tests */
public fun interface Clock {
    /** current time in milliseconds since the epoch */
    public fun nowMillis(): Long

    /** suspends until [nowMillis] reaches [millis]; a clock that tests move must wake its waiters when it passes it */
    public suspend fun delayUntil(millis: Long) {
        // again after the delay: the wall clock may have been set back meanwhile
        while (true) {
            val left = millis - nowMillis()
            if (left <= 0) return
            delay(left)
        }
    }

    public companion object {
        /** the system clock */
        public val System: Clock = Clock { java.lang.System.currentTimeMillis() }
    }
}

/** generates client `msg_id` values, see https://core.telegram.org/mtproto/description#message-identifier-msg-id */
@InternalKtprotoApi
public class MessageIdGenerator(private val clock: Clock = Clock.System) {
    private var last = 0L

    /** server time minus local time, in milliseconds */
    @Volatile
    public var timeOffsetMillis: Long = 0L

    /** true once the offset came from the server (a key exchange or a `bad_msg_notification`), not only from the local clock */
    @Volatile
    public var synced: Boolean = false
        private set

    /** returns the next message id */
    @Synchronized
    public fun next(): Long {
        val now = clock.nowMillis() + timeOffsetMillis
        val seconds = now / 1000
        val fraction = ((now % 1000) shl 32) / 1000
        var id = (seconds shl 32) or (fraction and 0xFFFFFFFCL)
        if (id <= last) id = last + 4
        if (id and 0xFFFFFFFFL == 0L) id += 4
        last = id
        return id
    }

    /** server time in seconds, as the generator sees it */
    public fun serverTimeSeconds(): Long = (clock.nowMillis() + timeOffsetMillis) / 1000

    /** local time of the generator's clock in milliseconds, without the server offset */
    public fun localMillis(): Long = clock.nowMillis()

    /** sets the offset from a server unix time in seconds (for example `server_time`) */
    public fun syncWithServerTime(serverTimeSeconds: Long) {
        timeOffsetMillis = serverTimeSeconds * 1000 - clock.nowMillis()
        synced = true
    }

    /** sets the offset from a server `msg_id`, whose upper 32 bits are the server unix time */
    public fun syncWithServerMessageId(serverMessageId: Long) {
        timeOffsetMillis = serverMillis(serverMessageId) - clock.nowMillis()
        synced = true
    }

    /** moves the offset forward when the server `msg_id` is later than the server time it gives, never back */
    public fun advanceTo(serverMessageId: Long) {
        val offset = serverMillis(serverMessageId) - clock.nowMillis()
        if (offset > timeOffsetMillis) timeOffsetMillis = offset
    }

    private fun serverMillis(serverMessageId: Long): Long =
        (serverMessageId ushr 32) * 1000 + ((serverMessageId and 0xFFFFFFFFL) * 1000 ushr 32)

    /**
     * forgets the ids handed out so far, so ids follow the current offset even when it moved back;
     * ids only increase within one session, so only for a new session
     */
    @Synchronized
    public fun newSession() {
        last = 0L
    }
}

/**
 * MTProto `msg_seqno` of one sessi
 * see https://core.telegram.org/mtproto/description#message-sequence-number-msg-seqno
 */
@InternalKtprotoApi
public class SeqNoGenerator {
    private var counter = 0

    /** returns the sequence number of the next message */
    @Synchronized
    public fun next(contentRelated: Boolean): Int =
        if (contentRelated) counter++ * 2 + 1 else counter * 2

    /** resets the counter, used when the session is recreated */
    @Synchronized
    public fun reset() {
        counter = 0
    }
}
