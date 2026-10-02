package cn.ellerotta.ktproto.testing

import cn.ellerotta.ktproto.crypto.RandomSource
import cn.ellerotta.ktproto.crypto.SecureRandomSource

/**
 * [RandomSource] that returns scripted values in order, then falls back to secure randomness.
 * A scripted value is only used when its size matches the request; otherwise the request is
 * served randomly and the script waits for a request of the right size.
 */
public class ScriptedRandom(values: List<ByteArray>) : RandomSource {
    private val queue = ArrayDeque(values)
    private val fallback = SecureRandomSource()

    /** Number of scripted values not used yet. */
    public val remaining: Int get() = queue.size

    override fun nextBytes(bytes: ByteArray) {
        val next = queue.firstOrNull()
        if (next != null && next.size == bytes.size) {
            queue.removeFirst().copyInto(bytes)
        } else {
            fallback.nextBytes(bytes)
        }
    }
}
