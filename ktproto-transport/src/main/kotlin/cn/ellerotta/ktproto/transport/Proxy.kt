package cn.ellerotta.ktproto.transport

import java.util.Base64

/** a proxy every connection goes through, see https://core.telegram.org/api/links#proxy-links */
public sealed interface TransportProxy {
    /** the proxy's host name or ip address */
    public val host: String

    /** the proxy's port */
    public val port: Int

    /**
     * an mtproto proxy with its [secret] as a link carries it (hex or base64url): 16 bytes, `dd` and
     * 16 bytes (padded intermediate) or `ee`, 16 bytes and a domain (fake tls), see [MtProxySecret]
     */
    public data class MtProxy(override val host: String, override val port: Int, val secret: String) : TransportProxy {
        /** the secret is the proxy's key: hidden, so a proxy in a log does not carry it */
        override fun toString(): String = "MtProxy(host=$host, port=$port, secret=<hidden>)"
    }

    /** a socks5 proxy, with a [username] and [password] when it asks for them (https://www.rfc-editor.org/rfc/rfc1929) */
    public data class Socks5(
        override val host: String,
        override val port: Int,
        val username: String? = null,
        val password: String? = null,
    ) : TransportProxy {
        /** the password hidden, null when there is none */
        override fun toString(): String = "Socks5(host=$host, port=$port, username=$username, password=${if (password == null) "null" else "<hidden>"})"
    }

    /**
     * a WEB proxy: an mtproxy whose connections travel as streams of one carrier session, a hidden web
     * view of the app that talks https to a relay at [host] under the optional base [path]
     * (tproxy-server's PROTOCOL.md). [host] is a lower case
     * ascii host name, [path] empty or `/`-separated segments without a slash at either end, [secret]
     * the mtproxy secret in lower case hex, 16 bytes or `dd` and 16 bytes; [parse] makes one from what a
     * user or a link gives. the port is always 443, and a [WebProxyTunnel] in [TransportOptions] carries it
     */
    public data class Web(override val host: String, val path: String, val secret: String) : TransportProxy {
        init {
            require(webHost(host) == host) { "not a canonical web proxy host" }
            require(webPathValid(path)) { "not a canonical web proxy base path" }
            require(webSecret(secret) == secret) { "not a canonical web proxy secret" }
        }

        /** always 443: the relay is an https site */
        override val port: Int get() = WEB_PROXY_PORT

        /** `host` or `host/path`, what settings and links show */
        public val address: String get() = if (path.isEmpty()) host else "$host/$path"

        /** the secret is the proxy's key: hidden, so a proxy in a log does not carry it */
        override fun toString(): String = "Web(host=$host, path=$path, secret=<hidden>)"

        public companion object {
            /**
             * a WEB proxy at [address] (`host` or `host/path`; an `https://` in front and one `/` at the end
             * are dropped, the host is lower cased and an internationalized one put in its ascii form) with
             * [secret] (hex or base64url, 16 bytes or `dd` and 16 bytes); null when either is not one. an `ee`
             * secret is refused: the relay carries raw mtproxy bytes, without the tls its proxy would expect
             */
            public fun parse(address: String, secret: String): Web? {
                val (host, path) = webAddress(address) ?: return null
                return Web(host, path, webSecret(secret) ?: return null)
            }
        }
    }
}

/**
 * a parsed mtproxy secret: the 16 byte [key] of the obfuscation, whether the proxy needs
 * [padded] intermediate framing (`dd` and `ee` secrets) and the [domain] a fake tls (`ee`)
 * secret names, see https://core.telegram.org/mtproto/mtproto-transports#transport-obfuscation
 */
public class MtProxySecret private constructor(
    /** the obfuscation key */
    public val key: ByteArray,
    /** padded intermediate framing (`dd` and `ee` secrets) */
    public val padded: Boolean,
    /** the server name of a fake tls secret (`ee`), null for the others */
    public val domain: String?,
) {
    public companion object {
        /** parses [text] as hex or base64url like telegram's apps; null when it is neither or has no known shape */
        public fun parse(text: String): MtProxySecret? {
            val trimmed = text.trim()
            if (trimmed.isEmpty()) return null
            val bytes = hex(trimmed) ?: base64(trimmed) ?: return null
            return of(bytes)
        }

        private fun of(bytes: ByteArray): MtProxySecret? = when {
            bytes.size == 16 -> MtProxySecret(bytes, padded = false, domain = null)
            bytes.size == 17 && bytes[0] == 0xdd.toByte() -> MtProxySecret(bytes.copyOfRange(1, 17), padded = true, domain = null)
            bytes.size > 17 && bytes[0] == 0xee.toByte() -> {
                val domain = bytes.copyOfRange(17, bytes.size).toString(Charsets.UTF_8)
                MtProxySecret(bytes.copyOfRange(1, 17), padded = true, domain = domain)
            }
            else -> null
        }

        private fun hex(text: String): ByteArray? {
            if (text.length % 2 != 0 || text.any { Character.digit(it, 16) < 0 }) return null
            return ByteArray(text.length / 2) { ((Character.digit(text[2 * it], 16) shl 4) or Character.digit(text[2 * it + 1], 16)).toByte() }
        }

        // links use base64url, some carry the standard alphabet or padding
        private fun base64(text: String): ByteArray? {
            val url = text.trimEnd('=').replace('+', '-').replace('/', '_')
            return try {
                Base64.getUrlDecoder().decode(url)
            } catch (_: IllegalArgumentException) {
                null
            }
        }
    }
}
