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
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/** upload part size: the largest allowed, 512 kb divides 512 kb and is a multiple of 1 kb */
public const val UPLOAD_PART_SIZE: Int = 512 * 1024

/** files above this size are uploaded with `upload.saveBigFilePart` */
public const val BIG_FILE_SIZE: Long = 10L * 1024 * 1024

/** at most this many parts per file (2 gb with 512 kb parts; premium accounts may use 8000) */
public const val MAX_UPLOAD_PARTS: Int = 4000

/**
 * at most this many parts of one file are in flight, and as many by default: 8 mb of 512 kb parts, telegram android's
 * upload budget (`FileUploadOperation.maxUploadingKBytes`)
 */
public const val MAX_PARALLEL_UPLOADS: Int = 16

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
    /** [uploaded] of [total] bytes are on the server, with [inFlight] parts of the file still on their way */
    public class Progress(public val uploaded: Long, public val total: Long, public val inFlight: Int = 0) : Upload

    /** every part is on the server; pass [file] to `messages.sendMedia`, `photos.uploadProfilePhoto` and the like */
    public class Done(public val file: TypeInputFile, public val total: Long) : Upload
}

/**
 * uploads [source] as [name] to the home dc, [parallel] parts at a time on the four upload sessions
 * (connections) of the dc, each part on the session with the fewest parts of the file in flight, as
 * telegram android spreads them over its upload connections (`FileUploadOperation`):
 * `upload.saveFilePart` with an md5 for files up to [BIG_FILE_SIZE], `upload.saveBigFilePart`
 * above. failed parts are retried up to [retries] times (network errors, server errors such as
 * -503, short flood waits); `FLOOD_PREMIUM_WAIT_X` is waited out without counting. with
 * [TransferOptions.unthrottled] (see [setTransferOptions]) [MAX_PARALLEL_UPLOADS] parts are in flight over eight upload
 * sessions instead of [parallel] over four. the last event is [Upload.Done]
 *
 * the server keeps the parts for a while only; if using the file fails with
 * `FILE_PART_X_MISSING`, upload it again
 *
 * see https://core.telegram.org/api/files#uploading-files
 */
public fun TelegramClient.uploadFile(name: String, source: UploadSource, parallel: Int = MAX_PARALLEL_UPLOADS, retries: Int = 3): Flow<Upload> = channelFlow {
    require(source.size > 0) { "cannot upload an empty file" }
    require(parallel in 1..MAX_PARALLEL_UPLOADS) { "parallel must be 1..$MAX_PARALLEL_UPLOADS" }
    val parts = ((source.size + UPLOAD_PART_SIZE - 1) / UPLOAD_PART_SIZE).toInt()
    require(source.size <= MAX_UPLOAD_PARTS.toLong() * UPLOAD_PART_SIZE) { "file too big: ${source.size} bytes" }
    val big = source.size > BIG_FILE_SIZE
    val fileId = SecureRandomSource().nextLong()
    val md5 = if (big) null else md5Of(source)
    val next = AtomicInteger(0)
    val uploaded = AtomicLong(0)
    val premium = PremiumWaitNotice(upload = true)
    val options = transferOptions
    val sessions = uploadSessions.take(options.fileSessions)
    val lanes = Lanes(sessions.size)
    val flying = AtomicInteger()
    val workers = List(minOf(if (options.unthrottled) MAX_PARALLEL_UPLOADS else parallel, parts)) {
        launch {
            while (true) {
                val part = next.getAndIncrement()
                if (part >= parts) break
                val offset = part.toLong() * UPLOAD_PART_SIZE
                val bytes = source.read(offset, minOf(UPLOAD_PART_SIZE.toLong(), source.size - offset).toInt())
                val request = if (big) SaveBigFilePart(fileId, part, parts, bytes) else SaveFilePart(fileId, part, bytes)
                val lane = lanes.take()
                flying.incrementAndGet()
                val still = try {
                    savePart(request, sessions[lane], retries, premium)
                    flying.decrementAndGet()
                } finally {
                    lanes.release(lane)
                }
                send(Upload.Progress(uploaded.addAndGet(bytes.size.toLong()), source.size, still))
            }
        }
    }
    workers.forEach { it.join() }
    val file = if (big) InputFileBig(fileId, parts, name) else InputFile(fileId, parts, name, md5!!)
    send(Upload.Done(file, source.size))
}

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
