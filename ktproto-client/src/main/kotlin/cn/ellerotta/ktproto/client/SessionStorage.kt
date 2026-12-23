package cn.ellerotta.ktproto.client

import cn.ellerotta.ktproto.mtproto.types.FutureSalt
import cn.ellerotta.ktproto.session.DcAddress
import cn.ellerotta.ktproto.session.ServerSalts
import cn.ellerotta.ktproto.tl.TlDecodeException
import cn.ellerotta.ktproto.tl.TlReader
import cn.ellerotta.ktproto.tl.TlWriter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.PosixFilePermissions
import java.security.GeneralSecurityException
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * everything a client needs to resume without a new key exchange and login
 *
 * @property authKeys auth key bytes per dc id
 * @property authorizedDcs dcs on which the user is logged in
 * @property salts server salts of the auth key per dc id, so a restored key skips `bad_server_salt`
 * @property authKeyCreatedAt when this client created the auth key of a dc (unix millis), for the
 *   60 s rule of https://core.telegram.org/api/pfs after a restart; absent for older keys
 * @property pushSecret the 256 byte key of encrypted pushes ([registerPushDevice]), dropped with the login
 * @property temporaryKeys bound temporary keys by the handshake dc id they were made for (negative
 *   for media addresses), so a restart goes on without a key exchange; only a storage with
 *   [SessionStorage.keepsTemporaryKeys] gets them, within their lifetime
 * @property config the last `help.getConfig` as tl bytes, which `connect` returns at once on the next start
 */
public data class StoredSession(
    val homeDcId: Int,
    val testMode: Boolean,
    val authKeys: Map<Int, ByteArray> = emptyMap(),
    val authorizedDcs: Set<Int> = emptySet(),
    val userId: Long? = null,
    val dcs: List<DcAddress> = emptyList(),
    val salts: Map<Int, ServerSalts> = emptyMap(),
    val authKeyCreatedAt: Map<Int, Long> = emptyMap(),
    val pushSecret: ByteArray? = null,
    val temporaryKeys: Map<Int, StoredTemporaryKey> = emptyMap(),
    val config: ByteArray? = null,
) {
    /** binary form for storage */
    public fun encode(): ByteArray {
        val w = TlWriter()
        w.writeInt(VERSION)
        w.writeInt(homeDcId)
        w.writeBool(testMode)
        w.writeBareVector(authKeys.entries.toList()) { writeInt(it.key); writeBytes(it.value) }
        w.writeBareVector(authorizedDcs.toList()) { writeInt(it) }
        w.writeLong(userId ?: 0L)
        w.writeBareVector(dcs) {
            writeInt(it.id)
            writeString(it.host)
            writeInt(it.port)
            writeBool(it.test)
            writeBool(it.media)
        }
        w.writeBareVector(salts.entries.toList()) { entry ->
            writeInt(entry.key)
            writeSalts(entry.value)
        }
        w.writeBareVector(authKeyCreatedAt.entries.toList()) { writeInt(it.key); writeLong(it.value) }
        w.writeBytes(pushSecret ?: ByteArray(0))
        w.writeBareVector(temporaryKeys.entries.toList()) { entry ->
            val key = entry.value
            writeInt(entry.key)
            writeLong(key.permanentKeyId)
            writeBytes(key.key)
            writeLong(key.expiresAtMillis)
            writeLong(key.renewAtMillis)
            writeInt(key.bindExpiresAt)
            writeSalts(key.salts)
        }
        w.writeBytes(config ?: ByteArray(0))
        return w.toByteArray()
    }

    override fun equals(other: Any?): Boolean = other is StoredSession && encode().contentEquals(other.encode())

    override fun hashCode(): Int = encode().contentHashCode()

    public companion object {
        private const val VERSION = 5

        /**
         * parses [bytes] written by [encode]; version 1 files load without salts, 1 and 2 without key
         * creation times, 1 to 3 without a push secret, 1 to 4 without temporary keys and config
         */
        public fun decode(bytes: ByteArray): StoredSession {
            val r = TlReader(bytes)
            val version = r.readInt()
            if (version !in 1..VERSION) throw TlDecodeException("unsupported session version")
            return StoredSession(
                homeDcId = r.readInt(),
                testMode = r.readBool(),
                authKeys = r.readBareVector { readInt() to readBytes() }.toMap(),
                authorizedDcs = r.readBareVector { readInt() }.toSet(),
                userId = r.readLong().takeIf { it != 0L },
                dcs = r.readBareVector { DcAddress(readInt(), readString(), readInt(), readBool(), readBool()) },
                salts = if (version == 1) emptyMap() else r.readBareVector { readInt() to readSalts() }.toMap(),
                authKeyCreatedAt = if (version < 3) emptyMap() else r.readBareVector { readInt() to readLong() }.toMap(),
                pushSecret = if (version < 4) null else r.readBytes().takeIf { it.isNotEmpty() },
                temporaryKeys = if (version < 5) emptyMap() else r.readBareVector {
                    readInt() to StoredTemporaryKey(readLong(), readBytes(), readLong(), readLong(), readInt(), readSalts())
                }.toMap(),
                config = if (version < 5) null else r.readBytes().takeIf { it.isNotEmpty() },
            )
        }

        private fun TlWriter.writeSalts(salts: ServerSalts) {
            writeLong(salts.current)
            writeBareVector(salts.future) {
                writeInt(it.validSince)
                writeInt(it.validUntil)
                writeLong(it.salt)
            }
        }

        private fun TlReader.readSalts(): ServerSalts = ServerSalts(readLong(), readBareVector { FutureSalt(readInt(), readInt(), readLong()) })
    }
}

