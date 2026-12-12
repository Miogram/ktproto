package cn.ellerotta.ktproto.client

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import java.util.concurrent.ConcurrentHashMap

/**
 * the `upload.getFile` calls of one dc in flight at once, over every download from it. a `FLOOD_WAIT_X` means the dc got
 * more than it takes: the window drops to half the calls in flight then (at least [MIN_FILE_WINDOW]) and stays below them
 * for [FLOOD_CEILING_MILLIS], while the parts that waited go out only as the window lets them, not all at once when the wait
 * ends. it grows by one for every window of parts answered, up to the [limit] of the moment. a waiting part of a higher
 * [DownloadPriority] goes first, the high ones newest first, the others in their order of asking, and the files fetched ahead
 * ([DownloadPriority.Low]) keep at most [LOW_FILE_CALLS] calls in flight, so little of theirs is on the link ahead of a
 * file a screen asks for
 *
 * the bytes asked for stay within what the dc's answers bring in [FILE_LATENCY_MILLIS] ([budget]): on a slow link every
 * answer waits behind the bytes on their way before it, so a picture a screen asks for comes within about that time, not
 * after the 21 mb of 1 mb parts a tester's channel put on a 2 mbit/s vpn (100 s). the pictures ([DownloadPriority.High])
 * keep their own bytes within it; while one is on its way the calls of other files wait, so what a screen shows goes first
 */
internal class FileWindow(private val now: () -> Long = { System.nanoTime() / 1_000_000 }) {
    /** one call of a file of [priority] asking for [bytes], from [acquire] until its [release] */
    class Call internal constructor(internal val priority: DownloadPriority, internal val bytes: Int) {
        internal val turn = CompletableDeferred<Unit>()

        // when it went out, and the bytes of the dc's answers that had come by then
        internal var sentAt = 0L
        internal var deliveredBefore = 0L
    }

    private val waiters = ArrayList<Call>()
    private var inFlight = 0
    private var lowInFlight = 0
    private var highInFlight = 0
    private var inFlightBytes = 0L
    private var highBytes = 0L
    private var window = -1
    private var answered = 0

    // the calls in flight when the dc last flooded, less one, which the window stays below until the ceiling ends
    private var ceiling = Int.MAX_VALUE
    private var ceilingUntil = 0L

    // a flood wait is one cut of the window: the other parts that were on their way get theirs, and the parts held at the
    // flood gate the rest of it, until the wait is over
    private var cutUntil = 0L

    // the answers of about the last [PACE_WINDOW_MILLIS]: when each came and its bytes, and the rate they came at in bytes per
    // second, -1 before the first; [delivered] counts the bytes of every answer
    private val times = ArrayDeque<Long>()
    private val sizes = ArrayDeque<Int>()
    private var arrived = 0L
    private var rate = -1L
    private var delivered = 0L

    /** the window of the moment, for tests and the log */
    val size: Int @Synchronized get() = window

    /**
     * the bytes the calls of the dc may have on their way now: what its answers bring in [FILE_LATENCY_MILLIS], at least
     * [MIN_FILE_BYTES], and [INITIAL_FILE_BYTES] before the first answer. a call goes past it when nothing else is on its way
     */
    val budget: Long @Synchronized get() = budgetNow()

    /** the dc's download sessions that the parts of its files take turns on */
    val lanes: Lanes = Lanes(UNTHROTTLED_FILE_SESSIONS)

    /** returns once a call of a file of [priority] asking for [bytes] may go out under [limit]; [release] it once answered */
    suspend fun acquire(priority: DownloadPriority, limit: Int, bytes: Int = 0): Call {
        val call = Call(priority, bytes)
        synchronized(this) {
            if (window < 0) window = limit
            window = window.coerceAtMost(limit)
            // a high one before every waiter, a normal or low one after every waiter of the same or a higher priority
            val at = if (priority == DownloadPriority.High) 0 else waiters.indexOfFirst { it.priority.rank < priority.rank }
            if (at < 0) waiters += call else waiters.add(at, call)
            hand()
        }
        try {
            call.turn.await()
        } catch (e: CancellationException) {
            synchronized(this) {
                // handed a turn while being cancelled: it goes to the next waiter
                if (!waiters.remove(call)) ended(call)
                hand()
            }
            throw e
        }
        return call
    }

    /**
     * [call] of [acquire] ended with an answer of [bytes] (0 for none); [floodMillis] is the `FLOOD_WAIT_X` the dc answered it
     * with, 0 for none
     */
    fun release(call: Call, limit: Int, floodMillis: Long = 0, bytes: Int = 0) {
        synchronized(this) {
            ended(call)
            val at = now()
            if (bytes > 0) measure(call, bytes, at)
            if (floodMillis > 0) {
                if (at >= cutUntil) {
                    // the call that flooded counts as in flight
                    window = maxOf(MIN_FILE_WINDOW, minOf(window, inFlight + 1) / 2)
                    ceiling = maxOf(MIN_FILE_WINDOW, inFlight)
                    ceilingUntil = at + FLOOD_CEILING_MILLIS
                    cutUntil = at + maxOf(floodMillis, FLOOD_CUT_MILLIS)
                    answered = 0
                }
            } else if (++answered >= window) {
                answered = 0
                val top = if (at < ceilingUntil) minOf(limit, ceiling) else limit
                if (window < top) window++
            }
            hand()
        }
    }

