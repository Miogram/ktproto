package cn.ellerotta.ktproto.client

import cn.ellerotta.ktproto.tl.TlDecodeException
import cn.ellerotta.ktproto.tl.TlReader
import cn.ellerotta.ktproto.tl.TlWriter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** pts and access hash of a channel the account follows */
public data class ChannelUpdateState(val pts: Int, val accessHash: Long?)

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
    /** returns the stored state or null */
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

/** stores the update state in [file], written atomically; it holds no secrets, only counters and channel ids */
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