/**
 * a temporary key bound to the permanent key [permanentKeyId] with its salts, see https://core.telegram.org/api/pfs
 *
 * @property key the 256 key bytes
 * @property expiresAtMillis local time at which the server forgets it; a later load drops it
 * @property renewAtMillis local time from which the next key is made ahead
 * @property bindExpiresAt `expires_at` of its binding, server time in unix seconds
 */
public class StoredTemporaryKey(
    public val permanentKeyId: Long,
    public val key: ByteArray,
    public val expiresAtMillis: Long,
    public val renewAtMillis: Long,
    public val bindExpiresAt: Int,
    public val salts: ServerSalts,
) {
    override fun equals(other: Any?): Boolean = other is StoredTemporaryKey && permanentKeyId == other.permanentKeyId &&
        key.contentEquals(other.key) && expiresAtMillis == other.expiresAtMillis && renewAtMillis == other.renewAtMillis &&
        bindExpiresAt == other.bindExpiresAt && salts == other.salts

    override fun hashCode(): Int = key.contentHashCode()

    // the key bytes stay out of logs
    override fun toString(): String = "StoredTemporaryKey(permanentKeyId=$permanentKeyId, bindExpiresAt=$bindExpiresAt)"
}

/** persists a [StoredSession]; implementations must be safe to call from any thread */
public interface SessionStorage {
    /**
     * whether [save] may get bound temporary keys ([StoredSession.temporaryKeys]), which open the
     * traffic they carried; false by default, so a storage that does not encrypt never sees them.
     * [EncryptedSessionStorage] says yes
     */
    public val keepsTemporaryKeys: Boolean get() = false

    /**
     * returns the stored session or null. a storage that cannot read it now (a key store that
     * fails) throws instead of returning null, so the client does not start over and replace it
     */
    public suspend fun load(): StoredSession?

    /**
     * stores [session], replacing the previous one. what it throws ends nothing in the client, which goes on from memory and
     * saves again, with the session as it is by then, until a save lands
     */
    public suspend fun save(session: StoredSession)

    /** removes the stored session */
    public suspend fun clear()

    /**
     * replaces the stored session by [transform] of it in one turn with [save], so no save lands
     * between the load and the write; null from [transform] writes nothing. false without a stored
     * session or when nothing was written. the default loads and saves without that guarantee
     */
    public suspend fun update(transform: (StoredSession) -> StoredSession?): Boolean =
        load()?.let(transform)?.also { save(it) } != null
}

/** keeps the session in memory only; [keepsTemporaryKeys] lets a later client of the same process go on with them */
public class InMemorySessionStorage(
    @Volatile private var session: StoredSession? = null,
    override val keepsTemporaryKeys: Boolean = false,
) : SessionStorage {
    private val lock = Mutex()

    override suspend fun load(): StoredSession? = session

    override suspend fun save(session: StoredSession): Unit = lock.withLock {
        this.session = session
    }

    override suspend fun clear(): Unit = lock.withLock {
        session = null
    }

    override suspend fun update(transform: (StoredSession) -> StoredSession?): Boolean = lock.withLock {
        session?.let(transform)?.also { session = it } != null
    }
}

/**
 * stores the session in [file], written atomically through a temporary file; temporary files a
 * killed process left behind go on the next load and with [clear]
 */
public class FileSessionStorage(private val file: File) : SessionStorage {
    private val writer = AtomicFile(file)

    override suspend fun load(): StoredSession? = withContext(Dispatchers.IO) { writer.read()?.let(::decode) }

    override suspend fun save(session: StoredSession): Unit = writer.write(session.encode())