    // under the lock: [call] is no longer in flight
    private fun ended(call: Call) {
        inFlight--
        inFlightBytes -= call.bytes
        when (call.priority) {
            DownloadPriority.Low -> lowInFlight--
            DownloadPriority.High -> {
                highInFlight--
                highBytes -= call.bytes
            }
            DownloadPriority.Normal -> Unit
        }
    }

    // under the lock: the answer of [bytes] to [call] came [at]. the rate is that of the answers of the last moments once they
    // span [MIN_PACE_SPAN_MILLIS]; before, the bytes the answers brought since the call went out, its own included, over the
    // time it took. not the bytes on their way ahead of it: the dc answers calls that went out together in any order, and
    // the last of four answered first made the link look four times as fast (journal 0256)
    private fun measure(call: Call, bytes: Int, at: Long) {
        times.addLast(at)
        sizes.addLast(bytes)
        arrived += bytes
        delivered += bytes
        while (at - times.first() > PACE_WINDOW_MILLIS) {
            times.removeFirst()
            arrived -= sizes.removeFirst()
        }
        val span = at - times.first()
        rate = when {
            span >= MIN_PACE_SPAN_MILLIS -> (arrived - sizes.first()) * 1_000 / span
            at > call.sentAt -> (delivered - call.deliveredBefore) * 1_000 / (at - call.sentAt)
            else -> rate
        }
    }

    private fun budgetNow(): Long = if (rate < 0) INITIAL_FILE_BYTES else maxOf(MIN_FILE_BYTES, rate * FILE_LATENCY_MILLIS / 1_000)

    // under the lock: the waiters at the front go while the window and the budget have room. a picture goes past the bytes of
    // other files; theirs wait for the pictures on their way, and the low ones, the last, also for their calls
    private fun hand() {
        while (waiters.isNotEmpty() && inFlight < window) {
            val next = waiters[0]
            if (next.priority == DownloadPriority.High) {
                if (highBytes > 0 && highBytes + next.bytes > budgetNow()) return
            } else {
                if (highInFlight > 0) return
                if (next.priority == DownloadPriority.Low && lowInFlight >= LOW_FILE_CALLS) return
                if (inFlightBytes > 0 && inFlightBytes + next.bytes > budgetNow()) return
            }
            waiters.removeAt(0)
            inFlight++
            inFlightBytes += next.bytes
            when (next.priority) {
                DownloadPriority.Low -> lowInFlight++
                DownloadPriority.High -> {
                    highInFlight++
                    highBytes += next.bytes
                }
                DownloadPriority.Normal -> Unit
            }
            next.sentAt = now()
            next.deliveredBefore = delivered
            next.turn.complete(Unit)
        }
    }
}

/** the [FileWindow] of each dc */
internal class FileWindows {
    private val windows = ConcurrentHashMap<Int, FileWindow>()

    /** the window of [dcId] */
    fun of(dcId: Int): FileWindow = windows.computeIfAbsent(dcId) { FileWindow() }
}

// the order of the waiters of a [FileWindow], the highest first
private val DownloadPriority.rank: Int get() = when (this) {
    DownloadPriority.High -> 2
    DownloadPriority.Normal -> 1
    DownloadPriority.Low -> 0
}

/** `upload.getFile` calls in flight on a dc of the files fetched ahead ([DownloadPriority.Low]), all of them together */
internal const val LOW_FILE_CALLS: Int = 2

/** `upload.getFile` calls of a dc in flight at most, over all its downloads, unless [TransferOptions.unthrottled] */
internal const val MAX_FILE_WINDOW: Int = 12

/** the window a flood wait drops a dc's calls to at least */
internal const val MIN_FILE_WINDOW: Int = 2

/** how long the window stays below the calls in flight that brought a flood wait: a minute */
internal const val FLOOD_CEILING_MILLIS: Long = 60_000

/** flood waits within this time of the one that cut the window, or within its wait, cut it no further */
internal const val FLOOD_CUT_MILLIS: Long = 2_000

/** how long the answers of a dc may take to bring the bytes its file calls have on their way: 1.5 s */
internal const val FILE_LATENCY_MILLIS: Long = 1_500

/** the bytes a dc's file calls may have on their way however slow its answers come: 256 kb, two parts of a slow download */
internal const val MIN_FILE_BYTES: Long = 256L * 1024

/** the bytes a dc's file calls may have on their way before its first answer told how fast they come: 512 kb */
internal const val INITIAL_FILE_BYTES: Long = 512L * 1024

/** the answers a [FileWindow] measures its rate over: those of the last 2 s */
internal const val PACE_WINDOW_MILLIS: Long = PACE_WINDOW_NANOS / 1_000_000

/** a [FileWindow] measures its rate over answers spread over at least 0.5 s, before that from one answer */
internal const val MIN_PACE_SPAN_MILLIS: Long = MIN_PACE_SPAN_NANOS / 1_000_000
