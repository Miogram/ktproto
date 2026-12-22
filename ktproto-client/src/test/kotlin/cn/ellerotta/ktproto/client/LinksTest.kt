package cn.ellerotta.ktproto.client

import cn.ellerotta.ktproto.client.TelegramLink.ChatRef
import cn.ellerotta.ktproto.transport.TransportProxy
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.fail

class LinksTest {
    private val public = ChatRef.Public("durov")

    private val valid: List<Pair<String, TelegramLink>> = listOf(
        // public usernames, every host and scheme
        "t.me/durov" to TelegramLink.Username("durov"),
        "http://t.me/durov" to TelegramLink.Username("durov"),
        "https://t.me/durov" to TelegramLink.Username("durov"),
        "https://telegram.me/durov" to TelegramLink.Username("durov"),
        "https://telegram.dog/durov" to TelegramLink.Username("durov"),
        "HTTPS://T.ME/durov/" to TelegramLink.Username("durov"),
        "https://www.t.me/durov" to TelegramLink.Username("durov"),
        "https://t.me/durov#ignored" to TelegramLink.Username("durov"),
        "https://durov.t.me" to TelegramLink.Username("durov"),
        "https://durov.t.me/12?single" to TelegramLink.Message(public, 12, single = true),
        "tg://resolve?domain=durov" to TelegramLink.Username("durov"),
        "tg:resolve?domain=durov" to TelegramLink.Username("durov"),
        "TG://RESOLVE?domain=durov" to TelegramLink.Username("durov"),
        "t.me/durov?text=hello+world%21&profile" to TelegramLink.Username("durov", text = "hello world!", profile = true),
        "tg://resolve?domain=durov&text=%D0%BF%D1%80%D0%B8%D0%B2%D0%B5%D1%82&profile" to
            TelegramLink.Username("durov", text = "привет", profile = true),
        "t.me/durov?direct" to TelegramLink.Monoforum("durov"),
        "tg://resolve?domain=durov&direct" to TelegramLink.Monoforum("durov"),
        // bots
        "t.me/somebot?start=ref_123-x" to TelegramLink.Username("somebot", start = "ref_123-x"),
        "tg://resolve?domain=somebot&start=abc" to TelegramLink.Username("somebot", start = "abc"),
        "t.me/somebot?start=" + "a".repeat(65) to TelegramLink.Username("somebot"),
        "t.me/somebot?start=no%20spaces" to TelegramLink.Username("somebot"),
        "t.me/somebot?startgroup=p1&admin=change_info+post_messages" to
            TelegramLink.Username("somebot", startGroup = "p1", admin = setOf("change_info", "post_messages")),
        "tg://resolve?domain=somebot&startgroup" to TelegramLink.Username("somebot", startGroup = ""),
        "t.me/somebot?startchannel&admin=post_messages" to
            TelegramLink.Username("somebot", startChannel = true, admin = setOf("post_messages")),
        "tg://resolve?domain=somebot&startchannel" to TelegramLink.Username("somebot"),
        "t.me/somebot?game=snake" to TelegramLink.BotGame("somebot", "snake"),
        "tg://resolve?domain=somebot&game=snake" to TelegramLink.BotGame("somebot", "snake"),
        "t.me/somebot?ref=_tgr_abc" to TelegramLink.Referral("somebot", "_tgr_abc"),
        "tg://resolve?domain=somebot&ref=_tgr_abc" to TelegramLink.Referral("somebot", "_tgr_abc"),
        "t.me/somebot?startapp" to TelegramLink.MainWebApp("somebot"),
        "t.me/somebot?startapp=p&mode=compact" to TelegramLink.MainWebApp("somebot", "p", "compact"),
        "tg://resolve?domain=somebot&startapp=p&mode=fullscreen" to TelegramLink.MainWebApp("somebot", "p", "fullscreen"),
        "t.me/somebot/game?startapp=level1&mode=compact" to TelegramLink.WebApp("somebot", "game", "level1", "compact"),
        "t.me/somebot/game" to TelegramLink.WebApp("somebot", "game"),
        "tg://resolve?domain=somebot&appname=game&startapp=level1" to TelegramLink.WebApp("somebot", "game", "level1"),
        "t.me/somebot?startattach" to TelegramLink.AttachMenu("somebot"),
        "t.me/somebot?startattach=s&choose=users+bots+teapots" to
            TelegramLink.AttachMenu("somebot", "s", setOf("users", "bots")),
        "tg://resolve?domain=somebot&startattach&choose=groups+channels" to
            TelegramLink.AttachMenu("somebot", choose = setOf("groups", "channels")),
        "t.me/durov?attach=somebot&startattach=s" to TelegramLink.AttachMenu("somebot", "s", chatUsername = "durov"),
        "tg://resolve?domain=durov&attach=somebot" to TelegramLink.AttachMenu("somebot", chatUsername = "durov"),
        "t.me/+15551234567?attach=somebot" to TelegramLink.AttachMenu("somebot", chatPhone = "15551234567"),
        "tg://resolve?phone=15551234567&attach=somebot&startattach=x" to
            TelegramLink.AttachMenu("somebot", "x", chatPhone = "15551234567"),
        // phone numbers and invites
        "t.me/+15551234567" to TelegramLink.PhoneNumber("15551234567"),
        "t.me/+15551234567?text=hi&profile" to TelegramLink.PhoneNumber("15551234567", "hi", true),
        "tg://resolve?phone=15551234567" to TelegramLink.PhoneNumber("15551234567"),
        "tg://resolve?phone=%2B1%20555%201234567" to TelegramLink.PhoneNumber("15551234567"),
        "t.me/+AbCdEf_12-3" to TelegramLink.ChatInvite("AbCdEf_12-3"),
        "https://t.me/joinchat/AbCdEf_123" to TelegramLink.ChatInvite("AbCdEf_123"),
        "tg://join?invite=AbCdEf_123" to TelegramLink.ChatInvite("AbCdEf_123"),
        "t.me/contact/tok3n" to TelegramLink.ContactToken("tok3n"),
        "tg://contact?token=tok3n" to TelegramLink.ContactToken("tok3n"),
        "t.me/addlist/f0ld3r" to TelegramLink.ChatFolder("f0ld3r"),
        "tg://addlist?slug=f0ld3r" to TelegramLink.ChatFolder("f0ld3r"),
        // messages
        "t.me/durov/42" to TelegramLink.Message(public, 42),
        "t.me/durov/42?single&thread=7&comment=9&t=1h2m3s&task=2&option=MQ" to
            TelegramLink.Message(public, 42, thread = 7, comment = 9, single = true, mediaTimestamp = 3723, task = 2, option = "1"),
        "t.me/durov/7/42?t=10:23" to TelegramLink.Message(public, 42, thread = 7, mediaTimestamp = 623),
        "t.me/durov/42?t=95" to TelegramLink.Message(public, 42, mediaTimestamp = 95),
        "t.me/durov/42?t=5m" to TelegramLink.Message(public, 42),
        "t.me/durov/42?t=2m5s" to TelegramLink.Message(public, 42, mediaTimestamp = 125),
        "t.me/durov/42?option=%21%21" to TelegramLink.Message(public, 42),
        "t.me/durov/42?option=_w" to TelegramLink.Message(public, 42),
        "https://t.me/c/1234567890/42" to TelegramLink.Message(ChatRef.Private(1234567890), 42),
        "https://t.me/c/1234567890/7/42?single" to TelegramLink.Message(ChatRef.Private(1234567890), 42, thread = 7, single = true),
        "t.me/c/1234567890/42?thread=7" to TelegramLink.Message(ChatRef.Private(1234567890), 42, thread = 7),
        "tg://resolve?domain=durov&post=42&thread=7&comment=9" to TelegramLink.Message(public, 42, thread = 7, comment = 9),
        "tg://privatepost?channel=1234567890&post=42&single" to
            TelegramLink.Message(ChatRef.Private(1234567890), 42, single = true),
        // chats by their ids, as telegram android takes them
        "tg://openmessage?user_id=1234567&message_id=42" to TelegramLink.OpenChat(1234567, user = true, messageId = 42),
        "tg:openmessage?chat_id=1234567890" to TelegramLink.OpenChat(1234567890, user = false),
        "tg://openmessage?chat_id=1234567890&message_id=x&account_user_id=7654321" to
            TelegramLink.OpenChat(1234567890, user = false, account = 7654321),
        // share
        "t.me/share?url=https%3A%2F%2Fexample.com%2F%3Fa%3D1&text=look+here" to
            TelegramLink.Share("https://example.com/?a=1", "look here"),
        "t.me/share/url?url=example.com" to TelegramLink.Share("example.com"),
        "t.me/share/url/?url=example.com&text=t" to TelegramLink.Share("example.com", "t"),
        "t.me/msg/url?url=example.com" to TelegramLink.Share("example.com"),
        "tg://msg_url?url=example.com&text=t" to TelegramLink.Share("example.com", "t"),
        // business, calls, video chats
        "t.me/m/bizSlug" to TelegramLink.BusinessChat("bizSlug"),
        "tg://message?slug=bizSlug" to TelegramLink.BusinessChat("bizSlug"),
        "t.me/durov?videochat" to TelegramLink.VideoChat("durov"),
        "t.me/durov?voicechat=h4sh" to TelegramLink.VideoChat("durov", "h4sh"),
        "tg://resolve?domain=durov&livestream=h4sh" to TelegramLink.VideoChat("durov", "h4sh", livestream = true),
        "t.me/call/c0nf" to TelegramLink.Conference("c0nf"),
        "tg://call?slug=c0nf" to TelegramLink.Conference("c0nf"),
        // stickers and emoji
        "https://t.me/addstickers/Animals" to TelegramLink.StickerSet("Animals"),
        "tg://addstickers?set=Animals" to TelegramLink.StickerSet("Animals"),
        "t.me/addemoji/Faces" to TelegramLink.EmojiSet("Faces"),
        "tg://addemoji?set=Faces" to TelegramLink.EmojiSet("Faces"),
        // stories, albums, collections
        "t.me/durov/s/5" to TelegramLink.Story("durov", 5),
        "t.me/durov/s/live" to TelegramLink.LiveStory("durov"),
        "tg://resolve?domain=durov&story=5" to TelegramLink.Story("durov", 5),
        "tg://resolve?domain=durov&story=live" to TelegramLink.LiveStory("durov"),
        "t.me/durov?album=3" to TelegramLink.StoryAlbum("durov", 3),
        "t.me/durov/a/3" to TelegramLink.StoryAlbum("durov", 3),
        "tg://resolve?domain=durov&album=3" to TelegramLink.StoryAlbum("durov", 3),
        "t.me/durov?collection=4" to TelegramLink.GiftCollection("durov", 4),
        "t.me/durov/c/4" to TelegramLink.GiftCollection("durov", 4),
        "tg://resolve?domain=durov&collection=4" to TelegramLink.GiftCollection("durov", 4),
        "tg://post" to TelegramLink.PostStory(),
        "tg://post/video" to TelegramLink.PostStory("video"),
        // managed bots
        "t.me/newbot/managerbot/mynewbot?name=My+Bot" to TelegramLink.NewBot("managerbot", "mynewbot", "My Bot"),
        "t.me/newbot/managerbot" to TelegramLink.NewBot("managerbot"),
        "tg://newbot?manager=managerbot&username=mynewbot&name=My%20Bot" to TelegramLink.NewBot("managerbot", "mynewbot", "My Bot"),
        // boosts
        "t.me/boost/durov" to TelegramLink.Boost(public),
        "t.me/durov?boost" to TelegramLink.Boost(public),
        "t.me/boost?c=1234567890" to TelegramLink.Boost(ChatRef.Private(1234567890)),
        "t.me/c/1234567890?boost" to TelegramLink.Boost(ChatRef.Private(1234567890)),
        "tg://boost?domain=durov" to TelegramLink.Boost(public),
        "tg://boost?channel=1234567890" to TelegramLink.Boost(ChatRef.Private(1234567890)),
        // oauth
        "https://t.me/oauth?startapp=t0k" to TelegramLink.OAuth("t0k", "https://t.me/oauth?startapp=t0k"),
        "tg://oauth?token=t0k" to TelegramLink.OAuth("t0k", "tg://oauth?token=t0k"),
        "tg://resolve?domain=oauth&startapp=t0k" to TelegramLink.OAuth("t0k", "tg://resolve?domain=oauth&startapp=t0k"),
        // proxies
        "t.me/proxy?server=proxy.example.com&port=443&secret=ee0123" to TelegramLink.MtProxy("proxy.example.com", 443, "ee0123"),
        "tg://proxy?server=1.2.3.4&port=8888&secret=dd00" to TelegramLink.MtProxy("1.2.3.4", 8888, "dd00"),
        "t.me/socks?server=1.2.3.4&port=1080&user=u&pass=p" to TelegramLink.SocksProxy("1.2.3.4", 1080, "u", "p"),
        "tg://socks?server=1.2.3.4&port=1080" to TelegramLink.SocksProxy("1.2.3.4", 1080),
        "https://t.me/webproxy?server=Proxy.Example.COM&secret=dd000102030405060708090A0B0C0D0E0F" to
            TelegramLink.WebProxy(TransportProxy.Web("proxy.example.com", "", "dd000102030405060708090a0b0c0d0e0f")),
        "tg://webproxy?host=proxy.example.com&secret=000102030405060708090a0b0c0d0e0f" to
            TelegramLink.WebProxy(TransportProxy.Web("proxy.example.com", "", "000102030405060708090a0b0c0d0e0f")),
        // the base path link of the protocol's own example, its secret marked with 0x70
        "tg://webproxy?server=example.com%2Fphcf2vfe7zgbrslg&secret=cIVhlEBk_HMMv6RHNWLY7Fk" to
            TelegramLink.WebProxy(TransportProxy.Web("example.com", "phcf2vfe7zgbrslg", "8561944064fc730cbfa4473562d8ec59")),
        // themes, styles, wallpapers
        "t.me/addtheme/Night" to TelegramLink.Theme("Night"),
        "tg://addtheme?slug=Night" to TelegramLink.Theme("Night"),
        "t.me/addstyle/calm" to TelegramLink.AiComposeTone("calm"),
        "tg://addstyle?slug=calm" to TelegramLink.AiComposeTone("calm"),
        "t.me/bg/wAllp4per?mode=blur+motion" to TelegramLink.Wallpaper("wAllp4per", blur = true, motion = true),
        "tg://bg?slug=wAllp4per&mode=motion" to TelegramLink.Wallpaper("wAllp4per", motion = true),
        "t.me/bg/ff00aa" to TelegramLink.Wallpaper(colors = listOf("ff00aa")),
        "tg://bg?color=ff00aa" to TelegramLink.Wallpaper(colors = listOf("ff00aa")),
        "t.me/bg/ff00aa-00ff00?rotation=45" to TelegramLink.Wallpaper(colors = listOf("ff00aa", "00ff00"), rotation = 45),
        "tg://bg?gradient=ff00aa-00ff00&rotation=30" to TelegramLink.Wallpaper(colors = listOf("ff00aa", "00ff00")),
        "t.me/bg/ff00aa~00ff00~0000ff" to TelegramLink.Wallpaper(colors = listOf("ff00aa", "00ff00", "0000ff")),
        "tg://bg?gradient=ff00aa~00ff00~0000ff~ffffff" to
            TelegramLink.Wallpaper(colors = listOf("ff00aa", "00ff00", "0000ff", "ffffff")),
        "t.me/bg/patt3rn?intensity=-40&bg_color=ff00aa&mode=motion" to
            TelegramLink.Wallpaper("patt3rn", listOf("ff00aa"), intensity = -40, motion = true),
        "tg://bg?slug=patt3rn&intensity=50&bg_color=ff00aa-00ff00&rotation=90" to
            TelegramLink.Wallpaper("patt3rn", listOf("ff00aa", "00ff00"), rotation = 90, intensity = 50),
        "t.me/bg/patt3rn?intensity=50&bg_color=ff00aa~00ff00~0000ff" to
            TelegramLink.Wallpaper("patt3rn", listOf("ff00aa", "00ff00", "0000ff"), intensity = 50),
        // settings and app screens
        "tg://settings" to TelegramLink.Settings(),
        "tg:settings" to TelegramLink.Settings(),
        "tg://settings/appearance/themes" to TelegramLink.Settings("appearance/themes"),
        "tg://stars" to TelegramLink.Settings("stars"),
        "tg://ton" to TelegramLink.Settings("ton"),
        "tg://contacts" to TelegramLink.Contacts(),
        "tg://contacts/search" to TelegramLink.Contacts("search"),
        "tg://new" to TelegramLink.NewChat(),
        "tg://new/channel" to TelegramLink.NewChat("channel"),
        "tg://chats/emoji-status" to TelegramLink.ChatList("emoji-status"),
        // login, payments, misc
        "https://t.me/login/12345" to TelegramLink.LoginCode("12345"),
        "tg://login?code=12345" to TelegramLink.LoginCode("12345"),
        "tg://login?token=AQIDBA_-" to TelegramLink.QrLogin("AQIDBA_-"),
        "t.me/invoice/inv01ce" to TelegramLink.Invoice("inv01ce"),
        "t.me/\$inv01ce" to TelegramLink.Invoice("inv01ce"),
        "tg://invoice?slug=inv01ce" to TelegramLink.Invoice("inv01ce"),
        "t.me/setlanguage/de-raw" to TelegramLink.LanguagePack("de-raw"),
        "tg://setlanguage?lang=de-raw" to TelegramLink.LanguagePack("de-raw"),
        "tg://passport?bot_id=1&scope=s" to TelegramLink.Passport(mapOf("bot_id" to "1", "scope" to "s")),
        "tg://resolve?domain=telegrampassport&bot_id=1" to TelegramLink.Passport(mapOf("bot_id" to "1")),
        "t.me/confirmphone?phone=15551234567&hash=h4sh" to TelegramLink.ConfirmPhone("15551234567", "h4sh"),
        "tg://confirmphone?phone=15551234567&hash=h4sh" to TelegramLink.ConfirmPhone("15551234567", "h4sh"),
        "tg://premium_multigift?ref=r" to TelegramLink.PremiumMultigift("r"),
        "tg://premium_offer" to TelegramLink.PremiumOffer(),
        "tg://giftcode?slug=g1ft" to TelegramLink.GiftCode("g1ft"),
        "t.me/giftcode/g1ft" to TelegramLink.GiftCode("g1ft"),
        "tg://stars_topup?balance=0&purpose=subs" to TelegramLink.StarsTopup(1, "subs"),
        "tg://stars_topup?balance=99999999999999" to TelegramLink.StarsTopup(1_000_000_000_000),
        "t.me/nft/Gift-123" to TelegramLink.CollectibleGift("Gift-123"),
        "tg://nft?slug=Gift-123" to TelegramLink.CollectibleGift("Gift-123"),
        "t.me/auction/auc" to TelegramLink.GiftAuction("auc"),
        "tg://stargift_auction?slug=auc" to TelegramLink.GiftAuction("auc"),
    )

