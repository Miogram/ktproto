package cn.ellerotta.ktproto.client

import cn.ellerotta.ktproto.transport.TransportProxy
import java.net.URLEncoder
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.util.Base64

/**
 * a telegram deep link (`tg:` uris, `t.me`, `telegram.me` and `telegram.dog` links), read by
 * [parseTelegramLink]. nothing here touches the network: usernames, hashes and slugs still have
 * to be resolved with the methods each link type names. `toString` hides the bearer secrets (invite
 * hashes and slugs, tokens, login codes, gift codes, invoice slugs, proxy secrets and passwords), the
 * start parameters of bots and mini apps and the values of passport requests, so a link in a log does
 * not carry them
 *
 * see https://core.telegram.org/api/links
 */
public sealed interface TelegramLink {
    /** the chat of a message or boost link: a public username or a private channel id */
    public sealed interface ChatRef {
        /** a public username, resolved with `contacts.resolveUsername` */
        public data class Public(val username: String) : ChatRef

        /** a channel or supergroup id in mtproto format, from `t.me/c/` and `tg://privatepost` links */
        public data class Private(val channelId: Long) : ChatRef
    }

    /**
     * a public username, with the bot parameters: [start] for `messages.startBot`, [startGroup]
     * (empty when the flag has no parameter) and [startChannel] to add the bot with the [admin]
     * rights; [text] is the draft as given (the client prepends a space to a leading `@` and trims it)
     *
     * see https://core.telegram.org/api/links#public-username-links
     */
    public data class Username(
        val username: String,
        val text: String? = null,
        val profile: Boolean = false,
        val start: String? = null,
        val startGroup: String? = null,
        val startChannel: Boolean = false,
        val admin: Set<String> = emptySet(),
    ) : TelegramLink {
        override fun toString(): String =
            "Username(username=$username, text=$text, profile=$profile, start=${hidden(start)}, startGroup=${hidden(startGroup)}, " +
                "startChannel=$startChannel, admin=$admin)"
    }

    /** the direct messages of a channel, see https://core.telegram.org/api/links#monoforum-links */
    public data class Monoforum(val username: String) : TelegramLink

    /** a phone number for `contacts.resolvePhone`, digits only, see https://core.telegram.org/api/links#phone-number-links */
    public data class PhoneNumber(val phone: String, val text: String? = null, val profile: Boolean = false) : TelegramLink

    /** a temporary profile token for `contacts.importContactToken`, see https://core.telegram.org/api/links#temporary-profile-links */
    public data class ContactToken(val token: String) : TelegramLink {
        override fun toString(): String = "ContactToken(token=<hidden>)"
    }

    /** an invite hash for `messages.checkChatInvite`, see https://core.telegram.org/api/links#chat-invite-links */
    public data class ChatInvite(val hash: String) : TelegramLink {
        override fun toString(): String = "ChatInvite(hash=<hidden>)"
    }

    /** a shared folder slug, see https://core.telegram.org/api/links#chat-folder-links */
    public data class ChatFolder(val slug: String) : TelegramLink {
        override fun toString(): String = "ChatFolder(slug=<hidden>)"
    }

    /**
     * a message: [thread] for threads and forum topics, [comment] for a comment under a channel
     * post, [mediaTimestamp] in seconds, [task] a checklist item, [option] a poll option
     *
     * see https://core.telegram.org/api/links#message-links
     */
    public data class Message(
        val chat: ChatRef,
        val id: Int,
        val thread: Int? = null,
        val comment: Int? = null,
        val single: Boolean = false,
        val mediaTimestamp: Int? = null,
        val task: Int? = null,
        val option: String? = null,
    ) : TelegramLink

    /**
     * a chat the user already has, by its bare id: a person's or bot's ([user]), else a group's or channel's; at message
     * [messageId] when the link names one, in the account of user [account] when it names one. `tg://openmessage`, which
     * telegram android takes (`LaunchActivity.handleIntent`) and the documentation does not mention
     */
    public data class OpenChat(val id: Long, val user: Boolean, val messageId: Int? = null, val account: Long? = null) : TelegramLink

    /** a url and text to put into a chosen chat's input, see https://core.telegram.org/api/links#share-links */
    public data class Share(val url: String, val text: String? = null) : TelegramLink

    /** a business chat slug for `account.resolveBusinessChatLink`, see https://core.telegram.org/api/links#business-chat-links */
    public data class BusinessChat(val slug: String) : TelegramLink

    /** a video chat or livestream, see https://core.telegram.org/api/links#video-chat-livestream-links */
    public data class VideoChat(val username: String, val inviteHash: String? = null, val livestream: Boolean = false) : TelegramLink {
        override fun toString(): String = "VideoChat(username=$username, inviteHash=${hidden(inviteHash)}, livestream=$livestream)"
    }

    /** a conference call slug, see https://core.telegram.org/api/links#conference-links */
    public data class Conference(val slug: String) : TelegramLink {
        override fun toString(): String = "Conference(slug=<hidden>)"
    }

    /** a sticker set short name, see https://core.telegram.org/api/links#stickerset-links */
    public data class StickerSet(val slug: String) : TelegramLink

