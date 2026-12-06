package cn.ellerotta.ktproto.session

import cn.ellerotta.ktproto.InternalKtprotoApi
import cn.ellerotta.ktproto.crypto.AesIge
import cn.ellerotta.ktproto.crypto.AuthKey
import cn.ellerotta.ktproto.crypto.MtProtoKdf
import cn.ellerotta.ktproto.crypto.RandomSource
import cn.ellerotta.ktproto.crypto.RsaPublicKey
import cn.ellerotta.ktproto.mtproto.types.BindAuthKeyInner
import cn.ellerotta.ktproto.tl.TlFunction
import cn.ellerotta.ktproto.tl.TlWriter
import cn.ellerotta.ktproto.tl.toByteArray

/**
 * perfect forward secrecy for a [MtProtoSession]: every connection creates a temporary key with
 * `p_q_inner_data_temp_dc`, binds it to the permanent key with [bind] and encrypts with it
 * see https://core.telegram.org/api/pfs
 *
 * @property handshakeDcId dc id for `p_q_inner_data_temp_dc` of the address being dialed
 * @property bind builds `auth.bindTempAuthKey` (in `ktproto-api`) from its four fields
 * @property permanentKeyCreatedAtMillis when the permanent key was created, 0 if unknown (a restored key)
 * @property boundKey a bound temporary key of the same permanent key for a handshake dc id, as another session of the dc
 * uses it: the session goes on with it where it would make a key (telegram android's connections of a dc share its
 * `authKeyTemp`), null for none
 */
@InternalKtprotoApi
public class TemporaryKeys(
    public val serverKeys: List<RsaPublicKey>,
    public val handshakeDcId: () -> Int,
    public val bind: (permAuthKeyId: Long, nonce: Long, expiresAt: Int, encryptedMessage: ByteArray) -> TlFunction<Boolean>,
    public val permanentKeyCreatedAtMillis: Long = 0L,
    public val boundKey: suspend (handshakeDcId: Int) -> BoundTemporaryKey? = { null },
)

/**
 * wraps the first api call after each new key, and after each binding of a temporary key, in
 * `invokeWithLayer(initConnection(...))`, see https://core.telegram.org/api/invoking#saving-client-info,
 * and the calls sent before that one is answered in `invokeWithLayer` alone
 */
@InternalKtprotoApi
public interface ConnectionInit {
    /** returns [function] wrapped */
    public fun <R> wrap(function: TlFunction<R>): TlFunction<R>

    /** returns [function] in `invokeWithLayer` with the layer of [wrap] */
    public fun <R> withLayer(function: TlFunction<R>): TlFunction<R>
}

/** the `encrypted_message` of `auth.bindTempAuthKey`, see https://core.telegram.org/method/auth.bindTempAuthKey */
@InternalKtprotoApi
public object BindingMessages {
    /**
     * encrypts [inner] with the permanent key in the mtproto 1.0 way: `random:int128`, the
     * [messageId] of the request, seq_no 0 and the length, `msg_key` from SHA1, padding to 16 bytes
     */
    public fun encrypt(permanentKey: AuthKey, inner: BindAuthKeyInner, messageId: Long, random: RandomSource): ByteArray {
        val body = inner.toByteArray()
        val w = TlWriter(HEADER + body.size + 16)
        w.writeRaw(random.bytes(16))
        w.writeLong(messageId)
        w.writeInt(0)
        w.writeInt(body.size)
        w.writeRaw(body)
        val length = HEADER + body.size
        w.writeRaw(random.bytes((16 - length % 16) % 16))
        val plaintext = w.toByteArray()
        val msgKey = MtProtoKdf.messageKeyV1(plaintext, length)
        val (key, iv) = MtProtoKdf.aesKeyIvV1(permanentKey, msgKey, fromServer = false)
        val out = TlWriter(24 + plaintext.size)
        out.writeLong(permanentKey.id)
        out.writeRaw(msgKey)
        out.writeRaw(AesIge.encrypt(plaintext, key, iv))
        key.fill(0)
        iv.fill(0)
        return out.toByteArray()
    }

    private const val HEADER = 32
}
