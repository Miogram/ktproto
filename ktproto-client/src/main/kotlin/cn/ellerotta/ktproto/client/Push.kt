package cn.ellerotta.ktproto.client

import cn.ellerotta.ktproto.api.functions.account.RegisterDevice
import cn.ellerotta.ktproto.api.functions.account.UnregisterDevice
import cn.ellerotta.ktproto.crypto.AesIge
import cn.ellerotta.ktproto.crypto.AuthKey
import cn.ellerotta.ktproto.crypto.MtProtoKdf
import cn.ellerotta.ktproto.crypto.SecureRandomSource
import cn.ellerotta.ktproto.crypto.SecurityCheckException
import cn.ellerotta.ktproto.crypto.constantTimeEquals
import cn.ellerotta.ktproto.crypto.longToBytesLe
import cn.ellerotta.ktproto.session.DcAddress
import kotlinx.coroutines.sync.withLock
import java.util.Base64

/** token types of `account.registerDevice`, see https://core.telegram.org/api/push-updates#subscribing-to-notifications */
public object PushTokenType {
    /** firebase cloud messaging */
    public const val FCM: Int = 2
}

/**
 * subscribes this device to pushes for the logged in account with `account.registerDevice`
 * (not sandboxed) and a 256 byte secret, so telegram encrypts the payloads. the secret is made
 * once and stored with the session ([StoredSession.pushSecret]) when the call succeeds, so
 * [decryptPush] works after a restart; calling this again (telegram asks for once a day and on
 * every start) keeps it. a logout or [unregisterPushDevice] drops it. [noMuted] sets `no_muted`:
 * telegram then sends no silent background pushes for muted chats, which saves battery
 * see https://core.telegram.org/method/account.registerDevice
 */
public suspend fun TelegramClient.registerPushDevice(
    token: String,
    tokenType: Int = PushTokenType.FCM,
    otherUserIds: List<Long> = emptyList(),
    noMuted: Boolean = false,
): Boolean {
    val stored = pushSecret()
    val secret = stored ?: SecureRandomSource().bytes(PushNotification.SECRET_SIZE)
    val result = invoke(RegisterDevice(noMuted = noMuted, tokenType = tokenType, token = token, appSandbox = false, secret = secret, otherUids = otherUserIds))
    if (stored == null) setPushSecret(secret)
    return result
}

/**
 * stops pushes to [token] with `account.unregisterDevice` and forgets the push secret; call it
 * before `auth.logOut`, which needs the login
 * see https://core.telegram.org/method/account.unregisterDevice
 */
public suspend fun TelegramClient.unregisterPushDevice(
    token: String,
    tokenType: Int = PushTokenType.FCM,
    otherUserIds: List<Long> = emptyList(),
): Boolean {
    val result = invoke(UnregisterDevice(tokenType = tokenType, token = token, otherUids = otherUserIds))
    setPushSecret(null)
    return result
}

/**
 * decrypts the `p` field of an fcm push with the secret stored by [registerPushDevice]; null when
 * no secret is stored (not registered, or logged out). a payload that fails a check throws
 * [SecurityCheckException], see [PushNotification.decrypt]
 */
public suspend fun TelegramClient.decryptPush(payload: String): PushNotification? =
    pushSecret()?.let { PushNotification.decrypt(payload, it) }

/**
 * adds the address of a `DC_UPDATE` push (`custom.dc`, `custom.addr` as `ip:port`) to the
 * addresses the client knows for [dcId], first in line, so the next connection to that dc tries it
 * (the next `help.getConfig` replaces the list with the server's). false for an address that is
 * no ipv4 or ipv6 literal with a port (telegram sends no host names, a name would be resolved by
 * whoever controls dns) or a dc id below 1
 * see https://core.telegram.org/api/push-updates
 */
public suspend fun TelegramClient.applyDcUpdate(dcId: Int, address: String): Boolean {
    val (host, port) = parseDcAddress(address)?.takeIf { dcId > 0 } ?: return false
    amendSession { it.withDcAddress(dcId, host, port) }
    return true
}

/**
 * [TelegramClient.applyDcUpdate] for a session in [this] storage without a client, e.g. in a
 * process that only handles a push; false without a stored session or for a bad address. while a
 * client of this process uses the storage the change goes through that client, and the storage is
 * read and written under the lock its saves take
 */
