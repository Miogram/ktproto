package cn.ellerotta.ktproto.client

import cn.ellerotta.ktproto.api.functions.upload.SaveBigFilePart
import cn.ellerotta.ktproto.api.functions.upload.SaveFilePart
import cn.ellerotta.ktproto.api.types.InputFile
import cn.ellerotta.ktproto.api.types.InputFileBig
import cn.ellerotta.ktproto.api.types.TypeInputFile
import cn.ellerotta.ktproto.crypto.SecureRandomSource
import cn.ellerotta.ktproto.session.MtProtoException
import cn.ellerotta.ktproto.session.RpcException
import cn.ellerotta.ktproto.session.TransportErrorException
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * upload part size: 128 kb, the part telegram android's `FileUploadOperation` starts from, which a slow uplink gets through
 * within the session's answer timeout; larger only for a file that would need more than [MAX_UPLOAD_PARTS] parts
 */
public const val UPLOAD_PART_SIZE: Int = 128 * 1024

/** the largest upload part telegram takes, 512 kb, which unthrottled uploads ([TransferOptions.unthrottled]) use */
public const val MAX_UPLOAD_PART_SIZE: Int = 512 * 1024

/** files above this size are uploaded with `upload.saveBigFilePart` */
public const val BIG_FILE_SIZE: Long = 10L * 1024 * 1024

/** at most this many parts per file (2 gb with 512 kb parts; premium accounts may use 8000) */
public const val MAX_UPLOAD_PARTS: Int = 4000

/**
 * at most this many parts of one file are in flight, and as many by default: 8 mb of 128 kb parts, what 16 parts of 512 kb
 * were before (journal 0196), so a fast path with a long round trip stays as fast. the uploads of a dc keep only what
 * their uplink carries in about two seconds in flight together ([Uplink])
 */
public const val MAX_PARALLEL_UPLOADS: Int = 64

/** the part size on a slow uplink: 32 kb, as telegram android's `FileUploadOperation` uses on a slow network */
internal const val SLOW_UPLOAD_PART_SIZE: Int = 32 * 1024

/** an uplink that carries less than this, 32 kb/s, is slow: its uploads go in [SLOW_UPLOAD_PART_SIZE] parts */
internal const val SLOW_UPLINK_BYTES_PER_SECOND: Long = 32L * 1024

/** a file up to this size takes [SLOW_UPLOAD_PART_SIZE] parts while the pace of the uplink is not known: 32 of them at most */
internal const val SMALL_UPLOAD_SIZE: Long = 1024L * 1024

/** an upload in parts larger than [SLOW_UPLOAD_PART_SIZE] that finds the uplink slow after this many parts starts over in smaller ones */
internal const val START_OVER_AFTER_PARTS: Int = 2

/** random-access bytes of a file to upload; [read] may be called from several coroutines at once */
public interface UploadSource {
    /** size in bytes, at least 1 */
    public val size: Long

    /** [length] bytes starting at [offset] */
    public suspend fun read(offset: Long, length: Int): ByteArray

    public companion object {
        /** uploads [bytes] */
        public fun of(bytes: ByteArray): UploadSource = object : UploadSource {
            override val size: Long = bytes.size.toLong()

            override suspend fun read(offset: Long, length: Int): ByteArray = bytes.copyOfRange(offset.toInt(), offset.toInt() + length)
        }

        /** uploads [file], read with one shared random-access handle */
        public fun of(file: java.io.File): UploadSource = object : UploadSource {
            private val lock = Mutex()
            override val size: Long = file.length()

            override suspend fun read(offset: Long, length: Int): ByteArray = lock.withLock {
                RandomAccessFile(file, "r").use { raf ->
                    raf.seek(offset)
                    ByteArray(length).also { raf.readFully(it) }
                }
            }
        }
    }
}

