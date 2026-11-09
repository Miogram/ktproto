package cn.ellerotta.ktproto.client.secret

import cn.ellerotta.ktproto.api.types.EncryptedFile
import cn.ellerotta.ktproto.api.types.InputEncryptedFileBigUploaded
import cn.ellerotta.ktproto.api.types.InputEncryptedFileLocation
import cn.ellerotta.ktproto.api.types.InputEncryptedFileUploaded
import cn.ellerotta.ktproto.api.types.InputFile
import cn.ellerotta.ktproto.api.types.InputFileBig
import cn.ellerotta.ktproto.api.types.TypeInputEncryptedFile
import cn.ellerotta.ktproto.client.FilePart
import cn.ellerotta.ktproto.client.TelegramClient
import cn.ellerotta.ktproto.client.UPLOAD_PART_SIZE
import cn.ellerotta.ktproto.client.Upload
import cn.ellerotta.ktproto.client.UploadSource
import cn.ellerotta.ktproto.client.downloadFile
import cn.ellerotta.ktproto.client.uploadFile
import cn.ellerotta.ktproto.crypto.AesIge
import cn.ellerotta.ktproto.crypto.SecretFileCrypto
import cn.ellerotta.ktproto.crypto.SecureRandomSource
import cn.ellerotta.ktproto.crypto.SecurityCheckException
import cn.ellerotta.ktproto.secret.types.DecryptedMessageMediaAudio
import cn.ellerotta.ktproto.secret.types.DecryptedMessageMediaAudio8
import cn.ellerotta.ktproto.secret.types.DecryptedMessageMediaDocument
import cn.ellerotta.ktproto.secret.types.DecryptedMessageMediaDocument45
import cn.ellerotta.ktproto.secret.types.DecryptedMessageMediaDocument8
import cn.ellerotta.ktproto.secret.types.DecryptedMessageMediaPhoto
import cn.ellerotta.ktproto.secret.types.DecryptedMessageMediaPhoto8
import cn.ellerotta.ktproto.secret.types.DecryptedMessageMediaVideo
import cn.ellerotta.ktproto.secret.types.DecryptedMessageMediaVideo17
import cn.ellerotta.ktproto.secret.types.DecryptedMessageMediaVideo8
import cn.ellerotta.ktproto.secret.types.TypeDecryptedMessageMedia
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * the one-time key of a file sent to a secret chat: a random 32 byte aes [key] and [iv], unrelated
 * to the chat's key, and the file's [size] before padding. the key and iv travel inside the
 * encrypted message (`key` and `iv` of the media), the [fingerprint] outside it
 * see https://core.telegram.org/api/end-to-end#sending-encrypted-files
 */
public class SecretFileKey(key: ByteArray, iv: ByteArray, public val size: Long) {
    private val keyBytes = key.copyOf()
    private val ivBytes = iv.copyOf()

    init {
        require(keyBytes.size == 32 && ivBytes.size == 32) { "a file key and iv are 32 bytes each" }
        require(size >= 0) { "size must not be negative" }
    }

    /** the aes-256 key, a copy */
    public val key: ByteArray get() = keyBytes.copyOf()

    /** the aes-ige iv, a copy */
    public val iv: ByteArray get() = ivBytes.copyOf()

    /** `key_fingerprint` of `inputEncryptedFileUploaded` and `encryptedFile` */
    public val fingerprint: Int get() = SecretFileCrypto.fingerprint(keyBytes, ivBytes)

    internal fun rawKey(): ByteArray = keyBytes

    internal fun rawIv(): ByteArray = ivBytes

    override fun toString(): String = "SecretFileKey(size=$size)"

    public companion object {
        /** a fresh random key and iv for a file of [size] bytes */
        public fun random(size: Long): SecretFileKey {
            val random = SecureRandomSource()
            return SecretFileKey(random.bytes(32), random.bytes(32), size)
        }
    }
}

/**
 * the file key of a received media: photos, videos, documents and audio of every layer; null for
 * media without a file (geo point, venue, contact, web page, external document)
 */
public fun TypeDecryptedMessageMedia.secretFileKey(): SecretFileKey? {
    val (key, iv, size) = when (this) {
        is DecryptedMessageMediaPhoto -> Triple(key, iv, size.toLong())
        is DecryptedMessageMediaPhoto8 -> Triple(key, iv, size.toLong())
        is DecryptedMessageMediaVideo -> Triple(key, iv, size.toLong())
        is DecryptedMessageMediaVideo17 -> Triple(key, iv, size.toLong())
        is DecryptedMessageMediaVideo8 -> Triple(key, iv, size.toLong())
        is DecryptedMessageMediaDocument -> Triple(key, iv, size)
        is DecryptedMessageMediaDocument45 -> Triple(key, iv, size.toLong())
        is DecryptedMessageMediaDocument8 -> Triple(key, iv, size.toLong())
        is DecryptedMessageMediaAudio -> Triple(key, iv, size.toLong())
        is DecryptedMessageMediaAudio8 -> Triple(key, iv, size.toLong())
        else -> return null
    }
    // a key or iv of another length than the docs give cannot decrypt anything
    return if (key.size == 32 && iv.size == 32 && size >= 0) SecretFileKey(key, iv, size) else null
}

/** what [uploadSecretFile] reports */
public sealed interface SecretUpload {
    /** [uploaded] of [total] encrypted bytes are on the server */
    public class Progress(public val uploaded: Long, public val total: Long) : SecretUpload