    /** a custom emoji set short name, see https://core.telegram.org/api/links#custom-emoji-stickerset-links */
    public data class EmojiSet(val slug: String) : TelegramLink

    /** a story, see https://core.telegram.org/api/links#story-links */
    public data class Story(val username: String, val storyId: Int) : TelegramLink

    /** the ongoing live story of a peer, see https://core.telegram.org/api/links#live-story-links */
    public data class LiveStory(val username: String) : TelegramLink

    /** a story album, see https://core.telegram.org/api/links#story-album-links */
    public data class StoryAlbum(val username: String, val albumId: Int) : TelegramLink

    /** the story composer, see https://core.telegram.org/api/links#post-story-links */
    public data class PostStory(val contentType: String? = null) : TelegramLink

    /** a managed bot creation request, see https://core.telegram.org/api/links#managed-bot-creation-request-links */
    public data class NewBot(val manager: String, val username: String? = null, val name: String? = null) : TelegramLink

    /** a channel to boost, see https://core.telegram.org/api/links#boost-links */
    public data class Boost(val chat: ChatRef) : TelegramLink

    /** an oauth request; [link] is the whole link, passed verbatim to `messages.requestUrlAuth`, see https://core.telegram.org/api/links#oauth-links */
    public data class OAuth(val token: String, val link: String) : TelegramLink {
        override fun toString(): String = "OAuth(token=<hidden>, link=<hidden>)"
    }

    /** an mtproxy, see https://core.telegram.org/api/links#mtproxy-links */
    public data class MtProxy(val server: String, val port: Int, val secret: String) : TelegramLink {
        override fun toString(): String = "MtProxy(server=$server, port=$port, secret=<hidden>)"
    }

    /** a socks5 proxy, see https://core.telegram.org/api/links#socks5-proxy-links */
    public data class SocksProxy(val server: String, val port: Int, val user: String? = null, val password: String? = null) : TelegramLink {
        override fun toString(): String = "SocksProxy(server=$server, port=$port, user=$user, password=${hidden(password)})"
    }

    /**
     * a WEB proxy (`t.me/webproxy`, `tg://webproxy`): an mtproxy behind an https relay, its address and secret
     * checked already; [webProxyLink] makes one, see
     * tproxy-server's ANDROID.md, "proxy links"
     */
    public data class WebProxy(val proxy: TransportProxy.Web) : TelegramLink

    /** a theme, see https://core.telegram.org/api/links#theme-links */
    public data class Theme(val slug: String) : TelegramLink

    /** an ai compose tone, see https://core.telegram.org/api/links#ai-compose-tone-links */
    public data class AiComposeTone(val slug: String) : TelegramLink

    /**
     * a wallpaper: an image or pattern [slug], or a fill without one. [colors] are the fill
     * (one solid, two gradient, three or four free-form) or the pattern's `bg_color`, as hex rgb
     *
     * see https://core.telegram.org/api/links#wallpaper-links
     */
    public data class Wallpaper(
        val slug: String? = null,
        val colors: List<String> = emptyList(),
        val rotation: Int? = null,
        val intensity: Int? = null,
        val blur: Boolean = false,
        val motion: Boolean = false,
    ) : TelegramLink

    /** a game to share, see https://core.telegram.org/api/links#game-links */
    public data class BotGame(val bot: String, val shortName: String) : TelegramLink

    /** a settings page, [section] empty for the top level (`tg://stars` and `tg://ton` are `stars` and `ton`), see https://core.telegram.org/api/links#settings-links */
    public data class Settings(val section: String = "") : TelegramLink

    /** the contact list, see https://core.telegram.org/api/links#contacts-links */
    public data class Contacts(val section: String = "") : TelegramLink

    /** the chat creation flow: empty, `group` or `channel`, see https://core.telegram.org/api/links#new-chat-links */
    public data class NewChat(val kind: String = "") : TelegramLink

    /** an action on the chat list: `edit`, `search` or `emoji-status`, see https://core.telegram.org/api/links#chat-list-links */
    public data class ChatList(val action: String) : TelegramLink

    /** a login code sent by telegram, see https://core.telegram.org/api/links#login-code-link */
    public data class LoginCode(val code: String) : TelegramLink {
        override fun toString(): String = "LoginCode(code=<hidden>)"
    }

    /** a qr login token, base64url, see https://core.telegram.org/api/links#qr-code-login-links */
    public data class QrLogin(val token: String) : TelegramLink {
        override fun toString(): String = "QrLogin(token=<hidden>)"
    }

    /** an invoice slug, see https://core.telegram.org/api/links#invoice-links */
    public data class Invoice(val slug: String) : TelegramLink {
        override fun toString(): String = "Invoice(slug=<hidden>)"
    }

    /** a language pack, see https://core.telegram.org/api/links#language-pack-links */
    public data class LanguagePack(val slug: String) : TelegramLink

    /** a telegram passport request with its parameters, only their names in `toString`, see https://core.telegram.org/api/links#telegram-passport-links */
    public data class Passport(val parameters: Map<String, String>) : TelegramLink {
        override fun toString(): String = "Passport(parameters=${parameters.mapValues { "<hidden>" }})"
    }