/** what [uploadFile] reports */
public sealed interface Upload {
    /**
     * [uploaded] of [total] bytes are on the server, with [inFlight] parts of the file still on their way: part [part] of
     * [partSize] bytes of the upload's [fileId] just arrived (-1: the parts a resumed upload started with, see [UploadResume],
     * or none when an upload starts over in smaller parts under a new [fileId], see [uploadFile])
     */
    public class Progress(
        public val uploaded: Long,
        public val total: Long,
        public val inFlight: Int = 0,
        public val fileId: Long = 0,
        public val partSize: Int = 0,
        public val part: Int = -1,
    ) : Upload

    /** every part is on the server; pass [file] to `messages.sendMedia`, `photos.uploadProfilePhoto` and the like */
    public class Done(public val file: TypeInputFile, public val total: Long) : Upload
}

/**
 * the parts of a file telegram already has from an upload that stopped: its [fileId] and [partSize] as [Upload.Progress]
 * reported them and the numbers of the parts it [saved]. telegram keeps the parts for a while only
 */
public class UploadResume(public val fileId: Long, public val partSize: Int, public val saved: Set<Int>)

/**
 * uploads [source] as [name] to the home dc on the four upload sessions (connections) of the dc, each part on the session
 * with the fewest parts of the file in flight, as telegram android spreads them over its upload connections
 * (`FileUploadOperation`): `upload.saveFilePart` with an md5 for files up to [BIG_FILE_SIZE], `upload.saveBigFilePart`
 * above. the parts are [UPLOAD_PART_SIZE], larger only to stay within [MAX_UPLOAD_PARTS]; 32 kb on an uplink known to
 * carry less than 32 kb/s, and for a file up to 1 mb while that is not known yet ([Uplink.partSize]). up to [parallel]
 * parts are in flight, as many as the uplink of the dc carries in about two seconds with the other uploads of the dc, at
 * least one; one while a session of the upload or the main session of the dc gets no answer, and none while a call of the
 * main session waits for its answer ([Uplink]). an upload in larger parts that finds the uplink slow after its first two
 * parts, with no more than a quarter of the file up, starts over once in 32 kb parts under a new file id: an
 * [Upload.Progress] of 0 bytes with part -1 and the new [Upload.Progress.fileId] says so. failed parts are retried up to
 * [retries] times (network errors, server errors such as -503, short flood waits); `FLOOD_PREMIUM_WAIT_X` is waited out
 * without counting. with [TransferOptions.unthrottled] (see [setTransferOptions]) [UNTHROTTLED_PARALLEL_UPLOADS] parts of
 * [MAX_UPLOAD_PART_SIZE] are in flight over eight upload sessions instead, whatever the uplink. the last event is
 * [Upload.Done]
 *
 * with [resume] from an earlier upload of the same bytes only the parts it has not [UploadResume.saved] go, under its file
 * id and part size; a resume that does not fit the file is ignored. the server keeps the parts for a while only; if using
 * the file fails with `FILE_PART_X_MISSING`, upload it again without one
 *
 * see https://core.telegram.org/api/files#uploading-files
 */
