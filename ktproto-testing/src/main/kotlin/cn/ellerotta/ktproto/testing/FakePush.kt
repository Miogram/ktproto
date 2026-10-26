package cn.ellerotta.ktproto.testing

import cn.ellerotta.ktproto.api.functions.account.RegisterDevice
import cn.ellerotta.ktproto.api.functions.account.UnregisterDevice
import cn.ellerotta.ktproto.crypto.AesIge
import cn.ellerotta.ktproto.crypto.AuthKey
import cn.ellerotta.ktproto.crypto.MtProtoKdf
import cn.ellerotta.ktproto.crypto.longToBytesLe
import cn.ellerotta.ktproto.tl.TlWriter
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.random.Random

/**
 * the push side of a [FakeCluster]: `account.registerDevice` and `account.unregisterDevice` of
 * logged in keys, checked like the server (`TOKEN_EMPTY`, `TOKEN_TYPE_INVALID`), and fcm payloads
 * for a registered device encrypted with its secret
 * see https://core.telegram.org/api/push-updates
 */
public class FakePush internal constructor() {
    /** a registered device; [noMuted] is the `no_muted` flag of its last registration */
    public class Device(
        public val userId: Long,
        public val tokenType: Int,
        public val token: String,
        public val appSandbox: Boolean,
        public val secret: ByteArray,
        public val otherUids: List<Long>,
        public val noMuted: Boolean = false,
    )

    private val registered = CopyOnWriteArrayList<Device>()

    /** every `account.registerDevice` request that succeeded, in order */
    public val registerRequests: MutableList<Device> = CopyOnWriteArrayList()

    /** errors the next `account.registerDevice` calls of logged in keys answer with, one each and in order, before any device is registered */
    public val registerErrors: java.util.Queue<FakeAnswer.Error> = java.util.concurrent.ConcurrentLinkedQueue()

    /** tokens of every `account.unregisterDevice` request, in order */
    public val unregisterRequests: MutableList<String> = CopyOnWriteArrayList()

    /** the devices registered now */
    public fun devices(): List<Device> = registered.toList()

    /** the device of [token], or null */
    public fun device(token: String): Device? = registered.lastOrNull { it.token == token }

    /**
     * the fcm data map telegram sends to [token] for [json]: `p`, the payload encrypted with the
     * device's secret; fails for a device that is not registered or has no secret
     */
    public fun fcmData(token: String, json: String): Map<String, String> {
        val device = checkNotNull(device(token)) { "token $token is not registered" }
        check(device.secret.isNotEmpty()) { "token $token has no secret" }
        return mapOf("p" to encryptPushPayload(json, device.secret))
    }

    internal fun install(rpc: FakeRpcHandler, userOf: (Long) -> Long?, unauthorized: FakeCall.() -> FakeAnswer) {
        rpc.on(RegisterDevice.CONSTRUCTOR_ID) { request ->
            val userId = userOf(authKeyId) ?: return@on unauthorized()
            registerErrors.poll()?.let { return@on it }
            val r = RegisterDevice.decode(request)
            when {
                r.token.isEmpty() -> FakeAnswer.Error(400, "TOKEN_EMPTY")
                r.tokenType !in 1..13 -> FakeAnswer.Error(400, "TOKEN_TYPE_INVALID")
                else -> {
                    val device = Device(userId, r.tokenType, r.token, r.appSandbox, r.secret, r.otherUids, r.noMuted)
                    registered.removeAll { it.token == r.token && it.tokenType == r.tokenType }
                    registered += device
                    registerRequests += device
                    TRUE
                }
            }
        }
        rpc.on(UnregisterDevice.CONSTRUCTOR_ID) { request ->
            userOf(authKeyId) ?: return@on unauthorized()
            val r = UnregisterDevice.decode(request)
            if (r.token.isEmpty()) return@on FakeAnswer.Error(400, "TOKEN_INVALID")
            registered.removeAll { it.token == r.token && it.tokenType == r.tokenType }
            unregisterRequests += r.token
            TRUE
        }
    }

    private companion object {
        val TRUE = FakeAnswer.Raw(TlWriter().apply { writeBool(true) }.toByteArray())
    }
}

/**
 * encrypts [json] like telegram encrypts an fcm push for a device registered with [secret]: the
 * json with a 32 bit little endian length in front and 12 to 27 random bytes of padding,
 * `msg_key` and aes-256-ige keys of mtproto 2.0 for a server message (x = 8), and
 * `auth_key_id + msg_key + ciphertext` as base64url without padding
 * see https://core.telegram.org/api/push-updates#notification-encryption
 */
public fun encryptPushPayload(json: String, secret: ByteArray, random: Random = Random.Default): String {
    val key = AuthKey(secret)
    val body = json.encodeToByteArray()
    val unpadded = 4 + body.size + 12
    val plain = ByteArray(unpadded + (16 - unpadded % 16) % 16)
    longToBytesLe(body.size.toLong()).copyInto(plain, 0, 0, 4)
    body.copyInto(plain, 4)
    random.nextBytes(plain, 4 + body.size, plain.size)
    val msgKey = MtProtoKdf.messageKey(key, plain, fromServer = true)
    val (aesKey, aesIv) = MtProtoKdf.aesKeyIv(key, msgKey, fromServer = true)
    val payload = longToBytesLe(key.id) + msgKey + AesIge.encrypt(plain, aesKey, aesIv)
    return Base64.getUrlEncoder().withoutPadding().encodeToString(payload)
}