    /** a phone ownership confirmation, see https://core.telegram.org/api/links#phone-confirmation-links */
    public data class ConfirmPhone(val phone: String, val hash: String) : TelegramLink {
        override fun toString(): String = "ConfirmPhone(phone=$phone, hash=<hidden>)"
    }

    /** the premium gifting screen, see https://core.telegram.org/api/links#premium-multigift-links */
    public data class PremiumMultigift(val referrer: String? = null) : TelegramLink

    /** the premium page, see https://core.telegram.org/api/links#premium-referrer-links */
    public data class PremiumOffer(val referrer: String? = null) : TelegramLink

    /** a premium gift code, see https://core.telegram.org/api/links#premium-giftcode-links */
    public data class GiftCode(val slug: String) : TelegramLink {
        override fun toString(): String = "GiftCode(slug=<hidden>)"
    }

    /** the main mini app of a bot, see https://core.telegram.org/api/links#main-mini-app-links */
    public data class MainWebApp(val bot: String, val startParameter: String? = null, val mode: String? = null) : TelegramLink {
        override fun toString(): String = "MainWebApp(bot=$bot, startParameter=${hidden(startParameter)}, mode=$mode)"
    }

    /** a direct link mini app, see https://core.telegram.org/api/links#direct-mini-app-links */
    public data class WebApp(val bot: String, val appName: String, val startParameter: String? = null, val mode: String? = null) : TelegramLink {
        override fun toString(): String = "WebApp(bot=$bot, appName=$appName, startParameter=${hidden(startParameter)}, mode=$mode)"
    }

    /**
     * a bot attachment or side menu entry, opened in the chat of [chatUsername] or [chatPhone]
     * when given, else in one of the [choose] peer types or the bot's chat
     *
     * see https://core.telegram.org/api/links#bot-attachment-or-side-menu-links
     */
    public data class AttachMenu(
        val bot: String,
        val startParameter: String? = null,
        val choose: Set<String> = emptySet(),
        val chatUsername: String? = null,
        val chatPhone: String? = null,
    ) : TelegramLink {
        override fun toString(): String =
            "AttachMenu(bot=$bot, startParameter=${hidden(startParameter)}, choose=$choose, chatUsername=$chatUsername, chatPhone=$chatPhone)"
    }

    /** a stars balance check, [balance] clamped to 1..10^12, see https://core.telegram.org/api/links#stars-topup-link */
    public data class StarsTopup(val balance: Long, val purpose: String? = null) : TelegramLink

    /** a collectible gift, see https://core.telegram.org/api/links#collectible-gift-link */
    public data class CollectibleGift(val slug: String) : TelegramLink

    /** a gift collection on a profile, see https://core.telegram.org/api/links#gift-collection-links */
    public data class GiftCollection(val username: String, val collectionId: Int) : TelegramLink

    /** a gift auction, see https://core.telegram.org/api/links#auction-links */
    public data class GiftAuction(val slug: String) : TelegramLink

    /** an affiliate referral, [referrer] goes to `contacts.resolveUsername.referer`, see https://core.telegram.org/api/links#referral-links */
    public data class Referral(val bot: String, val referrer: String) : TelegramLink
}

/**
 * reads a `tg:` uri or a `t.me`, `telegram.me`, `telegram.dog` (also `www.` and
 * `<username>.t.me`) link, with or without `http(s)://`; the fragment is ignored. null for
 * anything else, unknown link types and malformed ones; never throws
 *
 * see https://core.telegram.org/api/links
 */
public fun parseTelegramLink(url: String): TelegramLink? {
    val link = url.trim()
    val text = link.substringBefore('#')
    return if (text.startsWith("tg:", ignoreCase = true)) {
        val (segments, query) = split(text.substring(3).removePrefix("//")) ?: return null
        LinkParser(query, link).tg(segments)
    } else {
        web(text, link)
    }
}

// what toString prints for a bearer secret of a link: invite hashes, tokens, codes, proxy keys
private fun hidden(value: String?): String = if (value == null) "null" else "<hidden>"

private val WEB_HOSTS = setOf("t.me", "telegram.me", "telegram.dog")

private val RESERVED_SUBDOMAINS = setOf(
    "addemoji", "addlist", "addstickers", "addstyle", "addtheme", "auction", "auth", "boost", "call",
    "confirmphone", "contact", "giftcode", "invoice", "joinchat", "login", "m", "nft", "proxy",
    "setlanguage", "share", "socks", "web", "a", "k", "z",
)

private fun web(text: String, link: String): TelegramLink? {
    val rest = when {
        text.startsWith("https://", ignoreCase = true) -> text.substring(8)
        text.startsWith("http://", ignoreCase = true) -> text.substring(7)
        else -> text
    }
    val end = rest.indexOfFirst { it == '/' || it == '?' }.let { if (it < 0) rest.length else it }
    val host = rest.substring(0, end).lowercase().removePrefix("www.")
    val (segments, query) = split(rest.substring(end)) ?: return null
    val parser = LinkParser(query, link)
    if (host in WEB_HOSTS) return parser.web(segments)
    val sub = host.removeSuffix(".t.me")
    if (sub == host || sub.length < 2 || sub in RESERVED_SUBDOMAINS || !isUsername(sub)) return null
    return parser.web(listOf(sub) + segments)
}

