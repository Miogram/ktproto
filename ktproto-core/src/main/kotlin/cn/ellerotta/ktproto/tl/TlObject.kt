package cn.ellerotta.ktproto.tl

/** a value of a boxed TL type: a constructor with its fields, see https://core.telegram.org/mtproto/serialize */
public interface TlObject {
    /** the 32-bit constructor number of this constructor */
    public val constructorId: Int

    /** writes the fields of this constructor without the constructor number (bare form) */
    public fun serializeBare(writer: TlWriter)

    /** writes the constructor number followed by the fields (boxed form) */
    public fun serialize(writer: TlWriter) {
        writer.writeInt(constructorId)
        serializeBare(writer)
    }
}

/** a TL function (an RPC method) whose result has Kotlin type [R] */
public interface TlFunction<out R> : TlObject {
    /** decodes the boxed result of this function from [reader] */
    public fun decodeResult(reader: TlReader): R
}

/** decodes values of type [T] from a [TlReader] */
public fun interface TlDecoder<out T> {
    /** reads one value of type [T] */
    public fun decode(reader: TlReader): T
}

/** serializes this object in boxed form into a new byte array */
public fun TlObject.toByteArray(): ByteArray {
    val writer = TlWriter()
    serialize(writer)
    return writer.toByteArray()
}

/** decodes a single value from [bytes] */
public fun <T> TlDecoder<T>.decode(bytes: ByteArray): T {
    val reader = TlReader(bytes)
    val value = decode(reader)
    if (reader.remaining != 0) {
        throw TlDecodeException("${reader.remaining} trailing bytes after decoding")
    }
    return value
}
