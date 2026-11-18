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
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.PosixFilePermissions
import java.security.GeneralSecurityException
import java.security.SecureRandom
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

    /** returns the stored session or null */
    public suspend fun load(): StoredSession?

    /** stores [session], replacing the previous one */
    public suspend fun save(session: StoredSession)

    /** removes the stored session */
    public suspend fun clear()
}

/** keeps the session in memory only; [keepsTemporaryKeys] lets a later client of the same process go on with them */
public class InMemorySessionStorage(
    @Volatile private var session: StoredSession? = null,
    override val keepsTemporaryKeys: Boolean = false,
) : SessionStorage {
    override suspend fun load(): StoredSession? = session

    override suspend fun save(session: StoredSession) {
        this.session = session
    }

    override suspend fun clear() {
        session = null
    }
}

/** stores the session in [file], written atomically through a temporary file */
public class FileSessionStorage(private val file: File) : SessionStorage {
    private val writer = AtomicFile(file)

    override suspend fun load(): StoredSession? = withContext(Dispatchers.IO) {
        val bytes = writer.read() ?: return@withContext null
        try {
            StoredSession.decode(bytes)
        } catch (_: TlDecodeException) {
            null
        }
    }

    override suspend fun save(session: StoredSession): Unit = writer.write(session.encode())

    override suspend fun clear(): Unit = writer.delete()
}

/**
 * an encrypted storage could not reach its key (a key store error, not a file that fails to
 * decrypt): the stored file is kept, and loading it again later may work
 */
public class StorageUnavailableException(message: String, cause: Throwable? = null) : java.io.IOException(message, cause)

/**
 * stores the session in [file] encrypted with aes-256-gcm, for example under a non-exportable
 * android keystore [key] that wraps the file's own key. the file is `KTPE`, a format version, the
 * wrapped key, the 12 byte iv and the ciphertext with its tag; the file name is authenticated too. a file that fails to decrypt
 * (tampered, or the key is gone) loads as no session, so the user logs in again; a key store that
 * fails throws [StorageUnavailableException] and leaves the file alone; a file of an older
 * format is sealed again. a plaintext file from [FileSessionStorage] loads as no session unless
 * [migratePlaintext] is set: then it is encrypted on the first load. anyone who can write the file
 * could otherwise plant auth keys, a user and dc addresses of their own, so only an app that really
 * stored plaintext sessions before should turn it on, and only until its users have moved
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
            val plain = try {
                StoredSession.decode(bytes)
            } catch (_: TlDecodeException) {
                return@withContext null
            }
            writer.write(envelope.seal(plain.encode()))
            return@withContext plain
        }
        try {
            StoredSession.decode(envelope.open(bytes)).also { if (!envelope.isCurrent(bytes)) writer.write(envelope.seal(it.encode())) }
        } catch (_: GeneralSecurityException) {
            null
        } catch (_: TlDecodeException) {
            null
        }
    }

    override suspend fun save(session: StoredSession): Unit = writer.write(envelope.seal(session.encode()))

    override suspend fun clear(): Unit = writer.delete()
}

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

    /**
     * the plaintext; [GeneralSecurityException] for a foreign, tampered or undecryptable file (one
     * sealed under a key that is gone does not authenticate), [StorageUnavailableException] when the
     * key store itself fails: then the file may be fine and must not be replaced
     */
    fun open(bytes: ByteArray): ByteArray {
        val header = MAGIC.size + 1
        if (!isSealed(bytes) || bytes.size < header) throw UnreadableFileException("unsupported encrypted file")
        return try {
            when (bytes[MAGIC.size]) {
                DIRECT -> openDirect(bytes, header)
                WRAPPED -> openWrapped(bytes, header)
                else -> throw UnreadableFileException("unsupported encrypted file")
            }
        } catch (e: AEADBadTagException) {
            throw e
        } catch (e: UnreadableFileException) {
            throw e
        } catch (e: GeneralSecurityException) {
            throw StorageUnavailableException("the key store failed to open $fileName", e)
        }
    }

    /** a file that is not one this envelope can have written */
    private class UnreadableFileException(message: String) : GeneralSecurityException(message)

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
 * whole-file reads and atomic replacement through a temporary file, one write at a time. where the
 * file system has posix permissions the file, and the folders it creates, belong to the owner only;
 * the bytes are on the disk (fsync) before one atomic rename replaces the old file, so a crash
 * leaves the old file or the new one, never none or a part. a temporary copy a killed process left
 * behind is deleted by a later write once it is a minute old, and by [delete] at once
 */
internal class AtomicFile(private val file: File) {
    private val lock = Mutex()

    fun read(): ByteArray? = if (file.exists()) file.readBytes() else null

    suspend fun write(bytes: ByteArray) {
        lock.withLock { withContext(Dispatchers.IO) { replace(bytes) } }
    }

    private fun replace(bytes: ByteArray) {
        val target = file.toPath().toAbsolutePath()
        val directory = target.parent
        val posix = "posix" in directory.fileSystem.supportedFileAttributeViews()
        if (!Files.isDirectory(directory)) {
            if (posix) Files.createDirectories(directory, OWNER_DIRECTORY) else Files.createDirectories(directory)
        }
        // the fixed name of earlier versions: a copy left by a crash, perhaps readable by others
        Files.deleteIfExists(directory.resolve(file.name + ".tmp"))
        // copies a killed process left, old enough that no write of another storage is still on them
        deleteLeftovers(System.currentTimeMillis() - STALE_TEMP_MILLIS)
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

    /** deletes the file and every temporary copy of it, which may hold the same secrets */
    suspend fun delete() {
        lock.withLock {
            withContext(Dispatchers.IO) {
                file.delete()
                deleteLeftovers(Long.MAX_VALUE)
            }
        }
    }

    // temporary copies of this file last changed before [before] (milliseconds)
    private fun deleteLeftovers(before: Long) {
        val directory = file.absoluteFile.parentFile ?: return
        val prefix = file.name + "."
        directory.listFiles { candidate -> candidate.name.startsWith(prefix) && candidate.name.endsWith(".tmp") }?.forEach { leftover ->
            if (leftover.lastModified() < before) leftover.delete()
        }
    }

    private companion object {
        const val STALE_TEMP_MILLIS = 60_000L
        val OWNER_FILE = PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------"))
        val OWNER_DIRECTORY = PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------"))
    }
}

/**
 * the save lock of each session storage in this process and the client that loaded it, so a change
 * made through the storage alone ([SessionStorage.applyDcUpdate]) neither interleaves with a
 * client's save nor is overwritten by its older snapshot
 */
internal object SessionStorageUsers {
    private val locks = java.util.WeakHashMap<SessionStorage, Mutex>()
    private val clients = java.util.WeakHashMap<SessionStorage, java.lang.ref.WeakReference<TelegramClient>>()

    @Synchronized
    fun lock(storage: SessionStorage): Mutex = locks.getOrPut(storage) { Mutex() }

    @Synchronized
    fun attach(storage: SessionStorage, client: TelegramClient) {
        clients[storage] = java.lang.ref.WeakReference(client)
    }

    @Synchronized
    fun detach(storage: SessionStorage, client: TelegramClient) {
        if (clients[storage]?.get() === client) clients.remove(storage)
    }

    @Synchronized
    fun client(storage: SessionStorage): TelegramClient? = clients[storage]?.get()
}