/** path segments, percent-decoded, without empty ones, and the raw query; null when an escape or the utf-8 is broken */
private fun split(rest: String): Pair<List<String>, Map<String, String>>? {
    val path = rest.substringBefore('?')
    val segments = path.split('/').filter { it.isNotEmpty() }.map { percentDecode(it, plusIsSpace = false) ?: return null }
    val query = LinkedHashMap<String, String>()
    for (pair in rest.substringAfter('?', "").split('&')) {
        if (pair.isEmpty()) continue
        val key = percentDecode(pair.substringBefore('='), plusIsSpace = false) ?: return null
        val value = pair.substringAfter('=', "")
        percentDecode(value, plusIsSpace = false) ?: return null
        query.putIfAbsent(key, value)
    }
    return segments to query
}

private class LinkParser(private val query: Map<String, String>, private val link: String) {
    fun has(key: String): Boolean = key in query

    /** the decoded value, null when absent */
    fun value(key: String): String? = query[key]?.let { percentDecode(it, plusIsSpace = false) }

    fun nonEmpty(key: String): String? = value(key)?.takeIf { it.isNotEmpty() }

    /** form encoded text, `+` is a space */
    fun text(key: String): String? = query[key]?.let { percentDecode(it, plusIsSpace = true) }?.takeIf { it.isNotEmpty() }

    fun slug(key: String): String? = value(key)?.takeIf(::isSlug)

    fun positive(key: String): Int? = value(key)?.toIntOrNull()?.takeIf { it > 0 }

    fun words(key: String): Set<String> =
        value(key)?.split('+', ' ')?.filter { it.isNotEmpty() }?.toSet() ?: emptySet()

    fun web(s: List<String>): TelegramLink? {
        val first = s.firstOrNull() ?: return null
        val second = s.getOrNull(1)
        fun slugAt1(): String? = second?.takeIf { s.size == 2 && isSlug(it) }
        if (first.startsWith('+')) {
            val rest = first.substring(1)
            if (s.size != 1) return null
            return when {
                rest.isNotEmpty() && rest.all { it in '0'..'9' } -> phone(rest)
                isSlug(rest) -> TelegramLink.ChatInvite(rest)
                else -> null
            }
        }
        if (first.startsWith('$')) {
            return first.substring(1).takeIf { s.size == 1 && isSlug(it) }?.let { TelegramLink.Invoice(it) }
        }
        return when (first.lowercase()) {
            "joinchat" -> slugAt1()?.let { TelegramLink.ChatInvite(it) }
            "addstickers" -> slugAt1()?.let { TelegramLink.StickerSet(it) }
            "addemoji" -> slugAt1()?.let { TelegramLink.EmojiSet(it) }
            "addlist" -> slugAt1()?.let { TelegramLink.ChatFolder(it) }
            "share" -> if (s.size == 1 || (s.size == 2 && second == "url")) share() else null
            "msg" -> if (s.size == 2 && second == "url") share() else null
            "c" -> privateChat(s.drop(1))
            "boost" -> when {
                s.size == 2 && isUsername(second!!) -> TelegramLink.Boost(TelegramLink.ChatRef.Public(second))
                s.size == 1 -> value("c")?.toLongOrNull()?.takeIf { it > 0 }
                    ?.let { TelegramLink.Boost(TelegramLink.ChatRef.Private(it)) }
                else -> null
            }
            "proxy" -> if (s.size == 1) mtProxy() else null
            "socks" -> if (s.size == 1) socksProxy() else null
            "webproxy" -> if (s.size == 1) webProxy() else null
            "login" -> slugAt1()?.let { TelegramLink.LoginCode(it) }
            "invoice" -> slugAt1()?.let { TelegramLink.Invoice(it) }
            "contact" -> slugAt1()?.let { TelegramLink.ContactToken(it) }
            "m" -> slugAt1()?.let { TelegramLink.BusinessChat(it) }
            "call" -> slugAt1()?.let { TelegramLink.Conference(it) }
            "addtheme" -> slugAt1()?.let { TelegramLink.Theme(it) }
            "addstyle" -> slugAt1()?.let { TelegramLink.AiComposeTone(it) }
            "bg" -> if (s.size == 2) wallpaperPath(second!!) else null
            "setlanguage" -> slugAt1()?.let { TelegramLink.LanguagePack(it) }
            "confirmphone" -> if (s.size == 1) confirmPhone() else null
            "giftcode" -> slugAt1()?.let { TelegramLink.GiftCode(it) }
            "nft" -> slugAt1()?.let { TelegramLink.CollectibleGift(it) }
            "auction" -> slugAt1()?.let { TelegramLink.GiftAuction(it) }
            "newbot" -> when {
                s.size !in 2..3 || !isUsername(second!!) -> null
                s.size == 3 && !isUsername(s[2]) -> null
                else -> TelegramLink.NewBot(second, s.getOrNull(2), text("name"))
            }
            else -> if (isUsername(first)) usernamePath(first, s.drop(1)) else null
        }
    }

