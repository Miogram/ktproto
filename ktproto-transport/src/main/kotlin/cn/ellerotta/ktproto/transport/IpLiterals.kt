package cn.ellerotta.ktproto.transport

import cn.ellerotta.ktproto.InternalKtprotoApi

/**
 * the 4 or 16 bytes of an ipv4 or ipv6 literal ([host] with or without brackets, a dotted ipv4 tail
 * allowed), null for anything else, a name in particular. never asks a resolver, unlike
 * `InetAddress.getByName`, which looks up any text it cannot parse
 */
@InternalKtprotoApi
public fun ipLiteral(host: String): ByteArray? = v4(host) ?: ipv6(host.removeSurrounding("[", "]"))

private fun v4(host: String): ByteArray? {
    val parts = host.split('.')
    if (parts.size != 4) return null
    val bytes = ByteArray(4)
    for ((i, part) in parts.withIndex()) {
        if (part.isEmpty() || part.length > 3 || part.any { it !in '0'..'9' }) return null
        val value = part.toInt()
        if (value > 255) return null
        bytes[i] = value.toByte()
    }
    return bytes
}

private fun ipv6(text: String): ByteArray? {
    val halves = text.split("::")
    if (halves.size > 2) return null
    val words = halves.mapIndexed { half, part ->
        val groups = if (part.isEmpty()) emptyList() else part.split(':')
        groups.flatMapIndexed { i, group ->
            // only the very last group may be a dotted ipv4 address
            val tail = if (half == halves.lastIndex && i == groups.lastIndex) v4(group) else null
            when {
                tail != null -> listOf(word(tail[0], tail[1]), word(tail[2], tail[3]))
                group.length in 1..4 && group.all { it.isHex() } -> listOf(group.toInt(16))
                else -> return null
            }
        }
    }
    val zeros = 8 - words.sumOf { it.size }
    if (if (halves.size == 2) zeros < 1 else zeros != 0) return null
    val all = words.first() + List(if (halves.size == 2) zeros else 0) { 0 } + words.drop(1).flatten()
    return ByteArray(16) { (all[it / 2] shr (if (it % 2 == 0) 8 else 0)).toByte() }
}

private fun word(high: Byte, low: Byte): Int = ((high.toInt() and 0xff) shl 8) or (low.toInt() and 0xff)

private fun Char.isHex(): Boolean = this in '0'..'9' || this in 'a'..'f' || this in 'A'..'F'
