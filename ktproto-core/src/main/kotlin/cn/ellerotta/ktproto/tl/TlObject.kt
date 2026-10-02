package cn.ellerotta.ktproto.tl

/**
 * A value of a boxed TL type: a constructor with its fields.
 *
 * Generated constructor classes implement this interface. The boxed serialization is the
 * 32-bit constructor number followed by the bare serialization of the fields, as described in
 * [Binary Data Serialization](https://core.telegram.org/mtproto/serialize).
 */
public interface TlObject {
    /** The 32-bit constructor number of this constructor. */
    public val constructorId: Int

    /** Writes the fields of this constructor without the constructor number (bare form). */
    public fun serializeBare(writer: TlWriter)

    /** Writes the constructor number followed by the fields (boxed form). */
    public fun serialize(writer: TlWriter) {
        writer.writeInt(constructorId)
        serializeBare(writer)
    }
}

/**
 * A TL function (an RPC method) whose result has Kotlin type [R].
 *
 * The function itself is serialized like a constructor. Its result is decoded by
 * [decodeResult], so every function carries the decoder of its own return type. This keeps the
 * set of reachable decoders limited to the functions an application actually calls, which lets
 * R8 drop the rest of the schema.
 */
public interface TlFunction<out R> : TlObject {
    /** Decodes the boxed result of this function from [reader]. */
    public fun decodeResult(reader: TlReader): R
}

/**
 * Decodes values of type [T] from a [TlReader].
 *
 * Generated companion objects of constructors and types implement this interface, so a type can
 * be passed where a decoder is expected, for example `reader.readVector(User)`.
 */
public fun interface TlDecoder<out T> {
    /** Reads one value of type [T]. For boxed types this includes the constructor number. */
    public fun decode(reader: TlReader): T
}

/** Serializes this object in boxed form into a new byte array. */
public fun TlObject.toByteArray(): ByteArray {
    val writer = TlWriter()
    serialize(writer)
    return writer.toByteArray()
}

/**
 * Decodes a single value from [bytes].
 *
 * @throws TlDecodeException if the data is malformed or has trailing bytes.
 */
public fun <T> TlDecoder<T>.decode(bytes: ByteArray): T {
    val reader = TlReader(bytes)
    val value = decode(reader)
    if (reader.remaining != 0) {
        throw TlDecodeException("${reader.remaining} trailing bytes after decoding")
    }
    return value
}