    private val invalid: List<String> = listOf(
        "",
        "   ",
        "durov",
        "https://example.com/durov",
        "https://t.me.example.com/durov",
        "https://xt.me/durov",
        "https://t.me:8443/durov",
        "ftp://t.me/durov",
        "https://t.me",
        "https://t.me/",
        "t.me/abc",
        "t.me/1durov",
        "t.me/du-rov",
        "t.me/durov/a/b/c",
        "t.me/durov/0",
        "t.me/durov/-1",
        "t.me/durov/99999999999",
        "t.me/durov/42?task=0",
        "t.me/durov/42?task=x",
        "t.me/durov/s/x",
        "t.me/durov?album=x",
        "t.me/durov?game=",
        "t.me/+",
        "t.me/bg/",
        "t.me/+inv/extra",
        "t.me/durov/-x",
        "t.me/+in%20v",
        "t.me/durov/42?option=%FF",
        "t.me/joinchat",
        "t.me/joinchat/",
        "t.me/addstickers",
        "t.me/addstickers/a/b",
        "t.me/c/abc/42",
        "t.me/c/123",
        "t.me/c/123/x",
        "t.me/c/123/1/2/3",
        "t.me/share",
        "t.me/share?text=only",
        "t.me/share/other?url=x",
        "t.me/proxy?server=s&port=0&secret=x",
        "t.me/proxy?server=s&port=443",
        "tg://proxy?port=443&secret=x",
        "t.me/socks?server=s&port=70000",
        "t.me/webproxy?server=proxy.example.com",
        "t.me/webproxy?secret=000102030405060708090a0b0c0d0e0f",
        "t.me/webproxy/x?server=proxy.example.com&secret=000102030405060708090a0b0c0d0e0f",
        // a base path with an unmarked secret, a fake tls secret, an ip address, a port, a single label
        "tg://webproxy?server=example.com%2Fapp&secret=000102030405060708090a0b0c0d0e0f",
        "t.me/webproxy?server=proxy.example.com&secret=ee000102030405060708090a0b0c0d0e0f6578616d706c652e636f6d",
        "t.me/webproxy?server=127.0.0.1&secret=000102030405060708090a0b0c0d0e0f",
        "t.me/webproxy?server=proxy.example.com:443&secret=000102030405060708090a0b0c0d0e0f",
        "t.me/webproxy?server=localhost&secret=000102030405060708090a0b0c0d0e0f",
        "t.me/bg/a/b",
        "t.me/bg/patt3rn?bg_color=zzzzzz",
        "t.me/bg/patt3rn?intensity=101",
        "tg://bg?gradient=ff00aa",
        "tg://bg",
        "https://a.t.me",
        "https://www.t.me",
        "https://addstickers.t.me/x",
        "https://proxy.t.me",
        "https://a.b.t.me",
        "t.me/durov?text=%E0%A4",
        "t.me/durov?text=%zz",
        "t.me/dur%ov",
        "t.me/\$",
        "t.me/newbot",
        "t.me/newbot/managerbot/x-y",
        "tg://newbot?username=mynewbot",
        "tg:",
        "tg://",
        "tg://resolve",
        "tg://resolve?domain=a",
        "tg://resolve?phone=12a",
        "tg://resolve/extra?domain=durov",
        "tg://privatepost?channel=x&post=1",
        "tg://privatepost?channel=1",
        "tg://openmessage",
        "tg://openmessage?chat_id=x",
        "tg://openmessage?user_id=0&chat_id=1",
        "tg://join",
        "tg://join?invite=",
        "tg://addstickers?set=",
        "tg://msg_url?text=only",
        "tg://login",
        "tg://new/secret",
        "tg://chats",
        "tg://post/a/b",
        "tg://oauth?token=",
        "tg://stars_topup?balance=x",
        "tg://user?id=1",
        "tg://emoji?id=1",
        "tg://time?unix=1",
        "tg://need_update_for_some_feature?test=a",
        "tg:some_unsupported_feature?test=b",
        "tonsite://somesite.ton/path",
    )

