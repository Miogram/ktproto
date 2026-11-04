package cn.ellerotta.ktproto.tl

private const val PREVIEW_BYTES = 16

/**
 * short human readable form of a byte array for `toString()` of generated classes and logs: the size and the
 * first bytes in hex, for example `[4 bytes 0a0b0c0d]`
 */
public fun tlBytesToString(bytes: ByteArray?): String {
    if (bytes == null) return "null"
    val sb = StringBuilder("[").append(bytes.size).append(" bytes")
    if (bytes.isNotEmpty()) sb.append(' ')
    for (i in 0 until minOf(bytes.size, PREVIEW_BYTES)) {
        val v = bytes[i].toInt() and 0xFF
        sb.append(HEX[v ushr 4]).append(HEX[v and 0xF])
    }
    if (bytes.size > PREVIEW_BYTES) sb.append("...")
    return sb.append(']').toString()
}

private const val HEX = "0123456789abcdef"

/** content equality of two lists of byte arrays, used by generated `equals` for `Vector<bytes>` */
public fun tlBytesListEquals(a: List<ByteArray>?, b: List<ByteArray>?): Boolean {
    if (a === b) return true
    if (a == null || b == null || a.size != b.size) return false
    for (i in a.indices) if (!a[i].contentEquals(b[i])) return false
    return true
}

/** content hash of a list of byte arrays, used by generated `hashCode` for `Vector<bytes>` */
public fun tlBytesListHashCode(list: List<ByteArray>?): Int {
    if (list == null) return 0
    var h = 1
    for (item in list) h = 31 * h + item.contentHashCode()
    return h
}

/** string form of a list of byte arrays, used by generated `toString` for `Vector<bytes>` */
public fun tlBytesListToString(list: List<ByteArray>?): String =
    list?.joinToString(prefix = "[", postfix = "]") { tlBytesToString(it) } ?: "null"

/** what generated `toString` prints instead of a secret field: `<hidden>`, `null` for an absent one */
public fun tlHidden(value: Any?): String = if (value == null) "null" else "<hidden>"

/**
 * a phone number for generated `toString`: the first digits and the last two, the rest masked, for example
 * `+7999 *** ** 67` for `79991234567`; numbers of fewer than 7 digits are masked whole
 */
public fun tlMaskPhone(phone: String?): String {
    if (phone == null) return "null"
    val digits = phone.filter(Char::isDigit)
    if (digits.length < 7) return "*".repeat(digits.length)
    val shown = (digits.length - 7).coerceIn(1, 4)
    val masked = "*".repeat(digits.length - shown - 2).chunked(3).joinToString(" ")
    return "+${digits.take(shown)} $masked ${digits.takeLast(2)}"
}
