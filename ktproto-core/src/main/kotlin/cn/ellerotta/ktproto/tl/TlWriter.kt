package cn.ellerotta.ktproto.tl

/** growable little-endian buffer that writes TL values, see https://core.telegram.org/mtproto/serialize */
public class TlWriter(initialCapacity: Int = 64) {
    private var buffer = ByteArray(maxOf(initialCapacity, 16))

    /** number of bytes written so far */
    public var size: Int = 0
        private set

    private fun ensure(extra: Int) {
        val needed = size + extra
        if (needed > buffer.size) {
            var newSize = buffer.size * 2
            while (newSize < needed) newSize *= 2
            buffer = buffer.copyOf(newSize)
        }
    }

    /** writes a 32-bit little-endian integer (`int`) */
    public fun writeInt(value: Int) {
        ensure(4)
        buffer[size] = value.toByte()
        buffer[size + 1] = (value ushr 8).toByte()
        buffer[size + 2] = (value ushr 16).toByte()
        buffer[size + 3] = (value ushr 24).toByte()
        size += 4
    }

    /** writes a 64-bit little-endian integer (`long`) */
    public fun writeLong(value: Long) {
        writeInt(value.toInt())
        writeInt((value ushr 32).toInt())
    }

    /** writes an IEEE 754 double (`double`) */
    public fun writeDouble(value: Double) {
        writeLong(value.toRawBits())
    }

    /** writes `boolTrue` or `boolFalse` (boxed `Bool`) */
    public fun writeBool(value: Boolean) {
        writeInt(if (value) TlConstants.BOOL_TRUE else TlConstants.BOOL_FALSE)
    }

    /** writes a 128-bit value as its 16 raw bytes (`int128`) */
    public fun writeInt128(value: ByteArray) {
        require(value.size == 16) { "int128 must be 16 bytes, got ${value.size}" }
        writeRaw(value)
    }

    /** writes a 256-bit value as its 32 raw bytes (`int256`) */
    public fun writeInt256(value: ByteArray) {
        require(value.size == 32) { "int256 must be 32 bytes, got ${value.size}" }
        writeRaw(value)
    }

    /** writes [value] as TL `bytes`: length prefix, data, zero padding to a multiple of 4 */
    public fun writeBytes(value: ByteArray) {
        writeBytes(value, 0, value.size)
    }

    /** writes [length] bytes of [value] starting at [offset] as TL `bytes` */
    public fun writeBytes(value: ByteArray, offset: Int, length: Int) {
        require(length <= TlConstants.MAX_BYTES_LENGTH) { "bytes too long: $length" }
        val header: Int
        if (length <= 253) {
            ensure(1)
            buffer[size++] = length.toByte()
            header = 1
        } else {
            ensure(4)
            buffer[size] = 254.toByte()
            buffer[size + 1] = length.toByte()
            buffer[size + 2] = (length ushr 8).toByte()
            buffer[size + 3] = (length ushr 16).toByte()
            size += 4
            header = 4
        }
        writeRaw(value, offset, length)
        val padding = (4 - (header + length) % 4) % 4
        ensure(padding)
        repeat(padding) { buffer[size++] = 0 }
    }

    /** writes [value] encoded as UTF-8 TL `string` */
    public fun writeString(value: String) {
        writeBytes(value.encodeToByteArray())
    }

    /** writes raw bytes without any prefix or padding */
    public fun writeRaw(value: ByteArray, offset: Int = 0, length: Int = value.size - offset) {
        ensure(length)
        value.copyInto(buffer, size, offset, offset + length)
        size += length
    }

    /**
     * writes a boxed `Vector t`: the `vector` constructor number, the element count and the elements written
     * by [writeElement]
     */
    public inline fun <T> writeVector(items: List<T>, writeElement: TlWriter.(T) -> Unit) {
        writeInt(TlConstants.VECTOR)
        writeBareVector(items, writeElement)
    }

    /** writes a bare `vector t`: element count followed by the elements */
    public inline fun <T> writeBareVector(items: List<T>, writeElement: TlWriter.(T) -> Unit) {
        writeInt(items.size)
        for (item in items) writeElement(item)
    }

    /** overwrites a 32-bit integer at an absolute [position] that was already written */
    public fun setInt(position: Int, value: Int) {
        require(position in 0..size - 4) { "position $position out of range" }
        buffer[position] = value.toByte()
        buffer[position + 1] = (value ushr 8).toByte()
        buffer[position + 2] = (value ushr 16).toByte()
        buffer[position + 3] = (value ushr 24).toByte()
    }

    /** returns a copy of the written bytes */
    public fun toByteArray(): ByteArray = buffer.copyOf(size)
}
