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
    /** the method's name in the schema, `channels.getFullChannel`; generated functions have it, others give their class name */
    public val methodName: String get() = this::class.simpleName.orEmpty()

    /** the call a wrapper (`invokeWithLayer`, `initConnection`, `invokeAfterMsg`, …) carries in its `query`, null for other methods */
    public val wrappedQuery: TlFunction<*>? get() = null

    /** decodes the boxed result of this function from [reader] */
    public fun decodeResult(reader: TlReader): R
}

/** the call inside every wrapper ([TlFunction.wrappedQuery]), this one when it wraps nothing */
public fun TlFunction<*>.innermost(): TlFunction<*> {
    var f: TlFunction<*> = this
    while (true) f = f.wrappedQuery ?: return f
}

/** decodes values of type [T] from a [TlReader] */
public fun interface TlDecoder<out T> {
    /** reads one value of type [T] */
    public fun decode(reader: TlReader): T
}

/**
 * decoder of a type whose elements in vectors can be replaced by a stand-in when they hold a
 * constructor the schema does not know, see [TlReader.readRecovering]
 */
public interface TlRecoverableDecoder<out T> : TlDecoder<T> {
    /** whether [id] is the constructor number of one of the type's constructors */
    public fun isConstructor(id: Int): Boolean

    /** the stand-in for an element whose tl [bytes] could not be decoded because of [unknownConstructorId] */
    public fun undecodable(bytes: ByteArray, unknownConstructorId: Int): T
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
