package cn.ellerotta.ktproto.client

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import java.util.concurrent.ConcurrentHashMap

/**
 * the `upload.getFile` calls of one dc in flight at once, over every download from it. a `FLOOD_WAIT_X` means the dc got
 * more than it takes: the window drops to half the calls in flight then (at least [MIN_FILE_WINDOW]) and stays below them
 * for [FLOOD_CEILING_MILLIS], while the parts that waited go out only as the window lets them, not all at once when the wait
 * ends. it grows by one for every window of parts answered, up to the [limit] of the moment. a waiting part of a higher
 * [DownloadPriority] goes first, the ones of a priority in their order of asking, and the files fetched ahead
 * ([DownloadPriority.Low]) keep at most [LOW_FILE_CALLS] calls in flight, so little of theirs is on the link ahead of a
 * file a screen asks for
 */
internal class FileWindow(private val now: () -> Long = { System.nanoTime() / 1_000_000 }) {
    private class Waiter(val priority: DownloadPriority, val turn: CompletableDeferred<Unit> = CompletableDeferred())

    private val waiters = ArrayList<Waiter>()
    private var inFlight = 0
    private var lowInFlight = 0
    private var window = -1
    private var answered = 0

    // the calls in flight when the dc last flooded, less one, which the window stays below until the ceiling ends
    private var ceiling = Int.MAX_VALUE
    private var ceilingUntil = 0L

    // a flood wait is one cut of the window: the other parts that were on their way get theirs, and the parts held at the
    // flood gate the rest of it, until the wait is over
    private var cutUntil = 0L

    /** the window of the moment, for tests and the log */
    val size: Int @Synchronized get() = window

    /** the dc's download sessions that the parts of its files take turns on */
    val lanes: Lanes = Lanes(UNTHROTTLED_FILE_SESSIONS)

    /** returns once a call of a file of [priority] may go out under [limit]; [release] it once answered */
    suspend fun acquire(priority: DownloadPriority, limit: Int) {
        val waiter = Waiter(priority)
        synchronized(this) {
            if (window < 0) window = limit
            window = window.coerceAtMost(limit)
            // after every waiter of the same or a higher priority
            val at = waiters.indexOfFirst { it.priority.rank < priority.rank }
            if (at < 0) waiters += waiter else waiters.add(at, waiter)
            hand()
        }
        try {
            waiter.turn.await()
        } catch (e: CancellationException) {
            synchronized(this) {
                // handed a turn while being cancelled: it goes to the next waiter
                if (!waiters.remove(waiter)) ended(priority)
                hand()
            }
            throw e
        }
    }

    /** a call of [acquire] for a file of [priority] ended; [floodMillis] is the `FLOOD_WAIT_X` the dc answered it with, 0 for none */
    fun release(priority: DownloadPriority, limit: Int, floodMillis: Long = 0) {
        synchronized(this) {
            ended(priority)
            val at = now()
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

    // under the lock: a call of [priority] is no longer in flight
    private fun ended(priority: DownloadPriority) {
        inFlight--
        if (priority == DownloadPriority.Low) lowInFlight--
    }

    // under the lock: the waiters at the front go while the window has room; low ones, the last, only up to their calls
    private fun hand() {
        while (waiters.isNotEmpty() && inFlight < window) {
            val low = waiters[0].priority == DownloadPriority.Low
            if (low && lowInFlight >= LOW_FILE_CALLS) return
            inFlight++
            if (low) lowInFlight++
            waiters.removeAt(0).turn.complete(Unit)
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
