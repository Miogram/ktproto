package cn.ellerotta.ktproto.transport

import java.net.IDN
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** the port of every WEB proxy: its relay is an https site */
internal const val WEB_PROXY_PORT = 443

/**
 * where a hidden web view loads the bridge page of a WEB proxy and the one origin it may talk to. the page gets a
 * capability derived from the secret, never the secret: `https://host/[path/]?bridge=<capability>`, see
 * tproxy-server's PROTOCOL.md, "bridge url" and BASE_PATH.md there
 */
public class WebProxyBridge private constructor(
    /** the relay's lower case ascii host name */
    public val host: String,
    /** the relay's base path, empty at the root */
    public val path: String,
    /** base64url of an hmac-sha256 under the secret over the host (and path): what authenticates the bridge page */
    public val capability: String,
) {
    /** `https://host`, the exact origin of the bridge page and of every request it makes */
    public val origin: String get() = "https://$host"

    /** the bridge page's address: `https://host/` or `https://host/path/`, then `?bridge=` and the [capability] */
    public val url: String get() = "$origin${if (path.isEmpty()) "/" else "/$path/"}?bridge=$capability"

    /** the capability is a bearer credential: hidden */
    override fun toString(): String = "WebProxyBridge(origin=$origin, path=$path, capability=<hidden>)"

    public companion object {
        /** the bridge of [proxy] */
        public fun of(proxy: TransportProxy.Web): WebProxyBridge =
            WebProxyBridge(proxy.host, proxy.path, capability(proxy.host, proxy.path, hexBytes(proxy.secret)))

        // the web proxy protocol's frozen v1 and v2 labels, protocol data byte for byte: v1 at the root, v2 binds the base path too
        private const val CONTEXT_ROOT = "tdesktop-web-proxy-bridge-v1\n"
        private const val CONTEXT_PATH = "tdesktop-web-proxy-bridge-v2\n"

        internal fun capability(host: String, path: String, secret: ByteArray): String {
            val context = if (path.isEmpty()) CONTEXT_ROOT + host else "$CONTEXT_PATH$host\n$path"
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(secret, "HmacSHA256"))
            return Base64.getUrlEncoder().withoutPadding().encodeToString(mac.doFinal(context.toByteArray(Charsets.UTF_8)))
        }
    }
}

/**
 * [text] as a WEB proxy's host and base path: an `https://` in front and one `/` at the end dropped, the host an
 * ascii dns name (an internationalized one in its ascii form, lower cased) of two labels or more that is no ip
 * address, the path as [webPathValid] wants it; null for anything else (a port, a query, user info)
 */
internal fun webAddress(text: String): Pair<String, String>? {
    var rest = text.trim()
    if (rest.startsWith("https://", ignoreCase = true)) rest = rest.substring(8)
    rest = rest.removeSuffix("/")
    if (rest.any { it in "?#@\\:%" || it.isWhitespace() }) return null
    val host = webHost(rest.substringBefore('/')) ?: return null
    val path = rest.substringAfter('/', "")
    return if (webPathValid(path)) host to path else null
}

/** [text] as a canonical WEB proxy host: lower case ascii labels of letters, digits and inner hyphens, not an ip address in any spelling */
internal fun webHost(text: String): String? {
    if (text.isEmpty()) return null
    val ascii = try {
        IDN.toASCII(text).lowercase()
    } catch (_: IllegalArgumentException) {
        return null
    }
    if (ascii.length > 253) return null
    val labels = ascii.split('.')
    if (labels.size < 2) return null
    for (label in labels) {
        if (label.isEmpty() || label.length > 63 || label.first() == '-' || label.last() == '-') return null
        if (!label.all { it in 'a'..'z' || it in '0'..'9' || it == '-' }) return null
    }
    // a host whose last label is a number (`127.1`, `0x7f.1`) is an ip address to a url parser
    val last = labels.last()
    if (last.all { it in '0'..'9' } || (last.startsWith("0x") && last.drop(2).all { it in '0'..'9' || it in 'a'..'f' })) return null
    return ascii
}

/** whether [path] is a WEB proxy base path: empty, or `/`-separated segments of `[A-Za-z0-9][A-Za-z0-9_-]*`, 128 characters at most */
internal fun webPathValid(path: String): Boolean {
    if (path.isEmpty()) return true
    if (path.length > 128) return false
    return path.split('/').all { segment ->
        segment.isNotEmpty() && segment.first().isAsciiLetterOrDigit() && segment.all { it.isAsciiLetterOrDigit() || it == '_' || it == '-' }
    }
}

private fun Char.isAsciiLetterOrDigit(): Boolean = this in 'a'..'z' || this in 'A'..'Z' || this in '0'..'9'

/** [text] (hex or base64url) as a WEB proxy secret in lower case hex: 16 bytes or `dd` and 16 bytes; `ee` and others are null */
internal fun webSecret(text: String): String? {
    val secret = MtProxySecret.parse(text) ?: return null
    if (secret.domain != null) return null
    val bytes = if (secret.padded) byteArrayOf(0xdd.toByte()) + secret.key else secret.key
    return bytes.joinToString("") { "%02x".format(it) }
}

/** the bytes of lower case [hex] */
internal fun hexBytes(hex: String): ByteArray = ByteArray(hex.length / 2) { hex.substring(2 * it, 2 * it + 2).toInt(16).toByte() }
