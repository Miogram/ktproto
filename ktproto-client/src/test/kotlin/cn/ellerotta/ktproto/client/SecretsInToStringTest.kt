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
            TelegramLink.Invoice("1nv01ce") to "Invoice(slug=<hidden>)",
            TelegramLink.Passport(mapOf("bot_id" to "1", "nonce" to "n0nce", "callback_url" to "https://a.b/cb")) to
                "Passport(parameters={bot_id=<hidden>, nonce=<hidden>, callback_url=<hidden>})",
        )
        for ((link, text) in links) assertEquals(text, link.toString())
        // equality is still the data class's
        assertEquals(TelegramLink.LoginCode("12345"), TelegramLink.LoginCode("12345"))
        assertFalse(TelegramLink.LoginCode("12345") == TelegramLink.LoginCode("54321"))
    }

    @Test
    fun startParametersChannelAccessHashesAndPushTextsAreHidden() {
        val links = listOf(
            TelegramLink.Username("bot", start = "ref_s3cret", startGroup = "") to
                "Username(username=bot, text=null, profile=false, start=<hidden>, startGroup=<hidden>, startChannel=false, admin=[])",
            TelegramLink.Username("durov") to
                "Username(username=durov, text=null, profile=false, start=null, startGroup=null, startChannel=false, admin=[])",
            TelegramLink.MainWebApp("bot", "s3cret", "compact") to "MainWebApp(bot=bot, startParameter=<hidden>, mode=compact)",
            TelegramLink.WebApp("bot", "app", "s3cret") to "WebApp(bot=bot, appName=app, startParameter=<hidden>, mode=null)",
            TelegramLink.AttachMenu("bot", "s3cret", setOf("users")) to
                "AttachMenu(bot=bot, startParameter=<hidden>, choose=[users], chatUsername=null, chatPhone=null)",
        )
        for ((link, text) in links) assertEquals(text, link.toString())

        val state = UpdateState(pts = 1, qts = 2, date = 3, seq = 4, channels = mapOf(10L to ChannelUpdateState(5, -8_765_432_109_876L)))
        assertEquals("UpdateState(pts=1, qts=2, date=3, seq=4, channels={10=ChannelUpdateState(pts=5, accessHash=<hidden>)})", state.toString())
        assertEquals("ChannelUpdateState(pts=5, accessHash=null)", ChannelUpdateState(5, null).toString())

        val push = PushNotification(
            locKey = "MESSAGE_TEXT", locArgs = listOf("Ann Lee", "meet at 8"), userId = 1, fromId = 2, chatId = null, channelId = null,
            msgId = 3, messages = emptyList(), maxId = null, chatFromId = null, topMsgId = null, mention = false, silent = true,
            badge = 4, sound = "default", message = "Ann Lee: meet at 8",
            custom = mapOf("from_id" to "2"), raw = mapOf("loc_args" to listOf("Ann Lee", "meet at 8")),
        ).toString()
        assertContains(push, "locKey=MESSAGE_TEXT, locArgs=<2 hidden>, userId=1, fromId=2")
        assertContains(push, "message=<hidden>, custom=<hidden>, raw=<hidden>")
        for (secret in listOf("Ann", "meet")) assertFalse(secret in push, push)
    }
}