    @Test
    fun parsesEveryLinkForm() {
        val wrong = valid.mapNotNull { (url, expected) ->
            val actual = parseTelegramLink(url)
            if (actual == expected) null else "$url: expected $expected, got $actual"
        }
        if (wrong.isNotEmpty()) fail(wrong.joinToString("\n"))
    }

    @Test
    fun rejectsUnknownAndMalformedLinks() {
        val wrong = invalid.mapNotNull { url -> parseTelegramLink(url)?.let { "$url: got $it" } }
        if (wrong.isNotEmpty()) fail(wrong.joinToString("\n"))
    }

    @Test
    fun keepsTheFirstOfRepeatedParameters() {
        assertEquals(TelegramLink.Username("somebot", start = "one"), parseTelegramLink("t.me/somebot?start=one&start=two"))
    }

    @Test
    fun webProxyLinksCarryTheAddressInOneParameterAndMarkTheSecretOfABasePath() {
        val root = TransportProxy.Web("proxy.example.com", "", "dd000102030405060708090a0b0c0d0e0f")
        assertEquals("https://t.me/webproxy?server=proxy.example.com&secret=dd000102030405060708090a0b0c0d0e0f", webProxyLink(root))
        assertEquals("tg://webproxy?server=proxy.example.com&secret=dd000102030405060708090a0b0c0d0e0f", webProxyLink(root, direct = true))
        val path = TransportProxy.Web("example.com", "phcf2vfe7zgbrslg", "8561944064fc730cbfa4473562d8ec59")
        assertEquals("https://t.me/webproxy?server=example.com%2Fphcf2vfe7zgbrslg&secret=cIVhlEBk_HMMv6RHNWLY7Fk", webProxyLink(path))
        for (proxy in listOf(root, path, path.copy(secret = "dd8561944064fc730cbfa4473562d8ec59"))) {
            assertEquals(TelegramLink.WebProxy(proxy), parseTelegramLink(webProxyLink(proxy)))
            assertEquals(TelegramLink.WebProxy(proxy), parseTelegramLink(webProxyLink(proxy, direct = true)))
        }
        assertEquals("WebProxy(proxy=Web(host=example.com, path=phcf2vfe7zgbrslg, secret=<hidden>))", TelegramLink.WebProxy(path).toString())
    }

    @Test
    fun neverThrowsOnGarbage() {
        val alphabet = "tg:/.me?&=%+#\$_-~ab09@ \u00ff\ud83d"
        val random = Random(7)
        val prefixes = listOf("", "tg://", "tg:", "https://t.me/", "t.me/", "https://x.t.me/", "tg://resolve?", "t.me/c/")
        repeat(20_000) {
            val tail = String(CharArray(random.nextInt(0, 40)) { alphabet[random.nextInt(alphabet.length)] })
            parseTelegramLink(prefixes[random.nextInt(prefixes.size)] + tail)
        }
    }
}