    override suspend fun clear(): Unit = writer.delete()

    override suspend fun update(transform: (StoredSession) -> StoredSession?): Boolean =
        writer.update { bytes -> bytes?.let(::decode)?.let(transform)?.encode() }

    private fun decode(bytes: ByteArray): StoredSession? = try {
        StoredSession.decode(bytes)
    } catch (_: TlDecodeException) {
        null
    }
}

/**
 * stores the session in [file] encrypted with aes-256-gcm, for example under a non-exportable
 * android keystore [key] that wraps the file's own key. the file is `KTPE`, a format version, the
 * wrapped key, the 12 byte iv and the ciphertext with its tag; the file name is authenticated too. a
 * file that can never decrypt (tampered, foreign, or the key that sealed it is gone) is moved aside
 * to `<file>.unreadable`, never overwritten, and loads as no session, so the user logs in again; any
 * other failure of the key ([key] or the cipher throwing something else than a bad tag) throws from
 * [load] and leaves the file for the next try. a file of an older format is sealed again. a plaintext
 * file from [FileSessionStorage] loads as no session unless [migratePlaintext] is set: then it is
 * encrypted on the first load. anyone who can write the file could otherwise plant auth keys, a user
 * and dc addresses of their own, so only an app that really stored plaintext sessions before should
 * turn it on, and only until its users have moved. [clear] deletes the file aside as well
 */
public class EncryptedSessionStorage(
    private val file: File,
    private val migratePlaintext: Boolean = false,
    private val key: () -> SecretKey,
) : SessionStorage {
    override val keepsTemporaryKeys: Boolean get() = true

    private val writer = AtomicFile(file)
    private val envelope = GcmEnvelope(file.name, key)

    override suspend fun load(): StoredSession? = withContext(Dispatchers.IO) {
        val bytes = writer.read() ?: return@withContext null
        if (!envelope.isSealed(bytes)) {
            if (!migratePlaintext) return@withContext null
            val plain = plaintext(bytes) ?: return@withContext null
            writer.write(envelope.seal(plain.encode()))
            return@withContext plain
        }
        val session = sealed(bytes)
        if (session == null) {
            writer.moveAside(bytes, UNREADABLE)
            return@withContext null
        }
        if (!envelope.isCurrent(bytes)) writer.write(envelope.seal(session.encode()))
        session
    }

    override suspend fun save(session: StoredSession): Unit = writer.write(envelope.seal(session.encode()))

    override suspend fun clear(): Unit = writer.delete(UNREADABLE)

    override suspend fun update(transform: (StoredSession) -> StoredSession?): Boolean = writer.update { bytes ->
        val session = when {
            bytes == null -> null
            envelope.isSealed(bytes) -> sealed(bytes)
            migratePlaintext -> plaintext(bytes)
            else -> null
        }
        session?.let(transform)?.let { envelope.seal(it.encode()) }
    }

    private fun plaintext(bytes: ByteArray): StoredSession? = try {
        StoredSession.decode(bytes)
    } catch (_: TlDecodeException) {
        null
    }

    // null for a file that can never open; a failure that may pass (the key store) throws
    private fun sealed(bytes: ByteArray): StoredSession? = try {
        envelope.openReadable(bytes)?.let { StoredSession.decode(it) }
    } catch (_: TlDecodeException) {
        null
    }

    private companion object {
        const val UNREADABLE = ".unreadable"
    }
}

/** a file that is not in a format [GcmEnvelope] reads, or holds a key of the wrong size: no retry opens it */
internal class UnreadableFileException(message: String) : GeneralSecurityException(message)

/**
 * aes-256-gcm files under [key]: `KTPE`, a format version and the encrypted contents; [fileName] is
 * authenticated too, so a file copied over another one does not open. format 2 encrypts the
 * contents with a random aes-256 key of their own, stored after the version wrapped by [key], so a
 * keystore key does one small operation per process instead of encrypting the whole file (a
 * phone's strongbox took 4.5 s for a peer cache); the unwrapped key is kept for later seals. format 1,
 * the contents under [key] itself, still opens ([isCurrent] is false for it)
 */
internal class GcmEnvelope(private val fileName: String, private val key: () -> SecretKey) {
    private class FileKey(val key: SecretKey, val wrapped: ByteArray)

    @Volatile private var fileKey: FileKey? = null

    fun isSealed(bytes: ByteArray): Boolean = bytes.size >= MAGIC.size && MAGIC.indices.all { bytes[it] == MAGIC[it] }

