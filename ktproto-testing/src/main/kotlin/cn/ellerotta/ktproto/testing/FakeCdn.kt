package cn.ellerotta.ktproto.testing

import cn.ellerotta.ktproto.api.functions.upload.GetCdnFile
import cn.ellerotta.ktproto.api.types.DcOption
import cn.ellerotta.ktproto.api.types.FileHash
import cn.ellerotta.ktproto.api.types.upload.CdnFile
import cn.ellerotta.ktproto.api.types.upload.CdnFileReuploadNeeded
import cn.ellerotta.ktproto.api.types.upload.FileCdnRedirect
import cn.ellerotta.ktproto.crypto.AesCtr
import cn.ellerotta.ktproto.crypto.sha256
import cn.ellerotta.ktproto.tl.TlWriter
import kotlinx.coroutines.CompletableDeferred
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random

/**
 * the cdn dc of a [FakeCluster] (see [FakeCluster.enableCdn]): its own rsa key, announced with
 * the `cdn` flag, serves the file encrypted with aes-256-ctr through `upload.getCdnFile` and
 * nothing else. the master dcs hand out the redirect, the hashes and the reuploads, like the real
 * servers
 */
public class FakeCdn internal constructor(private val file: ByteArray) : AutoCloseable {
    /** the key of the cdn dc, published by `help.getCdnConfig` of the master dcs */
    public val serverKey: FakeServerKey = FakeServerKey.generate()

    /** the cdn dc */
    public val server: FakeTelegramServer = FakeTelegramServer(dcId = DC_ID, key = serverKey)

    private val encryptionKey = Random(7).nextBytes(32)
    private val encryptionIv = Random(8).nextBytes(16)
    private val encrypted = AesCtr(encryptionKey, encryptionIv.copyOf().also { it.fill(0, 12, 16) }).process(file)

    /** the `file_token` of the redirect; [expireFileToken] replaces it */
    @Volatile public var fileToken: ByteArray = Random(9).nextBytes(16)
        private set

    /** sha-256 of every 128 kb range of the plaintext */
    public val hashes: List<FileHash> = (file.indices step HASH_RANGE).map { start ->
        val end = minOf(start + HASH_RANGE, file.size)
        FileHash(offset = start.toLong(), limit = end - start, hash = sha256(file.copyOfRange(start, end)))
    }

    /** offsets of hash ranges the cdn does not have; parts touching them get `upload.cdnFileReuploadNeeded`, a reupload brings back the whole file */
    public val missingRanges: MutableSet<Long> = ConcurrentHashMap.newKeySet()

    /** the size of the `request_token`s the cdn hands out with `upload.cdnFileReuploadNeeded` */
    @Volatile public var requestTokenSize: Int = 16

    /** part offsets the cdn answers with one flipped byte */
    public val tamperedOffsets: MutableSet<Long> = ConcurrentHashMap.newKeySet()

    /** offsets of the parts the cdn served */
    public val servedOffsets: MutableList<Long> = CopyOnWriteArrayList()

    /** part offsets whose next `upload.getCdnFile` waits on the cdn until its deferred completes, then goes on with the file token of that moment */
    public val heldOffsets: MutableMap<Long, CompletableDeferred<Unit>> = ConcurrentHashMap()

    /** how many `upload.reuploadCdnFile` calls the master dcs accepted */
    public val reuploads: AtomicInteger = AtomicInteger()

    private val requestTokens = ConcurrentHashMap<String, LongRange>()

    init {
        server.dcOptions = listOf(DcOption(cdn = true, id = DC_ID, ipAddress = "127.0.0.1", port = server.port))
        server.rpc.on(GetCdnFile.CONSTRUCTOR_ID) { request ->
            val call = GetCdnFile.decode(request)
            heldOffsets.remove(call.offset)?.await()
            if (!call.fileToken.contentEquals(fileToken)) return@on FakeAnswer.Error(400, "FILE_TOKEN_INVALID")
            fileRangeError(call.offset, call.limit, precise = false)?.let { return@on FakeAnswer.Error(400, it) }
            val start = minOf(call.offset, file.size.toLong()).toInt()
            val end = minOf(start + call.limit, file.size)
            if (missingRanges.any { it < end && it + HASH_RANGE > start }) {
                val token = Random.nextBytes(requestTokenSize)
                requestTokens[token.toHex()] = start.toLong() until end.toLong()
                return@on FakeAnswer.Result(CdnFileReuploadNeeded(token))
            }
            val bytes = encrypted.copyOfRange(start, end)
            if (call.offset in tamperedOffsets && bytes.isNotEmpty()) bytes[bytes.size / 2] = (bytes[bytes.size / 2].toInt() xor 1).toByte()
            servedOffsets += call.offset
            FakeAnswer.Result(CdnFile(bytes))
        }
    }

    /** lets the token expire: the cdn and the master dcs answer `FILE_TOKEN_INVALID` for the old one */
    public fun expireFileToken() {
        fileToken = Random.nextBytes(16)
    }

    internal fun redirect(): FileCdnRedirect =
        FileCdnRedirect(DC_ID, fileToken, encryptionKey, encryptionIv, hashes.take(REDIRECT_HASHES))

    internal fun reupload(token: ByteArray, requestToken: ByteArray): FakeAnswer {
        if (!token.contentEquals(fileToken)) return FakeAnswer.Error(400, "FILE_TOKEN_INVALID")
        val range = requestTokens.remove(requestToken.toHex()) ?: return FakeAnswer.Error(400, "REQUEST_TOKEN_INVALID")
        missingRanges.clear()
        reuploads.incrementAndGet()
        return vector(hashes.filter { it.offset <= range.last && it.offset + it.limit > range.first })
    }

    internal fun hashesFrom(token: ByteArray, offset: Long): FakeAnswer {
        if (!token.contentEquals(fileToken)) return FakeAnswer.Error(400, "FILE_TOKEN_INVALID")
        return vector(hashes.filter { it.offset >= offset && it.offset < offset + HASHES_PER_CALL * HASH_RANGE })
    }

    private fun vector(hashes: List<FileHash>): FakeAnswer {
        val w = TlWriter()
        w.writeVector(hashes) { it.serialize(this) }
        return FakeAnswer.Raw(w.toByteArray())
    }

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

    override fun close() {
        server.close()
    }

    public companion object {
        /** id of the fake cdn dc */
        public const val DC_ID: Int = 203

        /** bytes covered by one hash */
        public const val HASH_RANGE: Int = 128 * 1024

        private const val REDIRECT_HASHES = 8
        private const val HASHES_PER_CALL = 8
    }
}