    /**
     * every part is on the server: send [file] with [SecretChats.sendMedia] and a media built from
     * [key] (its key, iv and size)
     */
    public class Done(public val file: TypeInputEncryptedFile, public val key: SecretFileKey) : SecretUpload
}

/**
 * uploads [source] for a secret chat, encrypted with aes-256-ige under [key] and padded to 16
 * bytes, through [uploadFile] (parallel parts, retries, `upload.saveBigFilePart` above 10 mb).
 * the last event is [SecretUpload.Done] with `inputEncryptedFileUploaded` or
 * `inputEncryptedFileBigUploaded` and the key fingerprint
 * see https://core.telegram.org/api/end-to-end#sending-encrypted-files
 */
public fun TelegramClient.uploadSecretFile(
    source: UploadSource,
    key: SecretFileKey = SecretFileKey.random(source.size),
    parallel: Int = 4,
    retries: Int = 3,
): Flow<SecretUpload> {
    require(key.size == source.size) { "the key is for ${key.size} bytes, the source has ${source.size}" }
    return uploadFile(SECRET_FILE_NAME, EncryptingSource(source, key), parallel, retries).map { event ->
        when (event) {
            is Upload.Progress -> SecretUpload.Progress(event.uploaded, event.total)
            is Upload.Done -> when (val file = event.file) {
                is InputFile -> SecretUpload.Done(InputEncryptedFileUploaded(file.id, file.parts, file.md5Checksum, key.fingerprint), key)
                is InputFileBig -> SecretUpload.Done(InputEncryptedFileBigUploaded(file.id, file.parts, key.fingerprint), key)
                else -> throw IllegalStateException("unexpected upload ${file::class.simpleName}")
            }
        }
    }
}

/**
 * downloads [file] of a secret chat message (`inputEncryptedFileLocation`) and decrypts it with
 * [key], the key, iv and size of the message's media ([secretFileKey]). the fingerprint is checked
 * before anything is fetched and the length at the end, both throw [SecurityCheckException]; parts
 * come in file order, cut to the size before padding; failed parts are retried like
 * [downloadFile]'s, without end unless [retries] limits them
 */
public fun TelegramClient.downloadSecretFile(file: EncryptedFile, key: SecretFileKey, parallel: Int = 4, retries: Int = Int.MAX_VALUE): Flow<FilePart> = flow {
    if (key.fingerprint != file.keyFingerprint) throw SecurityCheckException("the file key does not match the file's fingerprint")
    if (SecretFileCrypto.paddedSize(key.size) != file.size) throw SecurityCheckException("the file has ${file.size} bytes, the message says ${key.size}")
    var iv = key.iv
    var offset = 0L
    downloadFile(InputEncryptedFileLocation(file.id, file.accessHash), dcId = file.dcId, size = file.size, parallel = parallel, retries = retries).collect { part ->
        if (part.bytes.size % 16 != 0) throw SecurityCheckException("an encrypted file part is not whole blocks")
        val plain = AesIge.decrypt(part.bytes, key.rawKey(), iv)
        iv = SecretFileCrypto.nextIv(part.bytes, plain)
        val keep = minOf(plain.size.toLong(), key.size - offset).toInt()
        if (keep > 0) emit(FilePart(offset, if (keep == plain.size) plain else plain.copyOf(keep), key.size))
        offset += plain.size
    }
    if (offset != file.size) throw SecurityCheckException("the file ended after $offset of ${file.size} bytes")
}

private const val SECRET_FILE_NAME = "secret"

/**
 * [source] padded with random bytes to whole blocks and encrypted with aes-256-ige under [key]. ige
 * chains every block to the one before, so the iv at the end of each read part is remembered and a
 * part is encrypted from the nearest earlier one; [uploadFile] reads parts nearly in order
 */
internal class EncryptingSource(private val source: UploadSource, private val key: SecretFileKey) : UploadSource {
    override val size: Long = SecretFileCrypto.paddedSize(source.size)

    private val padding = SecureRandomSource().bytes((size - source.size).toInt())
    private val lock = Mutex()
    private val ivs = HashMap<Long, ByteArray>().apply { put(0L, key.iv) }

    override suspend fun read(offset: Long, length: Int): ByteArray = lock.withLock {
        require(offset % 16 == 0L && length % 16 == 0 && offset + length <= size) { "parts are whole blocks inside the file" }
        var at = ivs.keys.filter { it <= offset }.max()
        while (at < offset) {
            val chunk = minOf(UPLOAD_PART_SIZE.toLong(), offset - at).toInt()
            encrypt(at, chunk)
            at += chunk
        }
        encrypt(offset, length)
    }

    private suspend fun encrypt(offset: Long, length: Int): ByteArray {
        val plain = ByteArray(length)
        val inSource = (minOf(offset + length, source.size) - offset).coerceAtLeast(0).toInt()
        if (inSource > 0) source.read(offset, inSource).copyInto(plain)
        for (i in inSource until length) plain[i] = padding[(offset + i - source.size).toInt()]
        val cipher = AesIge.encrypt(plain, key.rawKey(), ivs.getValue(offset))
        ivs[offset + length] = SecretFileCrypto.nextIv(cipher, plain)
        plain.fill(0)
        return cipher
    }
}
