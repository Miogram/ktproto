package cn.ellerotta.ktproto.client

import cn.ellerotta.ktproto.api.functions.upload.GetFile
import cn.ellerotta.ktproto.api.types.InputPeerPhotoFileLocation
import cn.ellerotta.ktproto.api.types.TypeInputFileLocation
import cn.ellerotta.ktproto.api.types.TypeInputPeer
import cn.ellerotta.ktproto.api.types.upload.File
import cn.ellerotta.ktproto.api.types.upload.FileCdnRedirect
import cn.ellerotta.ktproto.api.types.upload.TypeFile
import cn.ellerotta.ktproto.session.FloodWaitException
import cn.ellerotta.ktproto.session.MigrateException
import cn.ellerotta.ktproto.session.MtProtoException
import cn.ellerotta.ktproto.session.RpcException
import cn.ellerotta.ktproto.session.SessionClosedException
import cn.ellerotta.ktproto.session.TransportErrorException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * one downloaded part of a file
 *
 * @property offset position of [bytes] in the file
 * @property total expected size if it was given to [downloadFile], otherwise null
 * @property inFlight parts of the file asked for and not yet arrived when this part was emitted
 */
public class FilePart(public val offset: Long, public val bytes: ByteArray, public val total: Long?, public val inFlight: Int = 0) {
    /** bytes downloaded so far including this part */
    public val downloaded: Long get() = offset + bytes.size
}

/**
 * download part size while a download is slow: 128 kb. it divides 1 mb, so every aligned part stays inside one
 * 1 mb chunk, and it is the range of a cdn file hash. on a slow link a part lands every few seconds
 * instead of every 10 to 40 s with 512 kb parts, which is how often a download's progress can move
 */
public const val DOWNLOAD_PART_SIZE: Int = 128 * 1024

/**
 * part size of a download whose parts arrive at [FAST_DOWNLOAD_BYTES_PER_SECOND] or more: 512 kb,
 * four 128 kb parts in one call on a link fast enough to take them
 */
internal const val LARGE_DOWNLOAD_PART_SIZE: Int = 512 * 1024

/** part size of a download whose parts arrive at [FASTER_DOWNLOAD_BYTES_PER_SECOND] or more: 1 mb, the largest `upload.getFile` allows */
internal const val MAX_DOWNLOAD_PART_SIZE: Int = 1024 * 1024

/** a download whose parts arrive this fast asks for [LARGE_DOWNLOAD_PART_SIZE] parts: 1 mb/s */
internal const val FAST_DOWNLOAD_BYTES_PER_SECOND: Long = 1024L * 1024

/** a download whose parts arrive this fast asks for [MAX_DOWNLOAD_PART_SIZE] parts: 2 mb/s */
internal const val FASTER_DOWNLOAD_BYTES_PER_SECOND: Long = 2L * 1024 * 1024

/** a file of at least this size judges its pace from its first part on, not only after half a second of parts: 4 mb */
internal const val EARLY_PACE_SIZE: Long = 4L * 1024 * 1024

