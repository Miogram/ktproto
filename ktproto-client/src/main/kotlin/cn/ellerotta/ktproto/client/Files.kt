package cn.ellerotta.ktproto.client

import cn.ellerotta.ktproto.api.functions.upload.GetFile
import cn.ellerotta.ktproto.api.types.InputPeerPhotoFileLocation
import cn.ellerotta.ktproto.api.types.TypeInputFileLocation
import cn.ellerotta.ktproto.api.types.TypeInputPeer
import cn.ellerotta.ktproto.api.types.upload.File
import cn.ellerotta.ktproto.api.types.upload.FileCdnRedirect
import cn.ellerotta.ktproto.session.FloodWaitException
import cn.ellerotta.ktproto.session.MigrateException
import cn.ellerotta.ktproto.session.MtProtoException
import cn.ellerotta.ktproto.session.RpcException
import cn.ellerotta.ktproto.session.TransportErrorException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap

/**
 * one downloaded part of a file
 *
 * @property offset position of [bytes] in the file
 * @property total expected size if it was given to [downloadFile], otherwise null
 */
public class FilePart(public val offset: Long, public val bytes: ByteArray, public val total: Long?) {
    /** bytes downloaded so far including this part */
    public val downloaded: Long get() = offset + bytes.size
}

/**
 * download part size while a download is slow: 128 kb, telegram android's part of a big file
 * (`FileLoadOperation.downloadChunkSizeBig`). it divides 1 mb, so every aligned part stays inside one
 * 1 mb chunk, and it is the range of a cdn file hash. on a slow link a part lands every few seconds
 * instead of every 10 to 40 s with 512 kb parts, which is how often a download's progress can move
 */
public const val DOWNLOAD_PART_SIZE: Int = 128 * 1024

/**
 * part size of a download whose parts arrive at [FAST_DOWNLOAD_BYTES_PER_SECOND] or more: 512 kb, telegram
 * android's `downloadChunkSizeBig` with its experimental parameters (`FileLoadOperation.updateParams`)
 */
internal const val LARGE_DOWNLOAD_PART_SIZE: Int = 512 * 1024

/** a download whose parts arrived this fast over the last [PACE_WINDOW_NANOS] asks for [LARGE_DOWNLOAD_PART_SIZE] parts: 1 mb/s */
internal const val FAST_DOWNLOAD_BYTES_PER_SECOND: Long = 1024L * 1024

/** a download of large parts that slowed below this goes back to [DOWNLOAD_PART_SIZE] parts: 256 kb/s */
internal const val SLOW_DOWNLOAD_BYTES_PER_SECOND: Long = 256L * 1024

/**
 * downloads a file with `upload.getFile` on the download sessions of its dc, following
 * `FILE_MIGRATE_X` to the dc that stores the file
 *
 * with a known [size] up to [parallel] parts are in flight, taking turns on the four download
 * sessions (connections) of the dc, as telegram android spreads them over its download
 * connections (`FileLoadOperation`: `ConnectionTypeDownload | (requestsCount % downloadConnectionsCount) << 16`).
 * parts are [DOWNLOAD_PART_SIZE] at first; once they arrive at 1 mb/s or more the download asks
 * for 512 kb parts from the next 512 kb boundary on, and for small ones again below 256 kb/s,
 * so a fast link carries 4 mb in flight while a slow one still sees its progress move every few
 * seconds. without [size] parts are fetched one by one until a short part; with it a short part
 * before [size], like a part longer than asked for, fails the download with [MtProtoException].
 * parts are emitted in file order either way, so at most [parallel] parts are held in memory. the download starts at
 * [offset] (to resume or seek): requests start at the [DOWNLOAD_PART_SIZE] boundary below it and
 * the first part is cut to begin exactly at [offset]. a part that fails with a server error
 * (-503 `Timeout`, 5xx) or a transport error is asked for again with a growing delay (up to
 * 10 s) for as long as the flow is collected, unless [retries] limits the failures in a row;
 * flood waits are waited out, also beyond the client's threshold, and not counted. telegram
 * android does the same for its file requests (tgnet's `ConnectionsManager` retries 500 and
 * negative codes without end and waits out `FLOOD_WAIT_X`)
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
 * [DownloadPriority.Normal] one, and a normal one running past the limit asks for no new part until it
 * has a slot again, as telegram android's `FileLoaderPriorityQueue` pauses what falls behind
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
    val download = Download(this@downloadFile, location, dcId ?: homeDcId, size, retries, refresh, cdn)
    val queue = downloadQueues.queue(dcId ?: homeDcId, large = size != null && size > LARGE_DOWNLOAD_SIZE)
    val turn = queue.enter(priority)
    try {
        turn.await()
        coroutineScope {
            // a failed part surfaces only when its turn to be emitted comes, after every earlier part
            val workers = CoroutineScope(coroutineContext + SupervisorJob(coroutineContext.job))
            val slots = Semaphore(if (size == null) 1 else parallel)
            val parts = Channel<RequestedPart>(Channel.UNLIMITED)
            val pace = DownloadPace()
            workers.launch {
                var next = offset - offset % DOWNLOAD_PART_SIZE
                var requests = 0
                while (size == null || next < size) {
                    slots.acquire()
                    // paused for files of a higher priority: the parts in flight arrive, no new one is asked for
                    turn.await()
                    val partOffset = next
                    val limit = if (size != null && pace.fast && partOffset % LARGE_DOWNLOAD_PART_SIZE == 0L) LARGE_DOWNLOAD_PART_SIZE else DOWNLOAD_PART_SIZE
                    val session = downloadSessions[requests++ % downloadSessions.size]
                    parts.send(RequestedPart(partOffset, limit, workers.async { download.part(partOffset, limit, session).also { pace.arrived(it.size) } }))
                    next += limit
                }
                parts.close()
            }
            try {
                for (part in parts) {
                    val bytes = part.bytes.await()
                    val skip = (offset - part.offset).coerceIn(0L, bytes.size.toLong()).toInt()
                    if (bytes.size > skip) emit(FilePart(part.offset + skip, if (skip == 0) bytes else bytes.copyOfRange(skip, bytes.size), size))
                    if (bytes.size < part.limit) break
                    slots.release()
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

/** the download sessions of a dc that the parts of a file take turns on */
private val downloadSessions = TelegramClient.Kind.entries.filter { it.download }

