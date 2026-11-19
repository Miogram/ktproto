package cn.ellerotta.ktproto.client

import cn.ellerotta.ktproto.tl.TlDecodeException
import cn.ellerotta.ktproto.tl.TlReader
import cn.ellerotta.ktproto.tl.TlWriter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import javax.crypto.SecretKey

/** pts and access hash of a channel the account follows */
public data class ChannelUpdateState(val pts: Int, val accessHash: Long?) {
    override fun toString(): String = "ChannelUpdateState(pts=$pts, accessHash=${if (accessHash == null) "null" else "<hidden>"})"
}

/**
 * where the account is in the update sequence, see https://core.telegram.org/api/updates
 *
 * @property channels channel id to its own pts and access hash
 */
public data class UpdateState(
    val pts: Int,
    val qts: Int,
    val date: Int,
    val seq: Int,
    val channels: Map<Long, ChannelUpdateState> = emptyMap(),
) {
    /** binary form for storage */
    public fun encode(): ByteArray {
        val w = TlWriter()
        w.writeInt(VERSION)
        w.writeInt(pts)
        w.writeInt(qts)
        w.writeInt(date)
        w.writeInt(seq)
        w.writeBareVector(channels.entries.toList()) {
            writeLong(it.key)
            writeInt(it.value.pts)
            writeLong(it.value.accessHash ?: 0L)
            writeBool(it.value.accessHash != null)
        }
        return w.toByteArray()
    }

    public companion object {
        private const val VERSION = 1

        /** parses [bytes] written by [encode] */
        public fun decode(bytes: ByteArray): UpdateState {
            val r = TlReader(bytes)
            if (r.readInt() != VERSION) throw TlDecodeException("unsupported update state version")
            return UpdateState(
                pts = r.readInt(),
                qts = r.readInt(),
                date = r.readInt(),
                seq = r.readInt(),
                channels = r.readBareVector {
                    val id = readLong()
                    val pts = readInt()
                    val hash = readLong()
                    val known = readBool()
                    id to ChannelUpdateState(pts, if (known) hash else null)
                }.toMap(),
            )
        }
    }
}

/** persists an [UpdateState]; implementations must be safe to call from any thread */
public interface UpdateStateStorage {
    /** returns the stored state or null; throws if a stored state cannot be read now but may be later (a busy key store): [UpdatesManager] tries again */
    public suspend fun load(): UpdateState?

    /** stores [state], replacing the previous one */
    public suspend fun save(state: UpdateState)

    /** removes the stored state */
    public suspend fun clear()
}

/** keeps the update state in memory only */
public class InMemoryUpdateStateStorage(@Volatile private var state: UpdateState? = null) : UpdateStateStorage {
    override suspend fun load(): UpdateState? = state

    override suspend fun save(state: UpdateState) {
        this.state = state
    }

    override suspend fun clear() {
        state = null
    }
}

/**
 * stores the update state in [file] in plaintext, written atomically. it holds counters and the ids
 * and access hashes of the account's channels; [EncryptedUpdateStateStorage] encrypts them
 */
public class FileUpdateStateStorage(file: File) : UpdateStateStorage {
    private val writer = AtomicFile(file)

    override suspend fun load(): UpdateState? = withContext(Dispatchers.IO) {
        val bytes = writer.read() ?: return@withContext null
        try {
            UpdateState.decode(bytes)
        } catch (_: TlDecodeException) {
            null
        }
    }

    override suspend fun save(state: UpdateState): Unit = writer.write(state.encode())

    override suspend fun clear(): Unit = writer.delete()
}

/**
 * stores the update state in [file] encrypted with aes-256-gcm, its own key wrapped by [key], in the
 * format of [EncryptedSessionStorage]; a file that can never decrypt loads as no state (the manager
 * starts from `updates.getState`), any other failure of the key is thrown and leaves the file, one of
 * an older format is sealed again. a plaintext file of [FileUpdateStateStorage] is encrypted on the
 * first load with [migratePlaintext]: the state carries no key and no login, so a planted one costs at
 * most a catch-up from a wrong point
 */
public class EncryptedUpdateStateStorage(
    file: File,
    private val migratePlaintext: Boolean = false,
    key: () -> SecretKey,
) : UpdateStateStorage {
    private val writer = AtomicFile(file)
    private val envelope = GcmEnvelope(file.name, key)

    override suspend fun load(): UpdateState? = withContext(Dispatchers.IO) {
        val bytes = writer.read() ?: return@withContext null
        try {
            if (!envelope.isSealed(bytes)) {
                if (!migratePlaintext) return@withContext null
                return@withContext UpdateState.decode(bytes).also { writer.write(envelope.seal(it.encode())) }
            }
            val plain = envelope.openReadable(bytes) ?: return@withContext null
            UpdateState.decode(plain).also { if (!envelope.isCurrent(bytes)) writer.write(envelope.seal(it.encode())) }
        } catch (_: TlDecodeException) {
            null
        }
    }

    override suspend fun save(state: UpdateState): Unit = writer.write(envelope.seal(state.encode()))

    override suspend fun clear(): Unit = writer.delete()
}
