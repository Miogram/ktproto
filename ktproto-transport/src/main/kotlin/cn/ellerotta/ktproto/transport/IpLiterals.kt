package cn.ellerotta.ktproto.transport

import cn.ellerotta.ktproto.InternalKtprotoApi

/** four decimal parts of 0 to 255, no sign and no leading zero */
@InternalKtprotoApi
public fun isIpv4Literal(host: String): Boolean {
    val parts = host.split('.')
    return parts.size == 4 && parts.all { part ->
        part.length in 1..3 && part.all { it in '0'..'9' } && (part.length == 1 || part[0] != '0') && part.toInt() <= 255
    }
}

/** eight groups of 1 to 4 hex digits, `::` once for a run of zero groups, the last two groups optionally as ipv4; no zone */
@InternalKtprotoApi
public fun isIpv6Literal(host: String): Boolean {
    if (host.count { it == ':' } < 2 || host.indexOf("::") != host.lastIndexOf("::") || ":::" in host) return false
    val compressed = "::" in host
    val groups = host.split("::").flatMap { half -> if (half.isEmpty()) emptyList() else half.split(':') }
    if (groups.any { it.isEmpty() }) return false
    val tail = groups.lastOrNull()?.takeIf { '.' in it }
    if (tail != null && (!host.endsWith(tail) || !isIpv4Literal(tail))) return false
    val hex = if (tail != null) groups.dropLast(1) else groups
    if (!hex.all { group -> group.length in 1..4 && group.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' } }) return false
    val count = hex.size + if (tail != null) 2 else 0
    return if (compressed) count <= 7 else count == 8
}