    /** sealed in the format [seal] writes now; a file in an older one is sealed again after it is read */
    fun isCurrent(bytes: ByteArray): Boolean = isSealed(bytes) && bytes.size > MAGIC.size && bytes[MAGIC.size] == WRAPPED

    private fun aad(format: Byte): ByteArray = MAGIC + format + fileName.encodeToByteArray()

    private fun keyAad(): ByteArray = aad(WRAPPED) + KEY_LABEL

    fun seal(plain: ByteArray): ByteArray {
        val file = fileKey ?: newFileKey().also { fileKey = it }
        val iv = ByteArray(IV_SIZE).also(random::nextBytes)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, file.key, GCMParameterSpec(TAG_BITS, iv))
        cipher.updateAAD(aad(WRAPPED))
        return MAGIC + WRAPPED + file.wrapped + iv + cipher.doFinal(plain)
    }

    /** the plaintext, or [GeneralSecurityException] for a foreign, tampered or undecryptable file ([AEADBadTagException] or [UnreadableFileException] when no retry can open it) */
    fun open(bytes: ByteArray): ByteArray {
        val header = MAGIC.size + 1
        if (!isSealed(bytes) || bytes.size < header) throw UnreadableFileException("unsupported encrypted file")
        return when (bytes[MAGIC.size]) {
            DIRECT -> openDirect(bytes, header)
            WRAPPED -> openWrapped(bytes, header)
            else -> throw UnreadableFileException("unsupported encrypted file")
        }
    }

    /** the plaintext, or null for a file no retry can open ([open] fails with [AEADBadTagException] or [UnreadableFileException]); any other failure, e.g. of a busy key store, is thrown */
    fun openReadable(bytes: ByteArray): ByteArray? = try {
        open(bytes)
    } catch (_: AEADBadTagException) {
        null
    } catch (_: UnreadableFileException) {
        null
    }

    private fun openWrapped(bytes: ByteArray, header: Int): ByteArray {
        if (bytes.size < header + WRAPPED_SIZE + IV_SIZE + TAG_BITS / 8) throw UnreadableFileException("unsupported encrypted file")
        val wrapped = bytes.copyOfRange(header, header + WRAPPED_SIZE)
        val file = fileKey?.takeIf { it.wrapped.contentEquals(wrapped) } ?: FileKey(unwrap(wrapped), wrapped)
        val start = header + WRAPPED_SIZE
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, file.key, GCMParameterSpec(TAG_BITS, bytes, start, IV_SIZE))
        cipher.updateAAD(aad(WRAPPED))
        return cipher.doFinal(bytes, start + IV_SIZE, bytes.size - start - IV_SIZE).also { fileKey = file }
    }

    private fun openDirect(bytes: ByteArray, header: Int): ByteArray {
        if (bytes.size < header + IV_SIZE + TAG_BITS / 8) throw UnreadableFileException("unsupported encrypted file")
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(TAG_BITS, bytes, header, IV_SIZE))
        cipher.updateAAD(aad(DIRECT))
        return cipher.doFinal(bytes, header + IV_SIZE, bytes.size - header - IV_SIZE)
    }

    // a fresh file key, wrapped by [key]: its iv, then the key and its tag
    private fun newFileKey(): FileKey {
        val raw = ByteArray(KEY_SIZE).also(random::nextBytes)
        try {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            // keystore keys insist on generating the iv themselves
            cipher.init(Cipher.ENCRYPT_MODE, key())
            val iv = cipher.iv
            check(iv.size == IV_SIZE) { "unexpected iv size ${iv.size}" }
            cipher.updateAAD(keyAad())
            return FileKey(SecretKeySpec(raw, ALGORITHM), iv + cipher.doFinal(raw))
        } finally {
            raw.fill(0)
        }
    }

    private fun unwrap(wrapped: ByteArray): SecretKey {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(TAG_BITS, wrapped, 0, IV_SIZE))
        cipher.updateAAD(keyAad())
        val raw = cipher.doFinal(wrapped, IV_SIZE, wrapped.size - IV_SIZE)
        try {
            if (raw.size != KEY_SIZE) throw UnreadableFileException("unexpected file key size ${raw.size}")
            return SecretKeySpec(raw, ALGORITHM)
        } finally {
            raw.fill(0)
        }
    }

    /** test hook: [plain] sealed in format 1, under [key] itself */
    internal fun sealDirect(plain: ByteArray): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key())
        cipher.updateAAD(aad(DIRECT))
        return MAGIC + DIRECT + cipher.iv + cipher.doFinal(plain)
    }

    private companion object {
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val ALGORITHM = "AES"
        const val IV_SIZE = 12
        const val TAG_BITS = 128
        const val KEY_SIZE = 32
        const val WRAPPED_SIZE = IV_SIZE + KEY_SIZE + TAG_BITS / 8
        const val DIRECT: Byte = 1
        const val WRAPPED: Byte = 2
        val MAGIC = "KTPE".encodeToByteArray()
        val KEY_LABEL = "key".encodeToByteArray()
        val random = SecureRandom()
    }
}

