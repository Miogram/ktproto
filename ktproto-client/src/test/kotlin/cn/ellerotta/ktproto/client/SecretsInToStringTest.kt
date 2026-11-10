package cn.ellerotta.ktproto.client

import cn.ellerotta.ktproto.transport.TransportOptions
import cn.ellerotta.ktproto.transport.TransportProxy
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/** the api hash, proxy keys and passwords and the bearer secrets of links never reach `toString`, and so no log or crash report */
class SecretsInToStringTest {
    @Test
    fun theApiHashAndTheProxysSecretsAreHidden() {
        val mtproxy = TransportProxy.MtProxy("proxy.example.com", 443, "ee00112233445566778899aabbccddeeff6578616d706c652e636f6d")
        assertEquals("MtProxy(host=proxy.example.com, port=443, secret=<hidden>)", mtproxy.toString())
        val socks = TransportProxy.Socks5("1.2.3.4", 1080, "user", "hunter2")
        assertEquals("Socks5(host=1.2.3.4, port=1080, username=user, password=<hidden>)", socks.toString())
        assertEquals("Socks5(host=1.2.3.4, port=1080, username=null, password=null)", TransportProxy.Socks5("1.2.3.4", 1080).toString())

        val config = ClientConfig(apiId = 12345, apiHash = "0123456789abcdef0123456789abcdef", transport = TransportOptions(proxy = mtproxy)).toString()
        assertContains(config, "apiId=12345, apiHash=<hidden>")
        assertContains(config, "secret=<hidden>")
        for (secret in listOf("0123456789abcdef", "ee0011", "hunter2")) assertFalse(secret in config, config)
    }

    @Test
    fun theBearerSecretsOfLinksAreHidden() {
        val links = listOf(
            TelegramLink.LoginCode("12345") to "LoginCode(code=<hidden>)",
            TelegramLink.QrLogin("AQIDBA_-") to "QrLogin(token=<hidden>)",
            TelegramLink.ContactToken("tok3n") to "ContactToken(token=<hidden>)",
            TelegramLink.ChatInvite("AbCdEf") to "ChatInvite(hash=<hidden>)",
            TelegramLink.ChatFolder("f0lder") to "ChatFolder(slug=<hidden>)",
            TelegramLink.Conference("c0nf") to "Conference(slug=<hidden>)",
            TelegramLink.GiftCode("g1ft") to "GiftCode(slug=<hidden>)",
            TelegramLink.VideoChat("durov", inviteHash = "v1deo") to "VideoChat(username=durov, inviteHash=<hidden>, livestream=false)",
            TelegramLink.VideoChat("durov") to "VideoChat(username=durov, inviteHash=null, livestream=false)",
            TelegramLink.OAuth("0auth", "tg://oauth?token=0auth") to "OAuth(token=<hidden>, link=<hidden>)",
            TelegramLink.MtProxy("1.2.3.4", 443, "dd00ff") to "MtProxy(server=1.2.3.4, port=443, secret=<hidden>)",
            TelegramLink.SocksProxy("1.2.3.4", 1080, "u", "hunter2") to "SocksProxy(server=1.2.3.4, port=1080, user=u, password=<hidden>)",
            TelegramLink.ConfirmPhone("79991234567", "c0nfirm") to "ConfirmPhone(phone=79991234567, hash=<hidden>)",
        )
        for ((link, text) in links) assertEquals(text, link.toString())
        // equality is still the data class's
        assertEquals(TelegramLink.LoginCode("12345"), TelegramLink.LoginCode("12345"))
        assertFalse(TelegramLink.LoginCode("12345") == TelegramLink.LoginCode("54321"))
    }
}
