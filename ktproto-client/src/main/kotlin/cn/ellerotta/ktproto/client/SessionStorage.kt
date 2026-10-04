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
import java.security.GeneralSecurityException
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * everything a client needs to resume without a new key exchange and login
 *
 * @property authKeys auth key bytes per dc id
 * @property authorizedDcs dcs on which the user is logged in
 * @property salts server salts of the auth key per dc id, so a restored key skips `bad_server_salt`
 * @property authKeyCreatedAt when this client created the auth key of a dc (unix millis), for the
 *   60 s rule of https://core.telegram.org/api/pfs after a restart; absent for older keys
 * @property pushSecret the 256 byte key of encrypted pushes ([registerPushDevice]), dropped with the login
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
            writeLong(entry.value.current)
            writeBareVector(entry.value.future) {
                writeInt(it.validSince)
                writeInt(it.validUntil)
                writeLong(it.salt)
            }
        }
        w.writeBareVector(authKeyCreatedAt.entries.toList()) { writeInt(it.key); writeLong(it.value) }
        w.writeBytes(pushSecret ?: ByteArray(0))
        return w.toByteArray()
    }

    override fun equals(other: Any?): Boolean = other is StoredSession && encode().contentEquals(other.encode())

    override fun hashCode(): Int = encode().contentHashCode()

    public companion object {
        private const val VERSION = 4

        /** parses [bytes] written by [encode]; version 1 files load without salts, 1 and 2 without key creation times, 1 to 3 without a push secret */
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
                salts = if (version == 1) emptyMap() else r.readBareVector {
                    readInt() to ServerSalts(readLong(), readBareVector { FutureSalt(readInt(), readInt(), readLong()) })
                }.toMap(),
                authKeyCreatedAt = if (version < 3) emptyMap() else r.readBareVector { readInt() to readLong() }.toMap(),
                pushSecret = if (version < 4) null else r.readBytes().takeIf { it.isNotEmpty() },
            )
        }
    }
}

/** persists a [StoredSession]; implementations must be safe to call from any thread */
public interface SessionStorage {
    /** returns the stored session or null */
    public suspend fun load(): StoredSession?

    /** stores [session], replacing the previous one */
    public suspend fun save(session: StoredSession)

    /** removes the stored session */
    public suspend fun clear()
}

/** keeps the session in memory only */
public class InMemorySessionStorage(@Volatile private var session: StoredSession? = null) : SessionStorage {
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
 * stores the session in [file] encrypted with aes-256-gcm under [key], for example a
 * non-exportable android keystore key. the file is `KTPE`, a format version, the 12 byte iv and
 * the ciphertext with its tag; the file name is authenticated too. a file that fails to decrypt
 * (tampered, or the key is gone) loads as no session, so the user logs in again. a plaintext
 * file from [FileSessionStorage] is encrypted on the first load
 */
public class EncryptedSessionStorage(
    private val file: File,
    private val key: () -> SecretKey,
) : SessionStorage {
    private val writer = AtomicFile(file)
    private val envelope = GcmEnvelope(file.name, key)

    override suspend fun load(): StoredSession? = withContext(Dispatchers.IO) {
        val bytes = writer.read() ?: return@withContext null
        if (!envelope.isSealed(bytes)) {
            val plain = try {
                StoredSession.decode(bytes)
            } catch (_: TlDecodeException) {
                return@withContext null
            }
            writer.write(envelope.seal(plain.encode()))
            return@withContext plain
        }
        try {
            StoredSession.decode(envelope.open(bytes))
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
 * aes-256-gcm under [key]: `KTPE`, a format version, the 12 byte iv and the ciphertext with its
 * tag; [fileName] is authenticated too, so a file copied over another one does not open
 */
internal class GcmEnvelope(private val fileName: String, private val key: () -> SecretKey) {
    fun isSealed(bytes: ByteArray): Boolean = bytes.size >= MAGIC.size && MAGIC.indices.all { bytes[it] == MAGIC[it] }

    private fun aad(): ByteArray = MAGIC + FORMAT + fileName.encodeToByteArray()

    fun seal(plain: ByteArray): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        // keystore keys insist on generating the iv themselves
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val iv = cipher.iv
        check(iv.size == IV_SIZE) { "unexpected iv size ${iv.size}" }
        cipher.updateAAD(aad())
        return MAGIC + FORMAT + iv + cipher.doFinal(plain)
    }

    /** the plaintext, or [GeneralSecurityException] for a foreign, tampered or undecryptable file */
    fun open(bytes: ByteArray): ByteArray {
        val header = MAGIC.size + 1
        if (!isSealed(bytes) || bytes.size < header + IV_SIZE + TAG_BITS / 8 || bytes[MAGIC.size] != FORMAT[0]) {
            throw GeneralSecurityException("unsupported encrypted file")
        }
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(TAG_BITS, bytes, header, IV_SIZE))
        cipher.updateAAD(aad())
        return cipher.doFinal(bytes, header + IV_SIZE, bytes.size - header - IV_SIZE)
    }

    private companion object {
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV_SIZE = 12
        const val TAG_BITS = 128
        val MAGIC = "KTPE".encodeToByteArray()
        val FORMAT = byteArrayOf(1)
    }
}

/** whole-file reads and atomic replacement through a temporary file, one write at a time */
internal class AtomicFile(private val file: File) {
    private val lock = Mutex()

    fun read(): ByteArray? = if (file.exists()) file.readBytes() else null

    suspend fun write(bytes: ByteArray) {
        lock.withLock {
            withContext(Dispatchers.IO) {
                file.parentFile?.mkdirs()
                val temp = File(file.parentFile, file.name + ".tmp")
                temp.writeBytes(bytes)
                if (!temp.renameTo(file)) {
                    file.delete()
                    temp.renameTo(file)
                }
            }
        }
    }

    suspend fun delete() {
        lock.withLock { withContext(Dispatchers.IO) { file.delete() } }
    }
}