public fun TelegramClient.uploadFile(
    name: String,
    source: UploadSource,
    parallel: Int = MAX_PARALLEL_UPLOADS,
    retries: Int = 3,
    resume: UploadResume? = null,
): Flow<Upload> = channelFlow {
    require(source.size > 0) { "cannot upload an empty file" }
    require(parallel in 1..MAX_PARALLEL_UPLOADS) { "parallel must be 1..$MAX_PARALLEL_UPLOADS" }
    require(source.size <= MAX_UPLOAD_PARTS.toLong() * MAX_UPLOAD_PART_SIZE) { "file too big: ${source.size} bytes" }
    val options = transferOptions
    val resumed = resume?.takeIf { it.fits(source.size) }
    val dcId = homeDcId
    // an unthrottled upload goes as fast as it can, whatever the uplink
    val uplink = if (options.unthrottled) null else this@uploadFile.uplink(dcId)
    val big = source.size > BIG_FILE_SIZE
    val md5 = if (big) null else md5Of(source)
    var partSize = resumed?.partSize ?: uplink?.partSize(source.size) ?: MAX_UPLOAD_PART_SIZE
    var fileId = resumed?.fileId ?: SecureRandomSource().nextLong()
    var saved = resumed?.saved.orEmpty()
    // a resumed upload keeps the part size its parts on the server have
    var mayStartOver = resumed == null && uplink != null && partSize > SLOW_UPLOAD_PART_SIZE
    val premium = PremiumWaitNotice(upload = true)
    val sessions = uploadSessions.take(options.fileSessions)
    val most = if (options.unthrottled) UNTHROTTLED_PARALLEL_UPLOADS else parallel
    while (true) {
        val size = partSize
        val id = fileId
        val parts = ((source.size + size - 1) / size).toInt()
        val todo = (0 until parts).filter { it !in saved }
        val next = AtomicInteger(0)
        val uploaded = AtomicLong(saved.sumOf { partLength(source.size, size, it).toLong() })
        if (saved.isNotEmpty()) send(Upload.Progress(uploaded.get(), source.size, 0, id, size))
        val lanes = Lanes(sessions.size)
        val flying = AtomicInteger()
        val answered = AtomicInteger()
        val startOver = AtomicBoolean()
        val checkStartOver = mayStartOver
        coroutineScope {
            repeat(minOf(most, todo.size)) {
                launch {
                    while (!startOver.get()) {
                        val ticket = uplink?.enter(size) { struggling(dcId, sessions) }
                        val index = next.getAndIncrement()
                        if (index >= todo.size || startOver.get()) {
                            ticket?.leave()
                            break
                        }
                        val part = todo[index]
                        val bytes = source.read(part.toLong() * size, partLength(source.size, size, part))
                        val request = if (big) SaveBigFilePart(id, part, parts, bytes) else SaveFilePart(id, part, bytes)
                        val lane = lanes.take()
                        flying.incrementAndGet()
                        try {
                            savePart(request, sessions[lane], retries, premium)
                            ticket?.answered()
                        } finally {
                            lanes.release(lane)
                            flying.decrementAndGet()
                            ticket?.leave()
                        }
                        val done = uploaded.addAndGet(bytes.size.toLong())
                        send(Upload.Progress(done, source.size, flying.get(), id, size, part))
                        if (checkStartOver && answered.incrementAndGet() >= START_OVER_AFTER_PARTS && done <= source.size / 4 &&
                            uplink!!.slow() && startOver.compareAndSet(false, true)
                        ) {
                            // the parts in flight are given up: the upload goes again from its first byte in small parts
                            this@coroutineScope.coroutineContext.cancelChildren()
                        }
                    }
                }
            }
        }
        if (!startOver.get()) {
            val file = if (big) InputFileBig(id, parts, name) else InputFile(id, parts, name, md5!!)
            send(Upload.Done(file, source.size))
            return@channelFlow
        }
        config.logger?.log("the uplink of dc $dcId carries ${uplink!!.rate()} bytes/s: the upload of $name starts over in ${SLOW_UPLOAD_PART_SIZE / 1024} kb parts")
        partSize = uploadPartSize(source.size, slow = true)
        fileId = SecureRandomSource().nextLong()
        saved = emptySet()
        mayStartOver = false
        send(Upload.Progress(0, source.size, 0, fileId, partSize))
    }
}

/**
 * the part size of a file of [size] bytes: [UPLOAD_PART_SIZE], [SLOW_UPLOAD_PART_SIZE] on a [slow] uplink, doubled while
 * the file would need more than [MAX_UPLOAD_PARTS]
 */
internal fun uploadPartSize(size: Long, slow: Boolean = false): Int {
    var part = if (slow) SLOW_UPLOAD_PART_SIZE else UPLOAD_PART_SIZE
    while (part < MAX_UPLOAD_PART_SIZE && (size + part - 1) / part > MAX_UPLOAD_PARTS) part *= 2
    return part
}

private fun partLength(size: Long, partSize: Int, part: Int): Int = minOf(partSize.toLong(), size - part.toLong() * partSize).toInt()

