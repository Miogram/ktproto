package cn.ellerotta.ktproto.tl

/** bounds-checked little-endian reader of TL values */
public class TlReader(
    private val buffer: ByteArray,
    offset: Int = 0,
    private val limit: Int = buffer.size,
) {
    init {
        if (offset < 0 || limit > buffer.size || offset > limit) {
            throw IllegalArgumentException("invalid range $offset..$limit for ${buffer.size} bytes")
        }
    }

    /** absolute index of the next byte to read */
    public var position: Int = offset
        private set

    // elements replaced by readRecovering, by their start; null outside of it
    private var skips: Map<Int, Skip>? = null

    // levels of recursive types being decoded, see nested
    private var depth = 0

    /**
     * runs [decode] one level deeper in a recursive type (`RichText`, `PageBlock`, `JSONValue`); more
     * than [MAX_TL_NESTING] levels fail with [TlDecodeException] instead of overflowing the stack
     */
    public inline fun <T> nested(decode: () -> T): T {
        enterNested()
        try {
            return decode()
        } finally {
            leaveNested()
        }
    }

    @PublishedApi
    internal fun enterNested() {
        if (depth >= MAX_TL_NESTING) throw TlDecodeException("nested deeper than $MAX_TL_NESTING levels at $position")
        depth++
    }

    @PublishedApi
    internal fun leaveNested() {
        depth--
    }

    /** number of unread bytes */
    public val remaining: Int get() = limit - position

    private fun require(count: Int) {
        if (count < 0 || count > remaining) {
            throw TlDecodeException("need $count bytes at $position, only $remaining left")
        }
    }

    /** reads a 32-bit little-endian integer */
    public fun readInt(): Int {
        require(4)
        val p = position
        position += 4
        return (buffer[p].toInt() and 0xFF) or
            ((buffer[p + 1].toInt() and 0xFF) shl 8) or
            ((buffer[p + 2].toInt() and 0xFF) shl 16) or
            ((buffer[p + 3].toInt() and 0xFF) shl 24)
    }

    /** returns the next 32-bit integer without consuming it */
    public fun peekInt(): Int {
        val p = position
        val value = readInt()
        position = p
        return value
    }

    /** reads a 64-bit little-endian integer */
    public fun readLong(): Long {
        val low = readInt().toLong() and 0xFFFFFFFFL
        val high = readInt().toLong()
        return (high shl 32) or low
    }

    /** reads an IEEE 754 double */
    public fun readDouble(): Double = Double.fromBits(readLong())

    /** reads a boxed `Bool` (`boolTrue` / `boolFalse`) */
    public fun readBool(): Boolean = when (val id = readInt()) {
        TlConstants.BOOL_TRUE -> true
        TlConstants.BOOL_FALSE -> false
        else -> throw TlDecodeException.unexpectedConstructor(id, "Bool")
    }

    /** reads 16 raw bytes (`int128`) */
    public fun readInt128(): ByteArray = readRaw(16)

    /** reads 32 raw bytes (`int256`) */
    public fun readInt256(): ByteArray = readRaw(32)

    /** reads exactly [count] raw bytes */
    public fun readRaw(count: Int): ByteArray {
        require(count)
        val out = buffer.copyOfRange(position, position + count)
        position += count
        return out
    }

    /** skips [count] bytes */
    public fun skip(count: Int) {
        require(count)
        position += count
    }

    /** reads TL `bytes`: length prefix, data, padding */
    public fun readBytes(): ByteArray {
        require(1)
        val first = buffer[position].toInt() and 0xFF
        val length: Int
        val header: Int
        if (first <= 253) {
            length = first
            header = 1
        } else if (first == 254) {
            require(4)
            length = (buffer[position + 1].toInt() and 0xFF) or
                ((buffer[position + 2].toInt() and 0xFF) shl 8) or
                ((buffer[position + 3].toInt() and 0xFF) shl 16)
            header = 4
        } else {
            throw TlDecodeException("invalid bytes length marker 255 at $position")
        }
        val padding = (4 - (header + length) % 4) % 4
        require(header + length + padding)
        position += header
        val out = buffer.copyOfRange(position, position + length)
        position += length + padding
        return out
    }

    /** reads a TL `string` and decodes it as UTF-8 */
    public fun readString(): String = readBytes().decodeToString()

    /** reads a boxed `Vector t`, decoding each element with [readElement] */
    public inline fun <T> readVector(readElement: TlReader.() -> T): List<T> {
        val id = readInt()
        if (id != TlConstants.VECTOR) throw TlDecodeException.unexpectedConstructor(id, "Vector")
        return readBareVector(readElement)
    }

    /** reads a bare `vector t` (count followed by elements) */
    public inline fun <T> readBareVector(readElement: TlReader.() -> T): List<T> {
        val count = readInt()
        val list = ArrayList<T>(vectorCapacity(count))
        repeat(count) { list.add(readElement()) }
        return list
    }

    /**
     * checks a vector's [count] against the bytes left and returns the capacity to presize its list with:
     * every element takes at least 4 bytes (TL values are 4-byte aligned), and at most
     * [MAX_VECTOR_PRESIZE] slots are allocated before elements arrive, so a count costs no memory its
     * elements do not
     */
    @PublishedApi
    internal fun vectorCapacity(count: Int): Int {
        if (count < 0 || count > remaining / 4) {
            throw TlDecodeException("invalid vector size $count with $remaining bytes left")
        }
        return minOf(count, MAX_VECTOR_PRESIZE)
    }

    /** reads a boxed `Vector t` whose elements are decoded with [decoder] */
    public fun <T> readVector(decoder: TlDecoder<T>): List<T> = readVector { decoder.decode(this) }

    /**
     * reads a boxed `Vector t` like [readVector]; inside [readRecovering] an element that hits an
     * unknown constructor can become [TlRecoverableDecoder.undecodable]. [followedByVector] says
     * that the next value after the vector is always a boxed vector
     */
    public fun <T> readVector(decoder: TlRecoverableDecoder<T>, followedByVector: Boolean): List<T> {
        val skips = skips ?: return readVector(decoder)
        expectConstructor(TlConstants.VECTOR, "Vector")
        val count = readInt()
        val list = ArrayList<T>(vectorCapacity(count))
        for (i in 0 until count) {
            val start = position
            val skip = skips[start]
            if (skip != null) {
                list.add(decoder.undecodable(readRaw(skip.end - start), skip.unknownConstructorId))
                continue
            }
            try {
                list.add(decoder.decode(this))
            } catch (e: RecoverySignal) {
                e.frames.add(Frame(start, position, i == count - 1, followedByVector, decoder))
                throw e
            } catch (e: TlDecodeException) {
                val unknown = e.constructorId ?: throw e
                throw RecoverySignal(e, unknown).also { it.frames.add(Frame(start, position, i == count - 1, followedByVector, decoder)) }
            }
        }
        return list
    }

    /**
     * runs [decode] on this reader, which must end at its limit. TL has no element lengths, so when an
     * element of a vector read with a [TlRecoverableDecoder] holds an unknown constructor, the end of
     * that element is searched: the next 4-byte position where another element (or the vector after
     * it) starts and from which everything decodes exactly up to the limit. the element becomes the
     * type's stand-in and [onSkip] gets its range; without such a position the first error is thrown
     */
    public fun <T> readRecovering(onSkip: ((start: Int, end: Int, unknownConstructorId: Int) -> Unit)? = null, decode: TlReader.() -> T): T {
        check(skips == null) { "readRecovering does not nest" }
        val start = position
        skips = emptyMap()
        try {
            val signal = try {
                return decode()
            } catch (e: RecoverySignal) {
                e
            }
            val found = search(start, emptyMap(), signal, decode, intArrayOf(MAX_ATTEMPTS)) ?: throw signal.cause
            if (onSkip != null) {
                val used = found.skips.entries.sortedBy { it.key }
                var end = start
                for ((at, skip) in used) {
                    // a skip inside a larger one was never reached
                    if (at < end) continue
                    onSkip(at, skip.end, skip.unknownConstructorId)
                    end = skip.end
                }
            }
            return found.value
        } finally {
            skips = null
        }
    }

    // depth first over the possible ends of the innermost failed element, then of the elements around it
    private fun <T> search(start: Int, done: Map<Int, Skip>, signal: RecoverySignal, decode: TlReader.() -> T, budget: IntArray): Found<T>? {
        for (frame in signal.frames) {
            var tried = 0
            fun attempt(end: Int): Found<T>? {
                tried++
                budget[0]--
                val next = done + (frame.start to Skip(end, signal.unknownConstructorId))
                position = start
                skips = next
                return try {
                    val value = decode()
                    if (remaining == 0) Found(value, next) else null
                } catch (e: RecoverySignal) {
                    search(start, next, e, decode, budget)
                } catch (_: TlDecodeException) {
                    null
                }
            }
            // a vector at the very end, e.g. a function result, ends at the limit
            if (frame.last && !frame.followedByVector && budget[0] > 0) attempt(limit)?.let { return it }
            var end = frame.failedAt
            while (end + 4 <= limit && tried < MAX_CANDIDATES && budget[0] > 0) {
                val id = intAt(end)
                val plausible = when {
                    !frame.last -> frame.decoder.isConstructor(id)
                    frame.followedByVector -> id == TlConstants.VECTOR
                    else -> true
                }
                if (plausible) attempt(end)?.let { return it }
                end += 4
            }
        }
        return null
    }

    private fun intAt(index: Int): Int =
        (buffer[index].toInt() and 0xFF) or
            ((buffer[index + 1].toInt() and 0xFF) shl 8) or
            ((buffer[index + 2].toInt() and 0xFF) shl 16) or
            ((buffer[index + 3].toInt() and 0xFF) shl 24)

    /** reads the constructor number and checks that it equals [expected] */
    public fun expectConstructor(expected: Int, typeName: String) {
        val id = readInt()
        if (id != expected) throw TlDecodeException.unexpectedConstructor(id, typeName)
    }
}

/** levels of recursive types one value may nest, far beyond what telegram sends (formatted text, instant view blocks, json) */
public const val MAX_TL_NESTING: Int = 128

private const val MAX_ATTEMPTS = 256
private const val MAX_CANDIDATES = 8

// list slots allocated for a vector before its elements are read; a longer vector grows as they arrive
private const val MAX_VECTOR_PRESIZE = 4096

private class Skip(val end: Int, val unknownConstructorId: Int)

private class Found<T>(val value: T, val skips: Map<Int, Skip>)

// an element of a recoverable vector that failed: where it starts and where the failure was
private class Frame(
    val start: Int,
    val failedAt: Int,
    val last: Boolean,
    val followedByVector: Boolean,
    val decoder: TlRecoverableDecoder<*>,
)

// carries a failed element out to readRecovering, innermost frame first
private class RecoverySignal(override val cause: TlDecodeException, val unknownConstructorId: Int) :
    RuntimeException(cause.message, cause, false, false) {
    val frames = ArrayList<Frame>(2)
}
