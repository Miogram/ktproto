package cn.ellerotta.ktproto.session

import cn.ellerotta.ktproto.InternalKtprotoApi

/** Wall clock in milliseconds; replaced in tests. */
public fun interface Clock {
    /** Current time in milliseconds since the epoch. */
    public fun nowMillis(): Long

    public companion object {
        /** The system clock. */
        public val System: Clock = Clock { java.lang.System.currentTimeMillis() }
    }
}

/**
 * Generates client `msg_id` values
 * (https://core.telegram.org/mtproto/description#message-identifier-msg-id):
 *
 * - approximately `unixtime * 2^32`, the lower 32 bits holding the fraction of the second;
 * - divisible by 4;
 * - strictly increasing within the session;
 * - corrected by the offset between server and local time.
 *
 * Thread safe.
 */
@InternalKtprotoApi
public class MessageIdGenerator(private val clock: Clock = Clock.System) {
    private var last = 0L

    /** Server time minus local time, in milliseconds. */
    @Volatile
    public var timeOffsetMillis: Long = 0L

    /** Returns the next message id. */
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

    /** Server time in seconds, as the generator sees it. */
    public fun serverTimeSeconds(): Long = (clock.nowMillis() + timeOffsetMillis) / 1000

    /** Sets the offset from a server unix time in seconds (for example `server_time`). */
    public fun syncWithServerTime(serverTimeSeconds: Long) {
        timeOffsetMillis = serverTimeSeconds * 1000 - clock.nowMillis()
    }

    /** Sets the offset from a server `msg_id`, whose upper 32 bits are the server unix time. */
    public fun syncWithServerMessageId(serverMessageId: Long) {
        val serverMillis = (serverMessageId ushr 32) * 1000 + ((serverMessageId and 0xFFFFFFFFL) * 1000 ushr 32)
        timeOffsetMillis = serverMillis - clock.nowMillis()
    }
}

/**
 * MTProto `msg_seqno` of one session
 * (https://core.telegram.org/mtproto/description#message-sequence-number-msg-seqno):
 * content-related messages get `current * 2 + 1` and increment the counter, other messages get
 * `current * 2`.
 */
@InternalKtprotoApi
public class SeqNoGenerator {
    private var counter = 0

    /** Returns the sequence number of the next message. */
    @Synchronized
    public fun next(contentRelated: Boolean): Int =
        if (contentRelated) counter++ * 2 + 1 else counter * 2

    /** Resets the counter, used when the session is recreated. */
    @Synchronized
    public fun reset() {
        counter = 0
    }
}