/** whether this resume can go on with a file of [size] bytes: a part size telegram takes, and parts of the file */
private fun UploadResume.fits(size: Long): Boolean {
    if (partSize < 1024 || partSize % 1024 != 0 || MAX_UPLOAD_PART_SIZE % partSize != 0) return false
    val parts = (size + partSize - 1) / partSize
    return parts <= MAX_UPLOAD_PARTS && saved.all { it >= 0 && it < parts }
}

/**
 * the uplink of a dc as its uploads find it ([TelegramClient.uplink]), and the calls of its main session waiting for an
 * answer. its pace is what the uploads of the dc got answered while a part was in flight over the time the part was: the
 * most of the samples of the last [RATE_WINDOW_NANOS], else the last one if it is younger than [RATE_MEMORY_NANOS]. the
 * uploads keep as many bytes in flight together as that pace carries in [PACE_NANOS], one part while it is not known,
 * and always at least one part; one part while a session of the upload or the main session of the dc gets no
 * answer ([cn.ellerotta.ktproto.session.MtProtoSession.gettingThrough]). no new part goes while a call of the main
 * session has waited for its answer longer than [HOLD_AFTER_NANOS] (from its start on a slow uplink), until it has
 * waited [HOLD_MOST_NANOS]
 *
 * a mobile uplink that carries 12 kb/s, or nothing for a while, so has one small part out at a time, behind which a
 * message or a read waits a few seconds at most, not a queue of parts; a stall leaves that one part waiting, and the first
 * part answered quickly afterwards takes the pace back up. a fast one grows from the first answers like tcp's slow start,
 * each round trip letting out two seconds' worth of what the parts in flight brought back in it
 */
internal class Uplink(private val now: () -> Long = System::nanoTime) {
    /** a part in flight, from [enter] to [leave] */
    inner class Part(val bytes: Int, val sentAt: Long, val deliveredBefore: Long) {
        /** the part was answered: a pace sample of the bytes answered while it was in flight */
        fun answered() = answered(this)

        /** the part left the flight, answered or not */
        fun leave() = leave(this)
    }

    private var flyingBytes = 0L
    private var flyingParts = 0

    // the bytes of every part answered so far
    private var delivered = 0L

    // pace samples, oldest first: when, bytes per second
    private val samples = ArrayDeque<LongArray>()

    // the calls of the main session waiting for their answer: when each started
    private val mainCalls = ConcurrentHashMap<Long, Long>()
    private val callIds = AtomicLong()
    private val changes = MutableStateFlow(0L)

    /** the bytes per second the uplink carries, null while not known */
    @Synchronized fun rate(): Long? {
        val t = now()
        while (samples.size > 1 && t - samples.first()[0] > RATE_WINDOW_NANOS) samples.removeFirst()
        val last = samples.lastOrNull() ?: return null
        if (t - last[0] > RATE_WINDOW_NANOS) return last[1].takeIf { t - last[0] <= RATE_MEMORY_NANOS }
        return samples.maxOf { it[1] }
    }

    /** whether the uplink is known to carry less than [SLOW_UPLINK_BYTES_PER_SECOND] */
    fun slow(): Boolean = rate()?.let { it < SLOW_UPLINK_BYTES_PER_SECOND } ?: false

    /** the part size of a new upload of [size] bytes; while the pace is not known small parts cost a small file nothing */
    fun partSize(size: Long): Int {
        val rate = rate()
        return uploadPartSize(size, slow = if (rate == null) size <= SMALL_UPLOAD_SIZE else rate < SLOW_UPLINK_BYTES_PER_SECOND)
    }

    /** the bytes the uploads may have in flight together, at least a part of [bytes] */
    private fun budget(bytes: Int): Long {
        val rate = rate() ?: return bytes.toLong()
        return maxOf(bytes.toLong(), rate * PACE_NANOS / 1_000_000_000)
    }

    /** waits until a part of [bytes] may go, then counts it in flight until [leave] */
    suspend fun enter(bytes: Int, struggling: suspend () -> Boolean): Part {
        while (true) {
            val seen = changes.value
            val alone = struggling()
            val wait = synchronized(this) {
                val t = now()
                val held = heldFor(t)
                if (held == 0L && (flyingParts == 0 || !alone && flyingBytes + bytes <= budget(bytes))) {
                    flyingParts++
                    flyingBytes += bytes
                    return Part(bytes, t, delivered)
                }
                if (held > 0) minOf(held, RECHECK_NANOS) else RECHECK_NANOS
            }
            // a part coming back, a main call answered, or a while later for sessions that get through again
            withTimeoutOrNull((wait + 999_999) / 1_000_000) { changes.first { it != seen } }
        }
    }