/**
 * downloads a file with `upload.getFile` on the download sessions of its dc, following
 * `FILE_MIGRATE_X` to the dc that stores the file
 *
 * with a known [size] up to [parallel] parts are in flight on the four download sessions
 * (connections) of the dc, each part on the session with the fewest parts of all the dc's downloads in flight
 * (the next in turn on a tie), so a slow connection gets fewer parts instead of every fourth one.
 * a file of a known size up to [ONE_PART_SIZE] (512 kb, most photos) comes in one call. bigger
 * parts are [DOWNLOAD_PART_SIZE] at first; once they arrive at 1 mb/s or more the download asks
 * for 512 kb parts, from 2 mb/s on for 1 mb parts, each from the next boundary of its size, and
 * for a smaller size again below a quarter of the rate that brought the larger one. a file of at
 * least [EARLY_PACE_SIZE] judges the rate from its first part on, as the bytes in flight over the
 * time the part took. so a fast link carries 8 mb in flight while a slow one still sees its
 * progress move every few seconds. without [size] parts are fetched one by one until a short part;
 * with it a short part before [size], like a part longer than asked for, fails the download with
 * [MtProtoException]. parts are emitted in file order either way; the parts asked for and not yet
 * emitted stay within one and a half times [parallel] parts of 1 mb, so a slow part holds up the
 * parts after it only once that much arrived past it. with [TransferOptions.unthrottled] (see [setTransferOptions]) the
 * download takes the larger parts from the first part a fast link answered on, whatever its size, and keeps
 * [UNTHROTTLED_PARALLEL_DOWNLOADS] parts in flight over eight download sessions instead of [parallel] over four; without
 * [size] it asks for 1 mb parts from the first one, smaller ones only once the link proved slow. the download starts at
 * [offset] (to resume or seek): requests start at the [DOWNLOAD_PART_SIZE] boundary below it and
 * the first part is cut to begin exactly at [offset]. a part that fails with a server error
 * (-503 `Timeout`, 5xx) or a transport error is asked for again with a growing delay (up to
 * 10 s) for as long as the flow is collected, unless [retries] limits the failures in a row;
 * flood waits are waited out, also beyond the client's threshold, and not counted: a file request that the
 * server failed or asked to wait for is worth repeating, a download has no other way to finish
 *
 * the calls of all downloads from a dc stay within its window ([MAX_FILE_WINDOW] calls, [UNTHROTTLED_PARALLEL_DOWNLOADS]
 * unthrottled). a `FLOOD_WAIT_X` holds every `upload.getFile` of that dc, not of the others, until it is over, halves the
 * window to half the calls that were in flight and keeps it below them for a minute; the parts that waited then go out as
 * the window lets them, not all at once. the window grows by one for every window of parts answered. the bytes the calls of
 * a dc have on their way stay within what its answers bring in [FILE_LATENCY_MILLIS] ([FileWindow.budget]), so on a slow
 * link a picture asked for waits behind about that much, not behind every part asked for before it. a call keeps its place
 * until the dc answered it, also once its download was stopped, for up to [ABANDONED_PART_MILLIS]: its answer comes all the same
 *
 * `FILE_REFERENCE_*` errors call [refresh], which returns the location with a fresh
 * `file_reference` (the app fetches the message, photo or document again); the parts continue
 * from where they were. without [refresh] the error fails the download
 *
 * with [cdn] the request allows `upload.fileCdnRedirect`: popular files then come from a cdn dc,
 * encrypted, and every part is checked against the sha-256 hashes of the master dc before it is
 * emitted. any cdn failure (unreachable, expired token, bad hash, no answer within 30 s) moves the
 * rest of the download back to the master dc
 *
 * only a few files download at once from one dc, the rest wait for a slot while their flows are
 * collected: see [setDownloadQueueLimits]. a [DownloadPriority.High] file takes a slot before every
 * [DownloadPriority.Normal] one, a normal one before every [DownloadPriority.Low] one, and one running past the limit asks
 * for no new part until it has a slot again, so a file that falls behind leaves the slot to the files before it.
 * the parts waiting for the dc's window go in the same order, the high ones newest first, and while a high one is on its way
 * the parts of the others wait: a picture a screen shows goes past the files. a low file (fetched ahead of a tap) asks for
 * [DOWNLOAD_PART_SIZE] parts, also unthrottled, and the low files of a dc keep [LOW_FILE_CALLS] calls in flight together, so
 * little of theirs is on the link ahead of a file a screen asks for
 *
 * see https://core.telegram.org/api/files#downloading-files,
 * https://core.telegram.org/api/file-references and https://core.telegram.org/cdn
 */