    fun tg(s: List<String>): TelegramLink? {
        val type = s.firstOrNull()?.lowercase() ?: return null
        val sub = s.drop(1).joinToString("/")
        if (sub.isNotEmpty() && type !in TG_WITH_PATH) return null
        return when (type) {
            "resolve" -> {
                val domain = value("domain")
                val phone = value("phone")?.filter { it != ' ' && it != '+' }
                when {
                    domain != null -> if (isUsername(domain)) resolve(domain) else null
                    phone != null -> if (phone.isNotEmpty() && phone.all { it in '0'..'9' }) phone(phone) else null
                    else -> null
                }
            }
            "privatepost" -> {
                val channel = value("channel")?.toLongOrNull()?.takeIf { it > 0 } ?: return null
                message(TelegramLink.ChatRef.Private(channel), value("post") ?: return null, null)
            }
            "openmessage" -> {
                fun id(name: String) = value(name)?.toLongOrNull()?.takeIf { it > 0 }
                val user = value("user_id") != null
                val chat = id(if (user) "user_id" else "chat_id") ?: return null
                TelegramLink.OpenChat(chat, user, value("message_id")?.toIntOrNull()?.takeIf { it > 0 }, id("account_user_id"))
            }
            "join" -> slug("invite")?.let { TelegramLink.ChatInvite(it) }
            "addstickers" -> slug("set")?.let { TelegramLink.StickerSet(it) }
            "addemoji" -> slug("set")?.let { TelegramLink.EmojiSet(it) }
            "addlist" -> slug("slug")?.let { TelegramLink.ChatFolder(it) }
            "msg_url" -> share()
            "message" -> slug("slug")?.let { TelegramLink.BusinessChat(it) }
            "contact" -> slug("token")?.let { TelegramLink.ContactToken(it) }
            "call" -> slug("slug")?.let { TelegramLink.Conference(it) }
            "boost" -> {
                val domain = value("domain")
                val channel = value("channel")
                when {
                    domain != null -> if (isUsername(domain)) TelegramLink.Boost(TelegramLink.ChatRef.Public(domain)) else null
                    channel != null -> channel.toLongOrNull()?.takeIf { it > 0 }
                        ?.let { TelegramLink.Boost(TelegramLink.ChatRef.Private(it)) }
                    else -> null
                }
            }
            "proxy" -> mtProxy()
            "socks" -> socksProxy()
            "webproxy" -> webProxy()
            "addtheme" -> slug("slug")?.let { TelegramLink.Theme(it) }
            "addstyle" -> slug("slug")?.let { TelegramLink.AiComposeTone(it) }
            "bg" -> wallpaperQuery()
            "settings" -> TelegramLink.Settings(sub)
            "stars" -> TelegramLink.Settings("stars")
            "ton" -> TelegramLink.Settings("ton")
            "contacts" -> TelegramLink.Contacts(sub)
            "new" -> if (sub in setOf("", "group", "channel")) TelegramLink.NewChat(sub) else null
            "chats" -> if (sub in setOf("edit", "search", "emoji-status")) TelegramLink.ChatList(sub) else null
            "login" -> {
                val code = slug("code")
                val token = slug("token")
                when {
                    code != null -> TelegramLink.LoginCode(code)
                    token != null -> TelegramLink.QrLogin(token)
                    else -> null
                }
            }
            "invoice" -> slug("slug")?.let { TelegramLink.Invoice(it) }
            "setlanguage" -> slug("lang")?.let { TelegramLink.LanguagePack(it) }
            "passport" -> passport()
            "confirmphone" -> confirmPhone()
            "premium_multigift" -> TelegramLink.PremiumMultigift(nonEmpty("ref"))
            "premium_offer" -> TelegramLink.PremiumOffer(nonEmpty("ref"))
            "giftcode" -> slug("slug")?.let { TelegramLink.GiftCode(it) }
            "nft" -> slug("slug")?.let { TelegramLink.CollectibleGift(it) }
            "stargift_auction" -> slug("slug")?.let { TelegramLink.GiftAuction(it) }
            "stars_topup" -> value("balance")?.toLongOrNull()
                ?.let { TelegramLink.StarsTopup(it.coerceIn(1L, 1_000_000_000_000L), nonEmpty("purpose")) }
            "newbot" -> {
                val manager = value("manager")?.takeIf(::isUsername) ?: return null
                val username = nonEmpty("username")
                if (username != null && !isUsername(username)) null else TelegramLink.NewBot(manager, username, text("name"))
            }
            "post" -> if (s.size <= 2) TelegramLink.PostStory(s.getOrNull(1)) else null
            "oauth" -> nonEmpty("token")?.let { TelegramLink.OAuth(it, link) }
            else -> null
        }
    }

