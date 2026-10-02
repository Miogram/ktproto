package cn.ellerotta.ktproto.tl

/**
 * Constructor numbers that the TL runtime handles itself.
 *
 * Values are taken from the [API schema](https://core.telegram.org/schema) and the
 * [MTProto schema](https://core.telegram.org/schema/mtproto).
 */
public object TlConstants {
    /** `vector#1cb5c415 {t:Type} # [ t ] = Vector t;` */
    public const val VECTOR: Int = 0x1cb5c415

    /** `boolTrue#997275b5 = Bool;` */
    public const val BOOL_TRUE: Int = 0x997275b5.toInt()

    /** `boolFalse#bc799737 = Bool;` */
    public const val BOOL_FALSE: Int = 0xbc799737.toInt()

    /** `gzip_packed#3072cfa1 packed_data:bytes = Object;` */
    public const val GZIP_PACKED: Int = 0x3072cfa1

    /** Largest length a TL `string`/`bytes` can encode (three length bytes). */
    public const val MAX_BYTES_LENGTH: Int = 0xFFFFFF
}