public fun TelegramClient.downloadFile(
    location: TypeInputFileLocation,
    dcId: Int? = null,
    size: Long? = null,
    offset: Long = 0,
    parallel: Int = MAX_PARALLEL_DOWNLOADS,
    retries: Int = Int.MAX_VALUE,
    refresh: (suspend () -> TypeInputFileLocation)? = null,
    cdn: Boolean = true,
    priority: DownloadPriority = DownloadPriority.Normal,
): Flow<FilePart> = flow {
    require(offset >= 0) { "offset must not be negative" }
    require(size == null || size >= 0) { "size must not be negative" }
    require(parallel in 1..MAX_PARALLEL_DOWNLOADS) { "parallel must be 1..$MAX_PARALLEL_DOWNLOADS" }
    if (size != null && offset >= size) return@flow
    val download = Download(this@downloadFile, location, dcId ?: homeDcId, size, retries, refresh, cdn, priority)
    val options = transferOptions
    val inFlight = if (options.unthrottled) UNTHROTTLED_PARALLEL_DOWNLOADS else parallel
    val queue = downloadQueues.queue(dcId ?: homeDcId, large = size != null && size > LARGE_DOWNLOAD_SIZE)
    val turn = queue.enter(priority)
    try {
        turn.await()
        coroutineScope {
            // a failed part surfaces only when its turn to be emitted comes, after every earlier part
            val workers = CoroutineScope(coroutineContext + SupervisorJob(coroutineContext.job))
            val first = offset - offset % DOWNLOAD_PART_SIZE
            val slots = Semaphore(if (size == null) 1 else inFlight)
            // a file of unknown size goes one part at a time, the next asked for once the last was emitted, so nothing past its end
            val window = when {
                size != null -> inFlight.toLong() * MAX_DOWNLOAD_PART_SIZE * 3 / 2
                options.unthrottled -> MAX_DOWNLOAD_PART_SIZE.toLong()
                else -> DOWNLOAD_PART_SIZE.toLong()
            }
            // the end of the parts emitted so far
            val emitted = MutableStateFlow(first)
            val parts = Channel<RequestedPart>(Channel.UNLIMITED)
            val pace = when {
                !options.unthrottled -> DownloadPace(early = size != null && size >= EARLY_PACE_SIZE)
                // one part at a time: what it brings is all that is on the way
                size == null -> DownloadPace(early = true, start = MAX_DOWNLOAD_PART_SIZE)
                // its sixteen parts wait for a place on a slow link, so the bytes asked for would make it look fast
                else -> DownloadPace(alone = true)
            }
            val sessions = downloadSessions.take(options.fileSessions)
            // the sessions' parts of every download from the dc: a photo of one part goes to the least busy one, not the first
            val lanes = fileWindows.of(dcId ?: homeDcId).lanes
            val flying = AtomicInteger()
            val flyingBytes = AtomicLong()
            workers.launch {
                var next = first
                while (size == null || next < size) {
                    slots.acquire()
                    // paused for files of a higher priority: the parts in flight arrive, no new one is asked for
                    turn.await()
                    val partOffset = next
                    val limit = when {
                        size == null && !options.unthrottled -> DOWNLOAD_PART_SIZE
                        // a file fetched ahead keeps little of the link, also without the speed limits: small parts, a part a
                        // screen asks for comes soon after
                        priority == DownloadPriority.Low -> DOWNLOAD_PART_SIZE
                        // a photo comes in one call, not in two to four that each count against the dc's flood control
                        size != null && partOffset == 0L && size <= ONE_PART_SIZE -> if (size <= DOWNLOAD_PART_SIZE) DOWNLOAD_PART_SIZE else ONE_PART_SIZE
                        else -> pace.limitAt(partOffset)
                    }
                    // a slow part holds up the parts after it only once the window past it is full
                    emitted.first { partOffset + limit - it <= window }
                    flying.incrementAndGet()
                    flyingBytes.addAndGet(limit.toLong())
                    val asked = System.nanoTime()
                    // the part runs here until it waits for its place in the dc's window, so the parts take their places in
                    // the order of the file whatever order the dispatcher would start them in (journal 0256)
                    parts.send(
                        RequestedPart(partOffset, limit, workers.async(start = CoroutineStart.UNDISPATCHED) {
                            try {
                                download.part(partOffset, limit, sessions, lanes).also { pace.arrived(it.size, flyingBytes.get(), System.nanoTime() - asked) }
                            } finally {
                                flying.decrementAndGet()
                                flyingBytes.addAndGet(-limit.toLong())
                                slots.release()
                            }
                        }),
                    )
                    next += limit
                }
                parts.close()
            }
            try {
                for (part in parts) {
                    val bytes = part.bytes.await()
                    val skip = (offset - part.offset).coerceIn(0L, bytes.size.toLong()).toInt()
                    if (bytes.size > skip) emit(FilePart(part.offset + skip, if (skip == 0) bytes else bytes.copyOfRange(skip, bytes.size), size, flying.get()))
                    if (bytes.size < part.limit) break
                    emitted.value = part.offset + part.limit
                }
            } finally {
                workers.coroutineContext.job.cancel()
            }
        }
    } finally {
        queue.leave(turn)
    }
}

/** a part asked for: [limit] bytes at [offset], arriving as [bytes] */
private class RequestedPart(val offset: Long, val limit: Int, val bytes: Deferred<ByteArray>)

/** the download sessions of a dc that the parts of a file take turns on, the first [FILE_SESSIONS] unless unthrottled */
private val downloadSessions = TelegramClient.Kind.entries.filter { it.download }

