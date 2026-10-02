package cn.ellerotta.ktproto.client

import cn.ellerotta.ktproto.session.DcAddress
import cn.ellerotta.ktproto.tl.TlDecodeException
import cn.ellerotta.ktproto.tl.TlReader
import cn.ellerotta.ktproto.tl.TlWriter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * everything a client needs to resume without a new key exchange and login
 *
 * @property authKeys auth key bytes per dc id
 * @property authorizedDcs dcs on which the user is logged in
 */
public data class StoredSession(
    val homeDcId: Int,
    val testMode: Boolean,
    val authKeys: Map<Int, ByteArray> = emptyMap(),
    val authorizedDcs: Set<Int> = emptySet(),
    val userId: Long? = null,
    val dcs: List<DcAddress> = emptyList(),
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
        return w.toByteArray()
    }

    override fun equals(other: Any?): Boolean = other is StoredSession && encode().contentEquals(other.encode())

    override fun hashCode(): Int = encode().contentHashCode()

    public companion object {
        private const val VERSION = 1

        /** parses [bytes] written by [encode] */
        public fun decode(bytes: ByteArray): StoredSession {
            val r = TlReader(bytes)
            if (r.readInt() != VERSION) throw TlDecodeException("unsupported session version")
            return StoredSession(
                homeDcId = r.readInt(),
                testMode = r.readBool(),
                authKeys = r.readBareVector { readInt() to readBytes() }.toMap(),
                authorizedDcs = r.readBareVector { readInt() }.toSet(),
                userId = r.readLong().takeIf { it != 0L },
                dcs = r.readBareVector { DcAddress(readInt(), readString(), readInt(), readBool(), readBool()) },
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
    override suspend fun load(): StoredSession? = withContext(Dispatchers.IO) {
        if (!file.exists()) return@withContext null
        try {
            StoredSession.decode(file.readBytes())
        } catch (_: TlDecodeException) {
            null
        }
    }

    override suspend fun save(session: StoredSession): Unit = withContext(Dispatchers.IO) {
        file.parentFile?.mkdirs()
        val temp = File(file.parentFile, file.name + ".tmp")
        temp.writeBytes(session.encode())
        if (!temp.renameTo(file)) {
            file.delete()
            temp.renameTo(file)
        }
    }

    override suspend fun clear(): Unit = withContext(Dispatchers.IO) {
        file.delete()
    }
}