public suspend fun SessionStorage.applyDcUpdate(dcId: Int, address: String): Boolean {
    val (host, port) = parseDcAddress(address)?.takeIf { dcId > 0 } ?: return false
    // a client of this process that loaded the session keeps it in memory and would save over a change made here
    val client = SessionStorageUsers.lock(this).withLock {
        SessionStorageUsers.client(this) ?: run {
            val session = load()?.takeIf { it.dcs.isNotEmpty() } ?: return false
            save(session.withDcAddress(dcId, host, port))
            return true
        }
    }
    return client.applyDcUpdate(dcId, address)
}

/** this session with the address [host]:[port] of [dcId] before the other addresses; unchanged without addresses (the client then uses its config's) */
public fun StoredSession.withDcAddress(dcId: Int, host: String, port: Int = 443): StoredSession {
    if (dcs.isEmpty()) return this
    val added = DcAddress(dcId, host, port, test = testMode)
    return copy(dcs = listOf(added) + dcs.filter { it != added })
}

/**
 * forgets the login without telling telegram, as after a `401` logout error: for the push
 * `SESSION_REVOKE`, which says the session was ended elsewhere. the keys and the push secret go
 * and [ClientEvent.AuthorizationChanged] with null is emitted; false when nobody was logged in
 * see https://core.telegram.org/api/push-updates
 */
public suspend fun TelegramClient.forgetLogin(): Boolean {
    if (loadedUserId() == null) return false
    return loggedOut(user = null, dropHomeKey = true)
}

/** `ip:port` (an ipv6 address in brackets) of a dc address, null for anything else: telegram sends ip literals only, never a host name */
internal fun parseDcAddress(text: String): Pair<String, Int>? {
    val value = text.trim()
    val host: String
    val rest: String
    if (value.startsWith("[")) {
        val end = value.indexOf(']')
        if (end < 0) return null
        host = value.substring(1, end)
        rest = value.substring(end + 1).removePrefix(":")
    } else {
        val colon = value.lastIndexOf(':')
        if (colon < 0) return null
        host = value.substring(0, colon)
        rest = value.substring(colon + 1)
    }
    val port = rest.toIntOrNull()?.takeIf { it in 1..65_535 } ?: return null
    return if (isIpv4(host) || isIpv6(host)) host to port else null
}

/** four decimal parts of 0 to 255, no sign and no leading zero */
private fun isIpv4(host: String): Boolean {
    val parts = host.split('.')
    return parts.size == 4 && parts.all { part ->
        part.length in 1..3 && part.all { it in '0'..'9' } && (part.length == 1 || part[0] != '0') && part.toInt() <= 255
    }
}

