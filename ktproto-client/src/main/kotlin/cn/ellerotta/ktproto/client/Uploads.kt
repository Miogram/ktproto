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
 * were before (journal 0196), so a fast path with a long round trip stays as fast. an upload starts with
 * [START_UPLOAD_WINDOW] and grows to it only while its parts come back quickly ([UploadWindow])
 */
public const val MAX_PARALLEL_UPLOADS: Int = 64

/** the parts in flight an upload starts with, before it knows how fast its parts get through */
internal const val START_UPLOAD_WINDOW: Int = 2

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
     * [partSize] bytes of the upload's [fileId] just arrived (-1: the parts a resumed upload started with, see [UploadResume])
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
 * above. the parts are [UPLOAD_PART_SIZE], larger only to stay within [MAX_UPLOAD_PARTS]. up to [parallel] parts are in
 * flight once they come back quickly, fewer while they are slow, one while a session of the upload or the main session of
 * the dc gets no answer ([UploadWindow]). failed parts are retried up to [retries] times (network errors, server errors
 * such as -503, short flood waits); `FLOOD_PREMIUM_WAIT_X` is waited out without counting. with
 * [TransferOptions.unthrottled] (see [setTransferOptions]) [UNTHROTTLED_PARALLEL_UPLOADS] parts of [MAX_UPLOAD_PART_SIZE] are in
 * flight over eight upload sessions instead. the last event is [Upload.Done]
 *
 * with [resume] from an earlier upload of the same bytes only the parts it has not [UploadResume.saved] go, under its file
 * id; a resume that does not fit the file is ignored. the server keeps the parts for a while only; if using the file fails
 * with `FILE_PART_X_MISSING`, upload it again without one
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
    val partSize = resumed?.partSize ?: if (options.unthrottled) MAX_UPLOAD_PART_SIZE else uploadPartSize(source.size)
    val parts = ((source.size + partSize - 1) / partSize).toInt()
    val big = source.size > BIG_FILE_SIZE
    val fileId = resumed?.fileId ?: SecureRandomSource().nextLong()
    val md5 = if (big) null else md5Of(source)
    val saved = resumed?.saved.orEmpty()
    val todo = (0 until parts).filter { it !in saved }
    val next = AtomicInteger(0)
    val uploaded = AtomicLong(saved.sumOf { partLength(source.size, partSize, it).toLong() })
    if (saved.isNotEmpty()) send(Upload.Progress(uploaded.get(), source.size, 0, fileId, partSize))
    val premium = PremiumWaitNotice(upload = true)
    val sessions = uploadSessions.take(options.fileSessions)
    val lanes = Lanes(sessions.size)
    val most = if (options.unthrottled) UNTHROTTLED_PARALLEL_UPLOADS else parallel
    val window = UploadWindow(most, adaptive = !options.unthrottled, targetNanos = config.session.answerTimeoutMillis * 1_000_000L / 3)
    val dcId = homeDcId
    val workers = List(minOf(most, todo.size)) {
        launch {
            while (next.get() < todo.size) {
                window.enter { struggling(dcId, sessions) }
                val index = next.getAndIncrement()
                if (index >= todo.size) {
                    window.leave()
                    break
                }
                val part = todo[index]
                val bytes = source.read(part.toLong() * partSize, partLength(source.size, partSize, part))
                val request = if (big) SaveBigFilePart(fileId, part, parts, bytes) else SaveFilePart(fileId, part, bytes)
                val lane = lanes.take()
                val started = System.nanoTime()
                val still = try {
                    savePart(request, sessions[lane], retries, premium)
                    window.answered(System.nanoTime() - started)
                } finally {
                    lanes.release(lane)
                    window.leave()
                }
                send(Upload.Progress(uploaded.addAndGet(bytes.size.toLong()), source.size, still, fileId, partSize, part))
            }
        }
    }
    workers.forEach { it.join() }
    val file = if (big) InputFileBig(fileId, parts, name) else InputFile(fileId, parts, name, md5!!)
    send(Upload.Done(file, source.size))
}

/** the part size of a file of [size] bytes: [UPLOAD_PART_SIZE], doubled while the file would need more than [MAX_UPLOAD_PARTS] */
internal fun uploadPartSize(size: Long): Int {
    var part = UPLOAD_PART_SIZE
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
 * how many parts of one upload may be in flight. an [adaptive] window starts at [START_UPLOAD_WINDOW] and takes two more
 * for each part answered within [targetNanos] (a third of the session's answer timeout), up to [most]; a part that took
 * longer halves it, at least to one, once for each window's worth of answers. whatever its size, one part goes at a time
 * while a session of the upload or the main session of the dc gets no answer
 * ([cn.ellerotta.ktproto.session.MtProtoSession.gettingThrough]). a slow uplink then carries a few seconds' worth of parts,
 * each answered well within the answer timeout, instead of every part queued behind the others and the connection taken
 * for dead before any of them got through; a fast one grows to [most] within a few round trips, like tcp's slow start
 */
internal class UploadWindow(private val most: Int, private val adaptive: Boolean, private val targetNanos: Long) {
    @Volatile var size: Int = if (adaptive) minOf(START_UPLOAD_WINDOW, most) else most
        private set

    private val flying = AtomicInteger()
    private val changes = MutableStateFlow(0)

    // answers since the window was last halved
    private var sinceCut = 0

    /** waits until one more part fits the window, then counts it in flight until [leave] */
    suspend fun enter(struggling: suspend () -> Boolean) {
        while (true) {
            val seen = changes.value
            val limit = if (adaptive && struggling()) 1 else size
            val now = flying.get()
            if (now < limit) {
                if (flying.compareAndSet(now, now + 1)) return
                continue
            }
            // a part coming back, or a while later for sessions that get through again
            withTimeoutOrNull(STRUGGLE_RECHECK_MILLIS) { changes.first { it != seen } }
        }
    }

    /** a part left the flight, answered or not */
    fun leave() {
        flying.decrementAndGet()
        changes.update { it + 1 }
    }

    /** a part was answered [latencyNanos] after it went out; the other parts in flight */
    @Synchronized fun answered(latencyNanos: Long): Int {
        if (adaptive) {
            sinceCut++
            if (latencyNanos <= targetNanos) {
                size = minOf(size + 2, most)
            } else if (sinceCut >= size) {
                // the parts that went out with the larger window come back slow as well: one cut for all of them
                size = maxOf(size / 2, 1)
                sinceCut = 0
            }
        }
        return flying.get() - 1
    }
}

/** how often a full [UploadWindow] looks again whether its sessions get through, when no part comes back meanwhile */
private const val STRUGGLE_RECHECK_MILLIS = 1_000L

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