/**
 * the parts in flight on each of [count] sessions, those of every download from a dc ([FileWindow.lanes]) or of one upload:
 * a part takes the session with the fewest, the next in turn on a tie, so no session's queue grows while another idles
 */
internal class Lanes(count: Int) {
    private val load = IntArray(count)
    private var turn = 0

    /** the session out of the first [count] for the next part, counted as busy until [release] */
    @Synchronized fun take(count: Int = load.size): Int {
        var best = turn % count
        for (i in 1 until count) {
            val lane = (turn + i) % count
            if (load[lane] < load[best]) best = lane
        }
        turn++
        load[best]++
        return best
    }

    @Synchronized fun release(lane: Int) {
        load[lane]--
    }
}

/**
 * how fast the parts of one download arrive, over the arrivals of about the last [PACE_WINDOW_NANOS], and the part
 * size that follows from it: [DOWNLOAD_PART_SIZE], [LARGE_DOWNLOAD_PART_SIZE] from [FAST_DOWNLOAD_BYTES_PER_SECOND],
 * [MAX_DOWNLOAD_PART_SIZE] from [FASTER_DOWNLOAD_BYTES_PER_SECOND], back a size below a quarter of the rate that
 * brought it. until the arrivals span [MIN_PACE_SPAN_NANOS] an [early] pace takes the bytes in flight over the time a
 * part took (little's law), so a fast link gets large parts after one round trip instead of half a second of small ones,
 * and one judging each part [alone] takes that part's bytes over its time: the link carries at least that, so until then the
 * size only grows. it begins at [start]: a small first part is there in seconds where 1 mb took 45 s of a bad link (journal 0273)
 */
internal class DownloadPace(
    private val early: Boolean = false,
    private val now: () -> Long = System::nanoTime,
    private val alone: Boolean = false,
    start: Int = DOWNLOAD_PART_SIZE,
) {
    private val times = ArrayDeque<Long>()
    private val sizes = ArrayDeque<Int>()
    private var bytes = 0L

    /** the size the download asks its parts in */
    @Volatile var partSize: Int = start
        private set

    /** the part to ask for at [offset]: the largest size up to [partSize] that [offset] is a multiple of, so it stays in one 1 mb chunk */
    fun limitAt(offset: Long): Int = PART_SIZES.last { it <= partSize && offset % it == 0L }

    /** a part of [size] bytes arrived [latency] ns after it was asked for, with [inFlight] bytes of the file on their way, its own included */
    @Synchronized fun arrived(size: Int, inFlight: Long = 0, latency: Long = 0) {
        val at = now()
        times.addLast(at)
        sizes.addLast(size)
        bytes += size
        while (at - times.first() > PACE_WINDOW_NANOS) {
            times.removeFirst()
            bytes -= sizes.removeFirst()
        }
        val span = at - times.first()
        var tier = PART_SIZES.indexOf(partSize)
        val rate = when {
            // the bytes that arrived after the first arrival of the window, over the time since it
            span >= MIN_PACE_SPAN_NANOS -> (bytes - sizes.first()) * 1_000_000_000L / span
            latency <= 0 -> return
            early -> inFlight * 1_000_000_000L / latency
            alone -> maxOf(size * 1_000_000_000L / latency, TIER_RATES[tier])
            else -> return
        }
        while (tier + 1 < PART_SIZES.size && rate >= TIER_RATES[tier + 1]) tier++
        while (tier > 0 && rate < TIER_RATES[tier] / 4) tier--
        partSize = PART_SIZES[tier]
    }

    private companion object {
        val PART_SIZES = listOf(DOWNLOAD_PART_SIZE, LARGE_DOWNLOAD_PART_SIZE, MAX_DOWNLOAD_PART_SIZE)

        // the rate each part size starts at
        val TIER_RATES = listOf(0L, FAST_DOWNLOAD_BYTES_PER_SECOND, FASTER_DOWNLOAD_BYTES_PER_SECOND)
    }
}

/** the arrivals a [DownloadPace] measures over: the last 2 s */
internal const val PACE_WINDOW_NANOS: Long = 2_000_000_000L

/** a [DownloadPace] judges only arrivals spread over at least 0.5 s */
internal const val MIN_PACE_SPAN_NANOS: Long = 500_000_000L

