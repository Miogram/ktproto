package cn.ellerotta.ktproto.client

/**
 * turns the bytes of a `photoStrippedSize` (type `i`) into a jpeg: the server drops the common
 * jfif header (quality 20 quantization, standard huffman tables, 4:2:0) and keeps a version byte,
 * the height and the width; null for anything else. the result is a tiny image for previews
 * while the real size downloads
 *
 * see https://core.telegram.org/api/files#stripped-thumbnails
 */
public fun expandStrippedThumbnail(stripped: ByteArray): ByteArray? {
    if (stripped.size < 3 || stripped[0] != 1.toByte()) return null
    val jpeg = STRIPPED_HEADER.copyOf()
    jpeg[STRIPPED_HEIGHT] = stripped[1]
    jpeg[STRIPPED_WIDTH] = stripped[2]
    return jpeg + stripped.copyOfRange(3, stripped.size) + byteArrayOf(0xff.toByte(), 0xd9.toByte())
}

private const val STRIPPED_HEIGHT = 164
private const val STRIPPED_WIDTH = 166

private val STRIPPED_HEADER: ByteArray = (
    "ffd8ffe000104a46494600010100000100010000ffdb004300281c1e231e19282321232d2b28303c64413c37373c7b58" +
    "5d4964918099968f808c8aa0b4e6c3a0aadaad8a8cc8ffcbdaeef5ffffff9bc1fffffffaffe6fdfff8ffdb0043012b2d" +
    "2d3c353c76414176f8a58ca5f8f8f8f8f8f8f8f8f8f8f8f8f8f8f8f8f8f8f8f8f8f8f8f8f8f8f8f8f8f8f8f8f8f8f8f8" +
    "f8f8f8f8f8f8f8f8f8f8f8f8f8f8ffc00011080000000003012200021101031101ffc4001f0000010501010101010100" +
    "000000000000000102030405060708090a0bffc400b5100002010303020403050504040000017d010203000411051221" +
    "31410613516107227114328191a1082342b1c11552d1f02433627282090a161718191a25262728292a3435363738393a" +
    "434445464748494a535455565758595a636465666768696a737475767778797a838485868788898a9293949596979899" +
    "9aa2a3a4a5a6a7a8a9aab2b3b4b5b6b7b8b9bac2c3c4c5c6c7c8c9cad2d3d4d5d6d7d8d9dae1e2e3e4e5e6e7e8e9eaf1" +
    "f2f3f4f5f6f7f8f9faffc4001f0100030101010101010101010000000000000102030405060708090a0bffc400b51100" +
    "020102040403040705040400010277000102031104052131061241510761711322328108144291a1b1c109233352f015" +
    "6272d10a162434e125f11718191a262728292a35363738393a434445464748494a535455565758595a63646566676869" +
    "6a737475767778797a82838485868788898a92939495969798999aa2a3a4a5a6a7a8a9aab2b3b4b5b6b7b8b9bac2c3c4" +
    "c5c6c7c8c9cad2d3d4d5d6d7d8d9dae2e3e4e5e6e7e8e9eaf2f3f4f5f6f7f8f9faffda000c03010002110311003f00"
    ).chunked(2).map { it.toInt(16).toByte() }.toByteArray()
