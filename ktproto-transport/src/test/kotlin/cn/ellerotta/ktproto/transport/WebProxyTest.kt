package cn.ellerotta.ktproto.transport

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.fail

/** the WEB proxy's address and secret rules and its bridge capability, with the protocol's vectors */
class WebProxyTest {
    private val plain = "000102030405060708090a0b0c0d0e0f"
    private val padded = "dd$plain"

    @Test
    fun theBridgeCapabilityMatchesTheProtocolsVectors() {
        // tproxy-server's BASE_PATH.md, "wire layout"
        val vectors = listOf(
            Triple("", plain, "MHLEY5PmW1GWqJkSrlmJpvJUiLhBH_QKy6yKg8a0JPk"),
            Triple("", padded, "IpJrt3e7sKtzPyoXy6w-Zj6GGEvsvclN66JzQEfPYLA"),
            Triple("dobry-cola-super-app", plain, "hHz99Xs93EN1j91G9gpNepXwGNNt5YdAFkEVk_LlqdQ"),
            Triple("dobry-cola-super-app", padded, "TGUkZaevsavLbHvlNWipnRoYxgzZ51ioWvbxgGT3wHo"),
        )
        for ((path, secret, capability) in vectors) {
            assertEquals(capability, WebProxyBridge.of(TransportProxy.Web("proxy.example.com", path, secret)).capability, "$path $secret")
        }
    }

    @Test
    fun theBridgeUrlPutsTheCapabilityUnderTheBasePathAndNeverTheSecret() {
        val root = WebProxyBridge.of(TransportProxy.Web("proxy.example.com", "", plain))
        assertEquals("https://proxy.example.com", root.origin)
        assertEquals("https://proxy.example.com/?bridge=MHLEY5PmW1GWqJkSrlmJpvJUiLhBH_QKy6yKg8a0JPk", root.url)
        val path = WebProxyBridge.of(TransportProxy.Web("proxy.example.com", "dobry-cola-super-app", plain))
        assertEquals("https://proxy.example.com/dobry-cola-super-app/?bridge=hHz99Xs93EN1j91G9gpNepXwGNNt5YdAFkEVk_LlqdQ", path.url)
        assertFalse(plain in path.url)
        assertEquals("WebProxyBridge(origin=https://proxy.example.com, path=dobry-cola-super-app, capability=<hidden>)", path.toString())
    }

    @Test
    fun addressesAreCanonicalizedHostLowerCasedPathKept() {
        val cases = listOf(
            "proxy.example.com" to ("proxy.example.com" to ""),
            "  Proxy.Example.COM/My-App  " to ("proxy.example.com" to "My-App"),
            "https://proxy.example.com/" to ("proxy.example.com" to ""),
            "HTTPS://proxy.example.com/a/b_c/" to ("proxy.example.com" to "a/b_c"),
            "пример.рф" to ("xn--e1afmkfd.xn--p1ai" to ""),
            "xn--e1afmkfd.xn--p1ai/x" to ("xn--e1afmkfd.xn--p1ai" to "x"),
            "a1.b-2.example" to ("a1.b-2.example" to ""),
        )
        for ((input, expected) in cases) assertEquals(expected, webAddress(input), input)
    }

    @Test
    fun addressesThatAreNoCanonicalDnsNameAndPathAreRefused() {
        val refused = listOf(
            "", "/", "localhost", "proxy", "proxy.example.com:443", "proxy.example.com:8443/x", "user@proxy.example.com",
            "http://proxy.example.com", "proxy.example.com?x=1", "proxy.example.com#f", "proxy.example.com/a?b",
            "127.0.0.1", "127.1", "0x7f.1", "1.2.3.0x10", "[::1]", "::1", "proxy..example.com", ".example.com", "example.com.",
            "-a.example.com", "a-.example.com", "a_b.example.com", "proxy.example.com//a", "proxy.example.com/a//b",
            "proxy.example.com/%41", "proxy.example.com/.", "proxy.example.com/..", "proxy.example.com/_a", "proxy.example.com/-a",
            "proxy.example.com/a.b", "proxy.example.com/путь", "proxy.example.com/" + "a".repeat(129), "a".repeat(64) + ".com",
            "proxy example.com", "proxy.example.com\\a",
        )
        val wrong = refused.mapNotNull { input -> webAddress(input)?.let { "$input: $it" } }
        if (wrong.isNotEmpty()) fail(wrong.joinToString("\n"))
        assertEquals("example.com" to "a".repeat(128), webAddress("example.com/" + "a".repeat(128)))
    }

    @Test
    fun plainAndPaddedSecretsAreTakenFakeTlsOnesRefused() {
        assertEquals(plain, webSecret(plain.uppercase()))
        assertEquals(padded, webSecret(padded))
        // base64url of the padded secret
        assertEquals(padded, webSecret("3QABAgMEBQYHCAkKCwwNDg8"))
        val domain = "example.com".toByteArray().joinToString("") { "%02x".format(it) }
        assertNull(webSecret("ee$plain$domain"))
        assertNull(webSecret("aa$plain"))
        assertNull(webSecret("0001"))
        assertNull(webSecret(""))
    }

    @Test
    fun aWebProxyIsCanonicalOnPort443AndHidesItsSecret() {
        val proxy = TransportProxy.Web.parse("https://Proxy.Example.com/App/", "DD000102030405060708090A0B0C0D0E0F")
        assertEquals(TransportProxy.Web("proxy.example.com", "App", padded), proxy)
        assertEquals(443, proxy?.port)
        assertEquals("proxy.example.com/App", proxy?.address)
        assertEquals("Web(host=proxy.example.com, path=App, secret=<hidden>)", proxy.toString())
        assertNull(TransportProxy.Web.parse("proxy.example.com", "ee${plain}6578616d706c652e636f6d"))
        assertNull(TransportProxy.Web.parse("10.0.0.1", plain))
        assertFailsWith<IllegalArgumentException> { TransportProxy.Web("Proxy.example.com", "", plain) }
        assertFailsWith<IllegalArgumentException> { TransportProxy.Web("proxy.example.com", "/a", plain) }
        assertFailsWith<IllegalArgumentException> { TransportProxy.Web("proxy.example.com", "", plain.uppercase()) }
    }
}