/**
 * sets how many files [downloadFile] downloads at once from one dc: [small] files up to
 * [LARGE_DOWNLOAD_SIZE] (and files of unknown size), [large] bigger ones; more wait for a slot.
 * pass the app config's `small_queue_max_active_operations_count` and
 * `large_queue_max_active_operations_count` (https://core.telegram.org/api/config); until then
 * [DEFAULT_SMALL_DOWNLOADS] and [DEFAULT_LARGE_DOWNLOADS] apply. a new limit counts from the next
 * download that starts or ends on a queue; one running past it asks for no new part until it fits
 */
public fun TelegramClient.setDownloadQueueLimits(small: Int, large: Int) {
    require(small >= 1 && large >= 1) { "limits must be at least 1" }
    downloadQueues.small = small
    downloadQueues.large = large
}

/** files bigger than this count against the large download queue of their dc: 20 mb */
public const val LARGE_DOWNLOAD_SIZE: Long = 20L * 1024 * 1024

/** small files downloading at once per dc until [setDownloadQueueLimits] is called, the example value on https://core.telegram.org/api/config */
public const val DEFAULT_SMALL_DOWNLOADS: Int = 5

/** large files downloading at once per dc until [setDownloadQueueLimits] is called, the example value on https://core.telegram.org/api/config */
public const val DEFAULT_LARGE_DOWNLOADS: Int = 2

/**
 * how soon [downloadFile] gets a slot of its dc's queue and its parts a place in the dc's window: high for what a screen
 * shows now (thumbnails, stickers), normal for other files, low for what is fetched ahead
 */
public enum class DownloadPriority {
    /** files in their order of asking */
    Normal,

    /** small files a screen waits for (stickers, thumbnails): before every normal one, the newest first */
    High,

    /** files fetched ahead of a tap (an auto-download of a message's media): after every normal one, in their order of asking */
    Low,
}

/** the queues of the files downloading from each dc, small and large apart */
internal class DownloadQueues {
    @Volatile var small: Int = DEFAULT_SMALL_DOWNLOADS

    @Volatile var large: Int = DEFAULT_LARGE_DOWNLOADS

    private val queues = ConcurrentHashMap<Pair<Int, Boolean>, DownloadQueue>()

    /** the queue of [dcId]'s small or [large] files */
    fun queue(dcId: Int, large: Boolean): DownloadQueue = queues.computeIfAbsent(dcId to large) { DownloadQueue { if (large) this.large else small } }
}

/**
 * the files of one queue in the order they get slots: high ones first,
 * the newest of them first (each high entry counts a value up), then normal ones in their order of asking, then
 * low ones in theirs. the first [limit] have a slot; the others wait, and one that ran and fell behind waits before its next part
 */
internal class DownloadQueue(private val limit: () -> Int) {
    /** one file's place in the queue */
    class Turn(val priority: DownloadPriority) {
        val running = MutableStateFlow(false)

        /** returns once the file has a slot */
        suspend fun await() {
            running.first { it }
        }
    }

    private val turns = ArrayList<Turn>()

    fun enter(priority: DownloadPriority): Turn = synchronized(turns) {
        val turn = Turn(priority)
        when (priority) {
            DownloadPriority.High -> turns.add(0, turn)
            DownloadPriority.Normal -> turns.add(turns.indexOfFirst { it.priority == DownloadPriority.Low }.takeIf { it >= 0 } ?: turns.size, turn)
            DownloadPriority.Low -> turns.add(turn)
        }
        hand()
        turn
    }

    fun leave(turn: Turn) = synchronized(turns) {
        turns.remove(turn)
        hand()
    }

    // call holding the lock: the first [limit] run, the rest wait
    private fun hand() {
        val slots = limit()
        turns.forEachIndexed { index, turn -> turn.running.value = index < slots }
    }
}

/** downloads the current profile photo of [peer] (`photo_id` and `dc_id` come from its `UserProfilePhoto`/`ChatPhoto`) */
public fun TelegramClient.downloadProfilePhoto(peer: TypeInputPeer, photoId: Long, dcId: Int, big: Boolean = false): Flow<FilePart> =
    downloadFile(InputPeerPhotoFileLocation(big = big, peer = peer, photoId = photoId), dcId)

/** at most this many parts of one file are in flight, and as many by default: enough to fill a fast link without flooding the dc */
public const val MAX_PARALLEL_DOWNLOADS: Int = 8

