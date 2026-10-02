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
        if (count < 0 || count > remaining) {
            throw TlDecodeException("invalid vector size $count with $remaining bytes left")
        }
        val list = ArrayList<T>(count)
        repeat(count) { list.add(readElement()) }
        return list
    }

    /** reads a boxed `Vector t` whose elements are decoded with [decoder] */
    public fun <T> readVector(decoder: TlDecoder<T>): List<T> = readVector { decoder.decode(this) }

    /** reads the constructor number and checks that it equals [expected] */
    public fun expectConstructor(expected: Int, typeName: String) {
        val id = readInt()
        if (id != expected) throw TlDecodeException.unexpectedConstructor(id, typeName)
    }
}