    /** `t.me/<username>/...`: stories, albums, collections, messages, mini apps */
    private fun usernamePath(username: String, rest: List<String>): TelegramLink? {
        val first = rest.firstOrNull() ?: return resolve(username)
        val second = rest.getOrNull(1)
        return when {
            rest.size > 2 -> null
            rest.size == 2 && first == "s" ->
                if (second == "live") TelegramLink.LiveStory(username)
                else second!!.toIntOrNull()?.takeIf { it > 0 }?.let { TelegramLink.Story(username, it) }
            rest.size == 2 && first == "a" ->
                second!!.toIntOrNull()?.takeIf { it > 0 }?.let { TelegramLink.StoryAlbum(username, it) }
            rest.size == 2 && first == "c" ->
                second!!.toIntOrNull()?.takeIf { it > 0 }?.let { TelegramLink.GiftCollection(username, it) }
            rest.size == 2 -> {
                val thread = first.toIntOrNull()?.takeIf { it > 0 } ?: return null
                message(TelegramLink.ChatRef.Public(username), second!!, thread)
            }
            first.toIntOrNull() != null -> message(TelegramLink.ChatRef.Public(username), first, null)
            isAppName(first) -> TelegramLink.WebApp(username, first, nonEmpty("startapp"), nonEmpty("mode"))
            else -> null
        }
    }

    /** `t.me/c/<channel>/...` */
    private fun privateChat(rest: List<String>): TelegramLink? {
        val channel = rest.firstOrNull()?.toLongOrNull()?.takeIf { it > 0 } ?: return null
        val chat = TelegramLink.ChatRef.Private(channel)
        return when (rest.size) {
            1 -> if (has("boost")) TelegramLink.Boost(chat) else null
            2 -> message(chat, rest[1], null)
            3 -> message(chat, rest[2], rest[1].toIntOrNull()?.takeIf { it > 0 } ?: return null)
            else -> null
        }
    }

    /** the parameters of `t.me/<username>?...` and `tg://resolve?domain=<username>&...` */
    private fun resolve(username: String): TelegramLink? {
        val lower = username.lowercase()
        if (lower == "telegrampassport") return passport()
        if (lower == "oauth" && has("startapp")) return nonEmpty("startapp")?.let { TelegramLink.OAuth(it, link) }
        val post = value("post")
        if (post != null) return message(TelegramLink.ChatRef.Public(username), post, null)
        value("story")?.let { story ->
            return if (story == "live") TelegramLink.LiveStory(username)
            else story.toIntOrNull()?.takeIf { it > 0 }?.let { TelegramLink.Story(username, it) }
        }
        if (has("album")) return positive("album")?.let { TelegramLink.StoryAlbum(username, it) }
        if (has("collection")) return positive("collection")?.let { TelegramLink.GiftCollection(username, it) }
        if (has("appname")) {
            return value("appname")?.takeIf(::isAppName)?.let { TelegramLink.WebApp(username, it, nonEmpty("startapp"), nonEmpty("mode")) }
        }
        if (has("startapp")) return TelegramLink.MainWebApp(username, nonEmpty("startapp"), nonEmpty("mode"))
        if (has("attach")) {
            val bot = value("attach")?.takeIf(::isUsername) ?: return null
            return TelegramLink.AttachMenu(bot, nonEmpty("startattach"), chatUsername = username)
        }
        if (has("startattach")) {
            return TelegramLink.AttachMenu(username, nonEmpty("startattach"), words("choose").intersect(CHOOSE_TYPES))
        }
        if (has("game")) return nonEmpty("game")?.let { TelegramLink.BotGame(username, it) }
        if (has("ref")) return nonEmpty("ref")?.let { TelegramLink.Referral(username, it) }
        for (kind in listOf("videochat", "voicechat", "livestream")) {
            if (has(kind)) return TelegramLink.VideoChat(username, nonEmpty(kind), livestream = kind == "livestream")
        }
        if (has("boost")) return TelegramLink.Boost(TelegramLink.ChatRef.Public(username))
        if (has("direct")) return TelegramLink.Monoforum(username)
        val admin = words("admin")
        return TelegramLink.Username(
            username = username,
            text = text("text"),
            profile = has("profile"),
            start = value("start")?.takeIf(::isStartParameter),
            startGroup = value("startgroup")?.takeIf { it.isEmpty() || isStartParameter(it) },
            startChannel = has("startchannel") && admin.isNotEmpty(),
            admin = admin,
        )
    }

    private fun phone(phone: String): TelegramLink? {
        if (has("attach")) {
            val bot = value("attach")?.takeIf(::isUsername) ?: return null
            return TelegramLink.AttachMenu(bot, nonEmpty("startattach"), chatPhone = phone)
        }
        return TelegramLink.PhoneNumber(phone, text("text"), has("profile"))
    }

    private fun message(chat: TelegramLink.ChatRef, id: String, thread: Int?): TelegramLink? {
        val messageId = id.toIntOrNull()?.takeIf { it > 0 } ?: return null
        val task = if (has("task")) positive("task") ?: return null else null
        return TelegramLink.Message(
            chat = chat,
            id = messageId,
            thread = thread ?: positive("thread"),
            comment = positive("comment"),
            single = has("single"),
            mediaTimestamp = value("t")?.let(::mediaTimestamp),
            task = task,
            option = value("option")?.let(::base64UrlText),
        )
    }