/** a file of a known size up to this comes in one part: 512 kb, which holds most photos at their largest size */
internal const val ONE_PART_SIZE: Int = LARGE_DOWNLOAD_PART_SIZE

/** state shared by the parts of one download: the dc that has the file, the current location, the cdn */
private class Download(
    private val client: TelegramClient,
    location: TypeInputFileLocation,
    @Volatile private var dc: Int,
    private val size: Long?,
    private val retries: Int,
    private val refresh: (suspend () -> TypeInputFileLocation)?,
    cdn: Boolean,
    private val priority: DownloadPriority,
) {
    private class Reference(val location: TypeInputFileLocation, val generation: Int)

    @Volatile private var reference = Reference(location, 0)
    private val refreshLock = Mutex()

    @Volatile private var cdnAllowed = cdn
    @Volatile private var cdnDownload: CdnDownload? = null
    private val premium = PremiumWaitNotice(upload = false)

    /**
     * the [limit] bytes at [offset], asked for on the least busy of [sessions] by [lanes] of the file's dc (or of the cdn),
     * taken once the call has a place in the dc's window: a part waiting for one keeps no session busy
     */
    suspend fun part(offset: Long, limit: Int, sessions: List<TelegramClient.Kind>, lanes: Lanes): ByteArray {
        var failures = 0
        var migrations = 0
        var refreshes = 0
        var clusterRefreshes = 0
        suspend fun <T> onLane(block: suspend (TelegramClient.Kind) -> T): T {
            val lane = lanes.take(sessions.size)
            try {
                return block(sessions[lane])
            } finally {
                lanes.release(lane)
            }
        }
        while (true) {
            cdnDownload?.let { redirected -> onLane { fromCdn(redirected, offset, limit, it) }?.let { return it } }
            val used = reference
            val target = dc
            val generation = client.configGeneration
            try {
                val request = GetFile(cdnSupported = cdnAllowed, location = used.location, offset = offset, limit = limit)
                val result = answer(target, request, sessions, lanes)
                when (result) {
                    is File -> {
                        val bytes = result.bytes
                        // a longer part would overlap the next one, a short one before the known size would cut the file
                        if (bytes.size > limit) throw MtProtoException("file part at $offset is longer than $limit bytes")
                        if (bytes.size < limit && size != null && offset + bytes.size < size) throw MtProtoException("file part at $offset ends before the file's $size bytes")
                        return bytes
                    }
                    is FileCdnRedirect -> {
                        if (!request.cdnSupported) throw MtProtoException("cdn redirect without cdn_supported")
                        // the parts in flight that got the same redirect share its hashes and its one reupload at a time
                        val redirected = synchronized(this) {
                            cdnDownload?.takeIf { it.follows(result) } ?: CdnDownload(client, result, target).also { if (cdnAllowed) cdnDownload = it }
                        }
                        onLane { fromCdn(redirected, offset, limit, it) }?.let { return it }
                    }
                }
            } catch (e: MigrateException) {
                if (e.kind != "FILE" || ++migrations > MAX_FILE_MIGRATIONS) throw e
                dc = e.dcId
            } catch (e: FloodWaitException) {
                // the part is repeated after the wait, however long, while the download is wanted; the dc's other parts
                // wait for it at its flood gate, and go on as its window lets them
                if (e.type == "FLOOD_PREMIUM_WAIT") failures = client.backOff(e, failures, retries, premium) else delay(e.waitMillis)
            } catch (e: RpcException) {
                when {
                    e.errorMessage == CLUSTER_INVALID -> {
                        if (++clusterRefreshes > MAX_CLUSTER_REFRESHES) throw e
                        client.clusterInvalid(target, generation)
                    }
                    !e.errorMessage.startsWith("FILE_REFERENCE_") -> failures = client.backOff(e, failures, retries, premium)
                    else -> {
                        if (refresh == null || ++refreshes > MAX_REFRESHES_PER_PART) throw e
                        refreshFrom(used, refresh)
                    }
                }
            } catch (e: TransportErrorException) {
                failures = client.backOff(e, failures, retries, premium)
            } catch (e: FilePartUnansweredException) {
                // asked again at once, on the least busy session of the dc: the one that took it may be on a path that went quiet
                if (++failures > retries) throw e
            }
        }
    }

    /**
     * [request] of a part on the least busy of [sessions] by [lanes] of [target], once it has its place in the dc's window: its
     * calls in flight stay within it, which a flood wait shrinks, and their bytes within what its answers bring in a moment.
     * the call keeps its place and its session until the dc answered it, also when the file no longer wants the part (a tile
     * scrolled away): the answer is on its way all the same, and the parts asked for after it would only wait behind it on the
     * link. an abandoned call goes after [ABANDONED_PART_MILLIS] without its answer
     */
    private suspend fun answer(target: Int, request: GetFile, sessions: List<TelegramClient.Kind>, lanes: Lanes): TypeFile {
        val window = client.fileWindows.of(target)
        val windowLimit = if (client.transferOptions.unthrottled) UNTHROTTLED_PARALLEL_DOWNLOADS else MAX_FILE_WINDOW
        val call = window.acquire(priority, windowLimit, request.limit)
        val lane = lanes.take(sessions.size)
        val answer = client.scope.async {
            var flood = 0L
            var bytes = 0
            try {
                client.invokeOn(target, request, sessions[lane]).also { if (it is File) bytes = it.bytes.size }
            } catch (e: FloodWaitException) {
                if (e.type == "FLOOD_WAIT") flood = e.waitMillis
                throw e
            } finally {
                lanes.release(lane)
                window.release(call, windowLimit, flood, bytes)
            }
        }
        try {
            // a part unanswered for a while is logged, and asked again once its deadline passed (journal 0268)
            val deadline = client.partDeadlineMillis(request.limit)
            val notice = minOf(UNANSWERED_PART_NOTICE_MILLIS, deadline)
            withTimeoutOrNull(notice) { answer.await() }?.let { return it }
            val name = sessions[lane].name.lowercase()
            val log = client.config.logger
            log?.log("upload.getFile of ${request.limit / 1024} kb at ${request.offset} on $name of dc $target unanswered for $notice ms")
            withTimeoutOrNull(deadline - notice) { answer.await() }?.let { return it }
            // the call goes: its place in the window and its session are free for the part asked again
            answer.cancel()
            log?.log("upload.getFile of ${request.limit / 1024} kb at ${request.offset} on $name of dc $target unanswered for ${deadline / 1000} s: asked again")
            throw FilePartUnansweredException("upload.getFile at ${request.offset} of dc $target unanswered for ${deadline / 1000} s")
        } catch (e: CancellationException) {
            // the closing client cancelled the call itself
            if (currentCoroutineContext().isActive) throw SessionClosedException("the client closed", e)
            client.scope.launch { if (withTimeoutOrNull(ABANDONED_PART_MILLIS) { answer.join() } == null) answer.cancel() }
            throw e
        }
    }

    /** refreshes the location once for all parts that failed with the reference of [used] */
    private suspend fun refreshFrom(used: Reference, refresh: suspend () -> TypeInputFileLocation) {
        refreshLock.withLock {
            if (reference.generation == used.generation) reference = Reference(refresh(), used.generation + 1)
        }
    }

    /** the part from the cdn, or null after a cdn failure, which sends this and every later part to the master dc */
    private suspend fun fromCdn(redirected: CdnDownload, offset: Long, limit: Int, session: TelegramClient.Kind): ByteArray? = try {
        redirected.part(offset, limit, size, lane = downloadSessions.indexOf(session))
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        client.config.logger?.log("cdn download failed (${e.message}), continuing on dc $dc")
        cdnAllowed = false
        cdnDownload = null
        null
    }
}

private const val MAX_FILE_MIGRATIONS = 5

/** a part's call unanswered this long is logged: 15 s */
internal const val UNANSWERED_PART_NOTICE_MILLIS: Long = 15_000

/**
 * how long the call of a part of [limit] bytes may go unanswered before it is given up and asked again: 30 s, and a second
 * more for every 16 kb, so a 1 mb part has 94 s, which a link of 11 kb/s still brings it in
 */
internal fun partDeadline(limit: Int): Long = 30_000L + limit / (16 * 1024) * 1_000L

/** a part's call that got no answer by its deadline ([TelegramClient.partDeadlineMillis]); the part is asked again */
internal class FilePartUnansweredException(message: String) : MtProtoException(message)

/** how long the call of a part the file no longer wants keeps its place in the dc's window without its answer: 10 s */
internal const val ABANDONED_PART_MILLIS: Long = 10_000

/** a part may refresh the file reference twice: once for itself, once when another part refreshed it at the same time */
private const val MAX_REFRESHES_PER_PART = 2
