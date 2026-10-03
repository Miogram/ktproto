package cn.ellerotta.ktproto.testing

import cn.ellerotta.ktproto.api.functions.auth.BindTempAuthKey
import cn.ellerotta.ktproto.crypto.AesIge
import cn.ellerotta.ktproto.crypto.AuthKey
import cn.ellerotta.ktproto.crypto.MtProtoKdf
import cn.ellerotta.ktproto.crypto.constantTimeEquals
import cn.ellerotta.ktproto.crypto.readLongLe
import cn.ellerotta.ktproto.mtproto.types.BindAuthKeyInner
import cn.ellerotta.ktproto.tl.TlDecodeException
import cn.ellerotta.ktproto.tl.TlReader

/** a temporary key known to the fake server; it lives in ram only and expires */
internal class TemporaryKeyState(val expiresAt: Long) {
    @Volatile var permanentKeyId: Long? = null

    // set by the first initConnection on this key
    @Volatile var initialized: Boolean = false
}

/**
 * decrypts the `encrypted_message` of [request] with [permanent] (mtproto 1.0) and checks it
 * against the request like the server: key id, msg_key, seq_no 0, the msg_id of the request,
 * nonce, temporary key, permanent key, session and expires_at. returns what is wrong, or null
 * see https://core.telegram.org/method/auth.bindTempAuthKey
 */
internal fun bindingProblem(permanent: AuthKey, request: BindTempAuthKey, messageId: Long, temporaryKeyId: Long, sessionId: Long): String? {
    val message = request.encryptedMessage
    if (message.size < 24 + 48 || (message.size - 24) % 16 != 0) return "length ${message.size}"
    if (message.readLongLe(0) != permanent.id) return "perm_auth_key_id of the message"
    val msgKey = message.copyOfRange(8, 24)
    val (key, iv) = MtProtoKdf.aesKeyIvV1(permanent, msgKey, fromServer = false)
    val plaintext = AesIge.decrypt(message.copyOfRange(24, message.size), key, iv)
    val header = TlReader(plaintext, 16)
    val innerMessageId = header.readLong()
    val seqNo = header.readInt()
    val length = header.readInt()
    if (length < 0 || length % 4 != 0 || 32 + length > plaintext.size || plaintext.size - 32 - length >= 16) return "msg_len $length"
    if (!constantTimeEquals(MtProtoKdf.messageKeyV1(plaintext, 32 + length), msgKey)) return "msg_key"
    if (innerMessageId != messageId) return "msg_id differs from the request"
    if (seqNo != 0) return "seq_no $seqNo"
    val reader = TlReader(plaintext.copyOfRange(32, 32 + length))
    val inner = try {
        BindAuthKeyInner.decode(reader)
    } catch (_: TlDecodeException) {
        return "not bind_auth_key_inner"
    }
    return when {
        reader.remaining != 0 -> "trailing bytes"
        inner.nonce != request.nonce -> "nonce"
        inner.tempAuthKeyId != temporaryKeyId -> "temp_auth_key_id"
        inner.permAuthKeyId != request.permAuthKeyId -> "perm_auth_key_id"
        inner.tempSessionId != sessionId -> "temp_session_id"
        inner.expiresAt != request.expiresAt -> "expires_at"
        else -> null
    }
}