    private fun share(): TelegramLink? = nonEmpty("url")?.let { TelegramLink.Share(it, text("text")) }

    private fun port(): Int? = value("port")?.toIntOrNull()?.takeIf { it in 1..65535 }

    private fun mtProxy(): TelegramLink? {
        val server = nonEmpty("server") ?: return null
        val port = port() ?: return null
        val secret = nonEmpty("secret") ?: return null
        return TelegramLink.MtProxy(server, port, secret)
    }

    private fun socksProxy(): TelegramLink? {
        val server = nonEmpty("server") ?: return null
        val port = port() ?: return null
        return TelegramLink.SocksProxy(server, port, nonEmpty("user"), nonEmpty("pass"))
    }

    /**
     * `server` (`host` too) is `host` or `host/path`, `secret` the mtproxy secret; under a base path the secret must
     * carry the marker byte 0x70 (base64url), so a link no app could read as a proxy at the host's root
     */
    private fun webProxy(): TelegramLink? {
        val server = nonEmpty("server") ?: nonEmpty("host") ?: return null
        val (secret, marked) = webLinkSecret(nonEmpty("secret") ?: return null) ?: return null
        val proxy = TransportProxy.Web.parse(server, secret) ?: return null
        if (proxy.path.isNotEmpty() && !marked) return null
        return TelegramLink.WebProxy(proxy)
    }

    private fun confirmPhone(): TelegramLink? {
        val phone = nonEmpty("phone") ?: return null
        val hash = nonEmpty("hash") ?: return null
        return TelegramLink.ConfirmPhone(phone, hash)
    }

    private fun passport(): TelegramLink {
        val parameters = LinkedHashMap<String, String>()
        for (key in query.keys) if (key != "domain") parameters[key] = value(key) ?: continue
        return TelegramLink.Passport(parameters)
    }

    /** `t.me/bg/<slug or colors>?...` */
    private fun wallpaperPath(path: String): TelegramLink? {
        val fill = fillColors(path)
        if (fill != null) {
            return TelegramLink.Wallpaper(colors = fill, rotation = if (fill.size == 2) rotation() else null)
        }
        return if (isSlug(path)) slugWallpaper(path) else null
    }

    /** `tg://bg?slug=|color=|gradient=` */
    private fun wallpaperQuery(): TelegramLink? {
        value("slug")?.let { return if (isSlug(it)) slugWallpaper(it) else null }
        value("color")?.let { return if (isColor(it)) TelegramLink.Wallpaper(colors = listOf(it)) else null }
        value("gradient")?.let { gradient ->
            val colors = fillColors(gradient)?.takeIf { it.size > 1 } ?: return null
            return TelegramLink.Wallpaper(colors = colors, rotation = if (colors.size == 2) rotation() else null)
        }
        return null
    }

    private fun slugWallpaper(slug: String): TelegramLink? {
        val colors = value("bg_color")?.let { fillColors(it) ?: return null } ?: emptyList()
        val intensity = if (has("intensity")) value("intensity")?.toIntOrNull()?.takeIf { it in -100..100 } ?: return null else null
        val mode = words("mode")
        return TelegramLink.Wallpaper(
            slug = slug,
            colors = colors,
            rotation = if (colors.size == 2) rotation() else null,
            intensity = intensity,
            blur = "blur" in mode,
            motion = "motion" in mode,
        )
    }

    private fun rotation(): Int? = value("rotation")?.toIntOrNull()?.takeIf { it in 0..359 && it % 45 == 0 }
}

private val TG_WITH_PATH = setOf("settings", "contacts", "new", "chats", "post")

private val CHOOSE_TYPES = setOf("users", "bots", "groups", "channels")

/** a username as in links: a letter first, then letters, digits and underscores, 4 to 32 characters */
private fun isUsername(value: String): Boolean =
    value.length in 4..32 && value[0].isAsciiLetter() && value.all { it.isAsciiLetter() || it in '0'..'9' || it == '_' }

/** hashes, slugs, short names and codes: base64url characters */
private fun isSlug(value: String): Boolean =
    value.isNotEmpty() && value.all { it.isAsciiLetter() || it in '0'..'9' || it == '_' || it == '-' }

/** bot start parameters: up to 64 base64url characters */
private fun isStartParameter(value: String): Boolean = value.length <= 64 && isSlug(value)

/** mini app short names: a letter first, then letters, digits and underscores */
private fun isAppName(value: String): Boolean =
    value.isNotEmpty() && value[0].isAsciiLetter() && value.all { it.isAsciiLetter() || it in '0'..'9' || it == '_' }

private fun isColor(value: String): Boolean = value.length == 6 && value.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }

/** one color, two joined by `-` or three or four joined by `~`, else null */
private fun fillColors(value: String): List<String>? {
    val colors = when {
        '-' in value -> value.split('-').takeIf { it.size == 2 }
        '~' in value -> value.split('~').takeIf { it.size in 3..4 }
        else -> listOf(value)
    }
    return colors?.takeIf { list -> list.all(::isColor) }
}