    @Synchronized private fun answered(part: Part) {
        val t = now()
        delivered += part.bytes
        val took = maxOf(t - part.sentAt, MIN_SAMPLE_NANOS)
        samples.addLast(longArrayOf(t, (delivered - part.deliveredBefore) * 1_000_000_000 / took))
        rate()
    }

    private fun leave(part: Part) {
        synchronized(this) {
            flyingParts--
            flyingBytes -= part.bytes
        }
        changes.update { it + 1 }
    }

    /** a call of the main session went out; [mainCallEnded] with what this returns once it ended */
    fun mainCallStarted(): Long = callIds.incrementAndGet().also { mainCalls[it] = now() }

    fun mainCallEnded(call: Long) {
        if (mainCalls.remove(call) != null) changes.update { it + 1 }
    }

    /** how much longer a main call waiting at [t] holds new parts; 0 if none does */
    private fun heldFor(t: Long): Long {
        val after = if (slow()) 0L else HOLD_AFTER_NANOS
        var held = 0L
        for (started in mainCalls.values) {
            val waited = t - started
            if (waited >= after && waited < HOLD_MOST_NANOS) held = maxOf(held, HOLD_MOST_NANOS - waited)
        }
        return held
    }
}

/** the pace of an uplink is the most it carried over about this long, 10 s */
private const val RATE_WINDOW_NANOS = 10_000_000_000L

/** after this long without a sample, 5 min, the pace of an uplink is not known any more */
private const val RATE_MEMORY_NANOS = 300_000_000_000L

/** the uploads of a dc keep what their uplink carries in this long in flight, 2 s */
private const val PACE_NANOS = 2_000_000_000L

/** a call of the main session waiting this long, 1 s, holds new parts (from its start on a slow uplink) */
private const val HOLD_AFTER_NANOS = 1_000_000_000L

/** a call of the main session holds new parts until it has waited this long, 10 s */
private const val HOLD_MOST_NANOS = 10_000_000_000L

/** the shortest time a pace sample counts a part in flight */
private const val MIN_SAMPLE_NANOS = 1_000_000L

/** how often [Uplink.enter] looks again when nothing changed: sessions may get through again, a main call stop holding */
private const val RECHECK_NANOS = 1_000_000_000L

/** the upload sessions of a dc that the parts of a file take turns on, the first [FILE_SESSIONS] unless unthrottled */
private val uploadSessions = TelegramClient.Kind.entries.filter { it.upload }

private suspend fun TelegramClient.savePart(request: cn.ellerotta.ktproto.tl.TlFunction<Boolean>, session: TelegramClient.Kind, retries: Int, premium: PremiumWaitNotice) {
    var attempt = 0
    var clusterRefreshes = 0
    while (true) {
        val dcId = homeDcId
        val generation = configGeneration
        try {
            if (!invokeOn(dcId, request, session)) throw MtProtoException("the server refused an upload part")
            return
        } catch (e: RpcException) {
            if (e.errorMessage != CLUSTER_INVALID) {
                attempt = backOff(e, attempt, retries, premium)
            } else {
                if (++clusterRefreshes > MAX_CLUSTER_REFRESHES) throw e
                clusterInvalid(dcId, generation)
            }
        } catch (e: TransportErrorException) {
            attempt = backOff(e, attempt, retries, premium)
        }
    }
}

private suspend fun md5Of(source: UploadSource): String {
    val digest = MessageDigest.getInstance("MD5")
    var offset = 0L
    while (offset < source.size) {
        val length = minOf(UPLOAD_PART_SIZE.toLong(), source.size - offset).toInt()
        digest.update(source.read(offset, length))
        offset += length
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
}