/** eight groups of 1 to 4 hex digits, `::` once for a run of zero groups, the last two groups optionally as ipv4; no zone */
private fun isIpv6(host: String): Boolean {
    if (host.count { it == ':' } < 2 || host.indexOf("::") != host.lastIndexOf("::") || ":::" in host) return false
    val compressed = "::" in host
    val groups = host.split("::").flatMap { half -> if (half.isEmpty()) emptyList() else half.split(':') }
    if (groups.any { it.isEmpty() }) return false
    val tail = groups.lastOrNull()?.takeIf { '.' in it }
    if (tail != null && (!host.endsWith(tail) || !isIpv4(tail))) return false
    val hex = if (tail != null) groups.dropLast(1) else groups
    if (!hex.all { group -> group.length in 1..4 && group.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' } }) return false
    val count = hex.size + if (tail != null) 2 else 0
    return if (compressed) count <= 7 else count == 8
}

/**
 * a push notification, see https://core.telegram.org/api/push-updates#notification-structure
 *
 * @property locKey the type, e.g. `MESSAGE_TEXT`, `CHAT_MESSAGE_PHOTO`, `MESSAGE_DELETED`,
 *   `READ_HISTORY`; empty when absent
 * @property locArgs arguments of the [locKey] template (sender name, chat title, text...)
 * @property userId the account the push is for
 * @property fromId the user of a private chat (`custom.from_id`)
 * @property chatId the basic group (`custom.chat_id`)
 * @property channelId the channel or supergroup (`custom.channel_id`)
 * @property msgId the message (`custom.msg_id`)
 * @property messages ids of `MESSAGE_DELETED` and `READ_REACTION` (`custom.messages`)
 * @property maxId the last read id of `READ_HISTORY` (`custom.max_id`)
 * @property chatFromId the sender in a group (`custom.chat_from_id`)
 * @property topMsgId the thread of a mention or reply (`custom.top_msg_id`)
 * @property custom every field of `custom`
 * @property raw the whole decrypted json object
 */
public data class PushNotification(
    val locKey: String,
    val locArgs: List<String>,
    val userId: Long?,
    val fromId: Long?,
    val chatId: Long?,
    val channelId: Long?,
    val msgId: Int?,
    val messages: List<Int>,
    val maxId: Int?,
    val chatFromId: Long?,
    val topMsgId: Int?,
    val mention: Boolean,
    val silent: Boolean,
    val badge: Int?,
    val sound: String?,
    val message: String?,
    val custom: Map<String, Any?>,
    val raw: Map<String, Any?>,
) {
    // the texts, names and the json carry message contents: only their sizes and keys are printed
    override fun toString(): String =
        "PushNotification(locKey=$locKey, locArgs=<${locArgs.size} hidden>, userId=$userId, fromId=$fromId, chatId=$chatId, " +
            "channelId=$channelId, msgId=$msgId, messages=$messages, maxId=$maxId, chatFromId=$chatFromId, topMsgId=$topMsgId, " +
            "mention=$mention, silent=$silent, badge=$badge, sound=$sound, message=${if (message == null) "null" else "<hidden>"}, " +
            "custom=<keys ${custom.keys.sorted()}>, raw=<keys ${raw.keys.sorted()}>)"

    public companion object {
        /** bytes of the secret passed to `account.registerDevice` */
        public const val SECRET_SIZE: Int = 256

        /**
         * decrypts [payload], the base64url `p` field of an fcm push, with [secret]: `auth_key_id`
         * of the secret, `msg_key`, aes-256-ige with the mtproto 2.0 keys of a server message
         * (x = 8); `msg_key` is checked in constant time, then the length prefix and the 12 to
         * 1024 bytes of padding. throws [SecurityCheckException] when a check fails and
         * [IllegalArgumentException] for a payload that is not base64url or not a json object
         * see https://core.telegram.org/api/push-updates#notification-encryption
         */
        public fun decrypt(payload: String, secret: ByteArray): PushNotification = parse(decryptJson(payload, secret))

        /** the json of [payload], checked like [decrypt] */
        public fun decryptJson(payload: String, secret: ByteArray): String {
            val bytes = Base64.getUrlDecoder().decode(payload.trim())
            val key = AuthKey(secret)
            if (bytes.size < HEADER + BLOCK || (bytes.size - HEADER) % BLOCK != 0) throw SecurityCheckException("push payload has a bad length")
            if (!constantTimeEquals(bytes.copyOfRange(0, 8), longToBytesLe(key.id))) throw SecurityCheckException("push auth_key_id does not match the secret")
            val msgKey = bytes.copyOfRange(8, HEADER)
            val (aesKey, aesIv) = MtProtoKdf.aesKeyIv(key, msgKey, fromServer = true)
            val plain = AesIge.decrypt(bytes.copyOfRange(HEADER, bytes.size), aesKey, aesIv)
            aesKey.fill(0)
            aesIv.fill(0)
            if (!constantTimeEquals(MtProtoKdf.messageKey(key, plain, fromServer = true), msgKey)) throw SecurityCheckException("push msg_key mismatch")
            val length = (plain[0].toInt() and 0xff) or ((plain[1].toInt() and 0xff) shl 8) or
                ((plain[2].toInt() and 0xff) shl 16) or ((plain[3].toInt() and 0xff) shl 24)
            val padding = plain.size - 4 - length
            if (length < 0 || padding !in MIN_PADDING..MAX_PADDING) throw SecurityCheckException("push length $length does not fit ${plain.size} bytes")
            return plain.decodeToString(4, 4 + length)
        }

        /** reads a decrypted push; the fields may sit in a `data` object and `custom` may be an object or a json string */
        public fun parse(json: String): PushNotification {
            val root = (Json(json).document() as? Map<*, *> ?: throw IllegalArgumentException("push is not a json object")).strings()
            val data = (root["data"] as? Map<*, *>)?.strings() ?: root
            val custom = when (val value = data["custom"]) {
                is Map<*, *> -> value
                is String -> Json(value).document() as? Map<*, *>
                else -> null
            }.orEmpty().strings()
            fun field(name: String) = custom[name] ?: data[name]
            return PushNotification(
                locKey = data["loc_key"] as? String ?: "",
                locArgs = (data["loc_args"] as? List<*>).orEmpty().map { it?.toString() ?: "" },
                userId = long(data["user_id"]),
                fromId = long(custom["from_id"]),
                chatId = long(custom["chat_id"]),
                channelId = long(custom["channel_id"]),
                msgId = long(custom["msg_id"])?.toInt(),
                messages = (custom["messages"] as? String).orEmpty().split(',').mapNotNull { it.trim().toIntOrNull() },
                maxId = long(custom["max_id"])?.toInt(),
                chatFromId = long(custom["chat_from_id"]),
                topMsgId = long(custom["top_msg_id"])?.toInt(),
                mention = flag(custom["mention"]),
                silent = flag(custom["silent"]),
                badge = long(field("badge"))?.toInt(),
                sound = field("sound") as? String,
                message = data["message"] as? String,
                custom = custom,
                raw = root,
            )
        }

        private fun Map<*, *>.strings(): Map<String, Any?> = entries.associate { it.key.toString() to it.value }

        private fun long(value: Any?): Long? = when (value) {
            is Long -> value
            is Double -> value.toLong()
            is String -> value.trim().toLongOrNull()
            else -> null
        }

        private fun flag(value: Any?): Boolean = when (value) {
            is Boolean -> value
            else -> (long(value) ?: 0L) != 0L
        }

        private const val HEADER = 24
        private const val BLOCK = 16
        private const val MIN_PADDING = 12
        private const val MAX_PADDING = 1024
    }
}

/** a small json reader: objects become maps, arrays lists, integers [Long], other numbers [Double] */
private class Json(private val text: String) {
    private var at = 0

    fun document(): Any? {
        val value = value()
        space()
        if (at != text.length) fail("trailing characters")
        return value
    }

    private fun value(): Any? {
        space()
        if (at >= text.length) fail("unexpected end")
        return when (text[at]) {
            '{' -> obj()
            '[' -> array()
            '"' -> string()
            't' -> word("true", true)
            'f' -> word("false", false)
            'n' -> word("null", null)
            else -> number()
        }
    }

    private fun obj(): Map<String, Any?> {
        val map = LinkedHashMap<String, Any?>()
        at++
        space()
        if (peek() == '}') return map.also { at++ }
        while (true) {
            space()
            if (peek() != '"') fail("expected a key")
            val key = string()
            space()
            expect(':')
            map[key] = value()
            space()
            when (next()) {
                ',' -> continue
                '}' -> return map
                else -> fail("expected , or }")
            }
        }
    }

    private fun array(): List<Any?> {
        val list = ArrayList<Any?>()
        at++
        space()
        if (peek() == ']') return list.also { at++ }
        while (true) {
            list += value()
            space()
            when (next()) {
                ',' -> continue
                ']' -> return list
                else -> fail("expected , or ]")
            }
        }
    }

    private fun string(): String {
        at++
        val out = StringBuilder()
        while (true) {
            val c = next()
            when {
                c == '"' -> return out.toString()
                c == '\\' -> when (val e = next()) {
                    '"', '\\', '/' -> out.append(e)
                    'b' -> out.append('\b')
                    'f' -> out.append('\u000c')
                    'n' -> out.append('\n')
                    'r' -> out.append('\r')
                    't' -> out.append('\t')
                    'u' -> {
                        if (at + 4 > text.length) fail("short \\u escape")
                        out.append(text.substring(at, at + 4).toIntOrNull(16)?.toChar() ?: fail("bad \\u escape"))
                        at += 4
                    }
                    else -> fail("bad escape")
                }
                c < ' ' -> fail("control character in a string")
                else -> out.append(c)
            }
        }
    }

    private fun number(): Any {
        val start = at
        while (at < text.length && text[at] in NUMBER) at++
        val raw = text.substring(start, at)
        return raw.toLongOrNull() ?: raw.toDoubleOrNull()?.takeIf { raw.isNotEmpty() && raw.last().isDigit() } ?: fail("bad value")
    }

    private fun word(word: String, value: Any?): Any? {
        if (!text.startsWith(word, at)) fail("bad value")
        at += word.length
        return value
    }

    private fun space() {
        while (at < text.length && text[at] in " \t\r\n") at++
    }

    private fun peek(): Char? = text.getOrNull(at)

    private fun next(): Char = text.getOrNull(at++) ?: fail("unexpected end")

    private fun expect(c: Char) {
        if (next() != c) fail("expected $c")
    }

    private fun fail(reason: String): Nothing = throw IllegalArgumentException("push json: $reason at $at")

    private companion object {
        const val NUMBER = "+-0123456789.eE"
    }
}