private fun Char.isAsciiLetter(): Boolean = this in 'a'..'z' || this in 'A'..'Z'

private val SECONDS = Regex("""^(\d+)$""")
private val MINUTES_SECONDS = Regex("""^(\d+):(\d{1,2})$""")
private val HOURS_MINUTES_SECONDS = Regex("""^(?:(\d+)h)?(?:(\d{1,2})m)?(?:(\d{1,2})s)$""")

/** `123`, `10:23` or `1h23m10s` in seconds, null otherwise */
private fun mediaTimestamp(value: String): Int? {
    SECONDS.matchEntire(value)?.let { return it.groupValues[1].toIntOrNull() }
    MINUTES_SECONDS.matchEntire(value)?.let { match ->
        val minutes = match.groupValues[1].toIntOrNull() ?: return null
        return (minutes * 60L + match.groupValues[2].toLong()).takeIf { it <= Int.MAX_VALUE }?.toInt()
    }
    HOURS_MINUTES_SECONDS.matchEntire(value)?.let { match ->
        val hours = match.groupValues[1].ifEmpty { "0" }.toIntOrNull() ?: return null
        val minutes = match.groupValues[2].ifEmpty { "0" }.toLong()
        val seconds = match.groupValues[3].toLong()
        return (hours * 3600L + minutes * 60 + seconds).takeIf { it <= Int.MAX_VALUE }?.toInt()
    }
    return null
}

/**
 * the link of a WEB proxy: `https://t.me/webproxy?server=<address>&secret=<secret>`, with [direct] `tg://webproxy?...`.
 * the address is `host` or `host/path` in one parameter; at the root the secret is its hex, under a base path
 * base64url of the marker byte 0x70 and the secret's bytes, so an app without base paths refuses the link instead of
 * connecting to the root of the host (tproxy-server's BASE_PATH.md)
 */
public fun webProxyLink(proxy: TransportProxy.Web, direct: Boolean = false): String {
    val secret = if (proxy.path.isEmpty()) {
        proxy.secret
    } else {
        val bytes = ByteArray(proxy.secret.length / 2) { proxy.secret.substring(2 * it, 2 * it + 2).toInt(16).toByte() }
        Base64.getUrlEncoder().withoutPadding().encodeToString(byteArrayOf(WEB_SECRET_MARKER) + bytes)
    }
    return "${if (direct) "tg://webproxy" else "https://t.me/webproxy"}?server=${URLEncoder.encode(proxy.address, "UTF-8")}&secret=$secret"
}

private const val WEB_SECRET_MARKER: Byte = 0x70

/** a WEB proxy link's secret: hex as it is, base64url without the marker byte when it starts with it, and whether it did */
private fun webLinkSecret(text: String): Pair<String, Boolean>? {
    if (text.length % 2 == 0 && text.all { Character.digit(it, 16) >= 0 }) return text to false
    val bytes = try {
        Base64.getUrlDecoder().decode(text.trimEnd('=').replace('+', '-').replace('/', '_'))
    } catch (_: IllegalArgumentException) {
        return null
    }
    if (bytes.size < 17 || bytes[0] != WEB_SECRET_MARKER) return text to false
    return bytes.copyOfRange(1, bytes.size).joinToString("") { "%02x".format(it) } to true
}

/** base64url decoded to utf-8, null when either fails */
private fun base64UrlText(value: String): String? {
    if (value.isEmpty() || !isSlug(value.trimEnd('='))) return null
    val bytes = try {
        Base64.getUrlDecoder().decode(value)
    } catch (_: IllegalArgumentException) {
        return null
    }
    return strictUtf8(bytes, bytes.size)
}

/** percent decoding with strict utf-8; null for a broken escape or invalid utf-8 */
private fun percentDecode(value: String, plusIsSpace: Boolean): String? {
    if ('%' !in value) return if (plusIsSpace) value.replace('+', ' ') else value
    val out = StringBuilder(value.length)
    val bytes = ByteArray(value.length / 3)
    var count = 0
    var i = 0
    while (i < value.length) {
        val c = value[i]
        if (c == '%') {
            if (i + 2 >= value.length) return null
            val high = Character.digit(value[i + 1], 16)
            val low = Character.digit(value[i + 2], 16)
            if (high < 0 || low < 0) return null
            bytes[count++] = (high shl 4 or low).toByte()
            i += 3
            continue
        }
        if (count > 0) {
            out.append(strictUtf8(bytes, count) ?: return null)
            count = 0
        }
        out.append(if (plusIsSpace && c == '+') ' ' else c)
        i++
    }
    if (count > 0) out.append(strictUtf8(bytes, count) ?: return null)
    return out.toString()
}

private fun strictUtf8(bytes: ByteArray, count: Int): String? = try {
    Charsets.UTF_8.newDecoder()
        .onMalformedInput(CodingErrorAction.REPORT)
        .onUnmappableCharacter(CodingErrorAction.REPORT)
        .decode(ByteBuffer.wrap(bytes, 0, count))
        .toString()
} catch (_: CharacterCodingException) {
    null
}