/**
 * whole-file reads and atomic replacement through a temporary file, one write at a time for each
 * file in the process, also across instances. where the file system has posix permissions the
 * file, and the folders it creates, belong to the owner only; the bytes are on the disk (fsync)
 * before one atomic rename replaces the old file, so a crash leaves the old file or the new one,
 * never none or a part. temporary files a killed process left (they may hold plaintext keys) go
 * with a read once they are a minute old, and all of them with [delete]
 */
internal class AtomicFile(private val file: File) {
    private val path: Path = file.toPath().toAbsolutePath().normalize()
    private val lock = locks.computeIfAbsent(path) { Mutex() }

    fun read(): ByteArray? {
        deleteTemporaries(STALE_TEMPORARY_MILLIS)
        return if (file.exists()) file.readBytes() else null
    }

    suspend fun write(bytes: ByteArray) {
        lock.withLock { withContext(Dispatchers.IO) { replace(bytes) } }
    }

    /** writes [transform] of the contents (null without a file) in one turn with other writes; null writes nothing */
    suspend fun update(transform: (ByteArray?) -> ByteArray?): Boolean = lock.withLock {
        withContext(Dispatchers.IO) {
            val next = transform(if (file.exists()) file.readBytes() else null) ?: return@withContext false
            replace(next)
            true
        }
    }

    /** renames the file to its name plus [suffix], replacing an older one there, if it still holds [expected] */
    suspend fun moveAside(expected: ByteArray, suffix: String) {
        lock.withLock {
            withContext(Dispatchers.IO) {
                if (file.exists() && file.readBytes().contentEquals(expected)) {
                    Files.move(path, path.resolveSibling(file.name + suffix), StandardCopyOption.REPLACE_EXISTING)
                }
            }
        }
    }

    /** deletes the file, every temporary file of it, and the files aside named by [asideSuffixes] */
    suspend fun delete(vararg asideSuffixes: String) {
        lock.withLock {
            withContext(Dispatchers.IO) {
                file.delete()
                deleteTemporaries(0)
                for (suffix in asideSuffixes) Files.deleteIfExists(path.resolveSibling(file.name + suffix))
            }
        }
    }

    // `<name>.<digits>.tmp` of createTempFile and the fixed `<name>.tmp` of earlier versions, older than [olderThanMillis]
    private fun deleteTemporaries(olderThanMillis: Long) {
        val names = path.parent?.toFile()?.list() ?: return
        val prefix = file.name + "."
        val now = System.currentTimeMillis()
        for (name in names) {
            val middle = name.removePrefix(prefix).removeSuffix(".tmp")
            val temporary = name == prefix + "tmp" ||
                (name.startsWith(prefix) && name.endsWith(".tmp") && middle.isNotEmpty() && middle.all { it in '0'..'9' })
            if (!temporary) continue
            val temp = path.resolveSibling(name).toFile()
            if (olderThanMillis == 0L || now - temp.lastModified() >= olderThanMillis) temp.delete()
        }
    }

    private fun replace(bytes: ByteArray) {
        val target = path
        val directory = target.parent
        val posix = "posix" in directory.fileSystem.supportedFileAttributeViews()
        if (!Files.isDirectory(directory)) {
            if (posix) Files.createDirectories(directory, OWNER_DIRECTORY) else Files.createDirectories(directory)
        }
        // the fixed name of earlier versions: a copy left by a crash, perhaps readable by others
        Files.deleteIfExists(directory.resolve(file.name + ".tmp"))
        // a fresh name per write, so two storages of one file never share it; created owner-only
        val temp = if (posix) Files.createTempFile(directory, file.name + ".", ".tmp", OWNER_FILE) else Files.createTempFile(directory, file.name + ".", ".tmp")
        try {
            FileChannel.open(temp, StandardOpenOption.WRITE).use {
                val buffer = ByteBuffer.wrap(bytes)
                while (buffer.hasRemaining()) it.write(buffer)
                it.force(true)
            }
            try {
                Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            Files.deleteIfExists(temp)
        }
    }

    private companion object {
        const val STALE_TEMPORARY_MILLIS = 60_000L
        val OWNER_FILE = PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------"))
        val OWNER_DIRECTORY = PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------"))
        val locks = ConcurrentHashMap<Path, Mutex>()
    }
}
