package cn.ellerotta.ktproto.transport

import java.net.InetAddress

/**
 * the client side of a socks5 proxy's handshake over [connection], to [host]:[port] behind it
 * (https://www.rfc-editor.org/rfc/rfc1928). like telegram's apps it offers no authentication and
 * a username with a password (https://www.rfc-editor.org/rfc/rfc1929), empty ones when the proxy
 * asks and none were given
 */
internal suspend fun socks5Handshake(connection: Connection, host: String, port: Int, username: String?, password: String?) {
    connection.write(byteArrayOf(SOCKS_VERSION, 2, METHOD_NONE, METHOD_PASSWORD))
    val choice = connection.readExactly(2)
    if (choice[0] != SOCKS_VERSION) throw TransportClosedException("not a socks5 proxy")
    when (choice[1]) {
        METHOD_NONE -> Unit
        METHOD_PASSWORD -> authenticate(connection, username.orEmpty(), password.orEmpty())
        else -> throw TransportClosedException("the socks5 proxy takes none of the offered authentications")
    }
    connection.write(connectRequest(host, port))
    val head = connection.readExactly(4)
    if (head[0] != SOCKS_VERSION) throw TransportClosedException("not a socks5 reply")
    val reply = head[1].toInt() and 0xff
    if (reply != 0) throw TransportClosedException("the socks5 proxy cannot connect to $host:$port: ${REPLIES.getOrElse(reply) { "error $reply" }}")
    // the address the proxy bound for us, then its port: read and dropped
    val bound = when (head[3]) {
        ADDRESS_IPV4 -> 4
        ADDRESS_IPV6 -> 16
        ADDRESS_DOMAIN -> connection.readExactly(1)[0].toInt() and 0xff
        else -> throw TransportClosedException("unknown socks5 address type ${head[3]}")
    }
    connection.readExactly(bound + 2)
}

private suspend fun authenticate(connection: Connection, username: String, password: String) {
    val user = username.toByteArray(Charsets.UTF_8)
    val pass = password.toByteArray(Charsets.UTF_8)
    if (user.size > 255 || pass.size > 255) throw TransportClosedException("socks5 username and password are 255 bytes at most")
    connection.write(byteArrayOf(AUTH_VERSION, user.size.toByte()) + user + byteArrayOf(pass.size.toByte()) + pass)
    val status = connection.readExactly(2)
    if (status[1] != 0.toByte()) throw TransportClosedException("the socks5 proxy rejected the username or password")
}

/** `CONNECT` to [host]:[port]: an ip address as it is, a name for the proxy to resolve; nothing is resolved here */
internal fun connectRequest(host: String, port: Int): ByteArray {
    val address = ipv4(host)?.let { byteArrayOf(ADDRESS_IPV4) + it }
        ?: if (':' in host) ipv6(host)
        else host.toByteArray(Charsets.UTF_8).let { name ->
            if (name.size > 255) throw TransportClosedException("host name too long for socks5")
            byteArrayOf(ADDRESS_DOMAIN, name.size.toByte()) + name
        }
    return byteArrayOf(SOCKS_VERSION, COMMAND_CONNECT, 0) + address + byteArrayOf((port shr 8).toByte(), port.toByte())
}

// an ipv6 literal, checked first: InetAddress would resolve anything else with the local resolver, outside the proxy
private fun ipv6(host: String): ByteArray {
    val literal = host.removeSurrounding("[", "]")
    if (!isIpv6Literal(literal)) throw TransportClosedException("not an ip address or host name: $host")
    val address = InetAddress.getByName(literal).address
    // an ipv4-mapped literal comes back as its ipv4 address
    return if (address.size == 4) byteArrayOf(ADDRESS_IPV4) + address else byteArrayOf(ADDRESS_IPV6) + address
}

private fun ipv4(host: String): ByteArray? {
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

private const val SOCKS_VERSION: Byte = 5
private const val AUTH_VERSION: Byte = 1
private const val METHOD_NONE: Byte = 0
private const val METHOD_PASSWORD: Byte = 2
private const val COMMAND_CONNECT: Byte = 1
private const val ADDRESS_IPV4: Byte = 1
private const val ADDRESS_DOMAIN: Byte = 3
private const val ADDRESS_IPV6: Byte = 4

private val REPLIES = listOf(
    "succeeded", "general failure", "not allowed by the ruleset", "network unreachable", "host unreachable",
    "connection refused", "ttl expired", "command not supported", "address type not supported",
)