/**
 * how fast the parts of one download arrive, over the arrivals of about the last [PACE_WINDOW_NANOS]:
 * [fast] from [FAST_DOWNLOAD_BYTES_PER_SECOND] until it falls below [SLOW_DOWNLOAD_BYTES_PER_SECOND]
 */
internal class DownloadPace(private val now: () -> Long = System::nanoTime) {
    private val times = ArrayDeque<Long>()
    private val sizes = ArrayDeque<Int>()
    private var bytes = 0L

    /** whether the download asks for large parts */
    @Volatile var fast: Boolean = false
        private set

    /** a part of [size] bytes arrived */
    @Synchronized fun arrived(size: Int) {
        val at = now()
        times.addLast(at)
        sizes.addLast(size)
        bytes += size
        while (at - times.first() > PACE_WINDOW_NANOS) {
            times.removeFirst()
            bytes -= sizes.removeFirst()
        }
        val span = at - times.first()
        if (span < MIN_PACE_SPAN_NANOS) return
        // the bytes that arrived after the first arrival of the window, over the time since it
        val rate = (bytes - sizes.first()) * 1_000_000_000L / span
        fast = rate >= if (fast) SLOW_DOWNLOAD_BYTES_PER_SECOND else FAST_DOWNLOAD_BYTES_PER_SECOND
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
 * how soon [downloadFile] gets a slot of its dc's queue: telegram android loads thumbnails and stickers with
 * `FileLoader.PRIORITY_HIGH`, other files with `PRIORITY_NORMAL`
 */
public enum class DownloadPriority {
    /** files in their order of asking */
    Normal,

    /** small files a screen waits for (stickers, thumbnails): before every normal one, the newest first */
    High,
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
 * the files of one queue in the order they get slots, telegram android's `FileLoaderPriorityQueue`: high ones first,
 * the newest of them first (each `PRIORITY_HIGH` load counts its value up), then normal ones in their order of asking.
 * the first [limit] have a slot; the others wait, and one that ran and fell behind waits before its next part
 */
internal class DownloadQueue(private val limit: () -> Int) {
    /** one file's place in the queue */
    class Turn {
        val running = MutableStateFlow(false)

        /** returns once the file has a slot */
        suspend fun await() {
            running.first { it }
        }
    }

    private val turns = ArrayList<Turn>()

    fun enter(priority: DownloadPriority): Turn = synchronized(turns) {
        val turn = Turn()
        if (priority == DownloadPriority.High) turns.add(0, turn) else turns.add(turn)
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

/** at most this many parts of one file are in flight, and as many by default: telegram android's `maxDownloadRequestsBig` with its experimental parameters */
public const val MAX_PARALLEL_DOWNLOADS: Int = 8

/** state shared by the parts of one download: the dc that has the file, the current location, the cdn */
private class Download(
    private val client: TelegramClient,
    location: TypeInputFileLocation,
    @Volatile private var dc: Int,
    private val size: Long?,
    private val retries: Int,
    private val refresh: (suspend () -> TypeInputFileLocation)?,
    cdn: Boolean,
) {
    private class Reference(val location: TypeInputFileLocation, val generation: Int)

    @Volatile private var reference = Reference(location, 0)
    private val refreshLock = Mutex()

    @Volatile private var cdnAllowed = cdn
    @Volatile private var cdnDownload: CdnDownload? = null
    private val premium = PremiumWaitNotice(upload = false)

    /** the [limit] bytes at [offset], asked for on the download [session] of the file's dc (or of the cdn) */
    suspend fun part(offset: Long, limit: Int, session: TelegramClient.Kind): ByteArray {
        var failures = 0
        var migrations = 0
        var refreshes = 0
        var clusterRefreshes = 0
        while (true) {
            cdnDownload?.let { redirected -> fromCdn(redirected, offset, limit, session)?.let { return it } }
            val used = reference
            val target = dc
            val generation = client.configGeneration
            try {
                val request = GetFile(cdnSupported = cdnAllowed, location = used.location, offset = offset, limit = limit)
                when (val result = client.invokeOn(target, request, session)) {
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
                        fromCdn(redirected, offset, limit, session)?.let { return it }
                    }
                }
            } catch (e: MigrateException) {
                if (e.kind != "FILE" || ++migrations > MAX_FILE_MIGRATIONS) throw e
                dc = e.dcId
            } catch (e: FloodWaitException) {
                // the part is repeated after the wait, however long, while the download is wanted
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
            }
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

/** a part may refresh the file reference twice: once for itself, once when another part refreshed it at the same time */
private const val MAX_REFRESHES_PER_PART = 2
