package cn.ellerotta.ktproto.tl

/** thrown when TL data cannot be decoded: truncated input, an unknown constructor number or an invalid length */
public class TlDecodeException(
    message: String,
    public val constructorId: Int? = null,
) : RuntimeException(message) {
    public companion object {
        /** creates the exception for a constructor number that is not valid for [typeName] */
        public fun unexpectedConstructor(id: Int, typeName: String): TlDecodeException =
            TlDecodeException("unexpected constructor 0x${id.toUInt().toString(16)} for $typeName", id)
    }
}
