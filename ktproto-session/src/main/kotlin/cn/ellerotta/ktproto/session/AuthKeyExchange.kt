package cn.ellerotta.ktproto.session

import cn.ellerotta.ktproto.InternalKtprotoApi
import cn.ellerotta.ktproto.crypto.AesIge
import cn.ellerotta.ktproto.crypto.AuthKey
import cn.ellerotta.ktproto.crypto.DhChecks
import cn.ellerotta.ktproto.crypto.MtProtoKdf
import cn.ellerotta.ktproto.crypto.PqFactorization
import cn.ellerotta.ktproto.crypto.RandomSource
import cn.ellerotta.ktproto.crypto.RsaPublicKey
import cn.ellerotta.ktproto.crypto.SecurityCheckException
import cn.ellerotta.ktproto.crypto.constantTimeEquals
import cn.ellerotta.ktproto.crypto.rsaPad
import cn.ellerotta.ktproto.crypto.sha1
import cn.ellerotta.ktproto.crypto.toFixedBytes
import cn.ellerotta.ktproto.crypto.toUnsignedBytes
import cn.ellerotta.ktproto.crypto.unsignedBigInteger
import cn.ellerotta.ktproto.mtproto.functions.ReqDHParams
import cn.ellerotta.ktproto.mtproto.functions.ReqPqMulti
import cn.ellerotta.ktproto.mtproto.functions.SetClientDHParams
import cn.ellerotta.ktproto.mtproto.types.ClientDHInnerData
import cn.ellerotta.ktproto.mtproto.types.DhGenFail
import cn.ellerotta.ktproto.mtproto.types.DhGenOk
import cn.ellerotta.ktproto.mtproto.types.DhGenRetry
import cn.ellerotta.ktproto.mtproto.types.PQInnerDataDc
import cn.ellerotta.ktproto.mtproto.types.PQInnerDataTempDc
import cn.ellerotta.ktproto.mtproto.types.ResPQ
import cn.ellerotta.ktproto.mtproto.types.ServerDHInnerData
import cn.ellerotta.ktproto.mtproto.types.ServerDHParamsOk
import cn.ellerotta.ktproto.mtproto.types.TypeSetClientDHParamsAnswer
import cn.ellerotta.ktproto.tl.TlDecodeException
import cn.ellerotta.ktproto.tl.TlDecoder
import cn.ellerotta.ktproto.tl.TlObject
import cn.ellerotta.ktproto.tl.TlReader
import cn.ellerotta.ktproto.tl.toByteArray
import cn.ellerotta.ktproto.transport.MtProtoTransport
import cn.ellerotta.ktproto.transport.TransportPacket
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout
import java.math.BigInteger

/**
 * Result of a successful auth key exchange.
 *
 * @property authKey the negotiated 2048-bit key.
 * @property serverSalt the first server salt (`new_nonce[0..8] xor server_nonce[0..8]`).
 * @property timeOffsetMillis server time minus local time, from `server_time`.
 */
public class AuthKeyResult(
    public val authKey: AuthKey,
    public val serverSalt: Long,
    public val timeOffsetMillis: Long,
)

/** Progress events of the auth key exchange, for logging. */
public fun interface HandshakeListener {
    /** Called with a short description of each step. */
    public fun onStep(step: String)
}

/**
 * Client side of the auth key exchange (https://core.telegram.org/mtproto/auth_key) over plain
 * MTProto messages.
 *
 * All checks of https://core.telegram.org/mtproto/security_guidelines are done: nonce and
 * server_nonce are compared in every answer, the server key fingerprint must be known, the
 * SHA-1 of the decrypted answer is verified, `dh_prime` and `g` are validated, `g_a` and `g_b`
 * must be in range, and the new_nonce hash of the final answer is compared in constant time.
 *
 * @param expiresIn when set, a temporary key (`p_q_inner_data_temp_dc`) valid for that many
 *   seconds is created, for Perfect Forward Secrecy.
 */
@InternalKtprotoApi
public class AuthKeyExchange(
    private val transport: MtProtoTransport,
    private val serverKeys: List<RsaPublicKey>,
    private val handshakeDcId: Int,
    private val random: RandomSource,
    private val messageIds: MessageIdGenerator,
    private val stepTimeoutMillis: Long = 15_000,
    private val expiresIn: Int? = null,
    private val listener: HandshakeListener = HandshakeListener { },
) {
    /** Runs the exchange. */
    public suspend fun run(): AuthKeyResult {
        try {
            return exchange()
        } catch (e: SecurityCheckException) {
            throw AuthKeyExchangeException("security check failed: ${e.message}", e)
        } catch (e: TlDecodeException) {
            throw AuthKeyExchangeException("malformed answer: ${e.message}", e)
        } catch (e: TimeoutCancellationException) {
            throw AuthKeyExchangeException("timed out waiting for the server", e)
        }
    }

    private suspend fun exchange(): AuthKeyResult {
        // 1-2. req_pq_multi -> resPQ
        val nonce = random.bytes(16)
        listener.onStep("req_pq_multi")
        val resPq = call(ReqPqMulti(nonce), ResPQ)
        checkSame(nonce, resPq.nonce, "nonce")
        val serverNonce = resPq.serverNonce
        val key = serverKeys.firstOrNull { it.fingerprint in resPq.serverPublicKeyFingerprints }
            ?: throw AuthKeyExchangeException("no known server key among ${resPq.serverPublicKeyFingerprints}")
        listener.onStep("resPQ: key ${key.fingerprint.toULong().toString(16)}")

        // 3. proof of work
        val factors = PqFactorization.factorize(resPq.pq)
        val p = BigInteger.valueOf(factors.p).toUnsignedBytes()
        val q = BigInteger.valueOf(factors.q).toUnsignedBytes()

        // 4-5. req_DH_params with RSA_PAD(p_q_inner_data)
        val newNonce = random.bytes(32)
        val inner: TlObject = if (expiresIn == null) {
            PQInnerDataDc(resPq.pq, p, q, nonce, serverNonce, newNonce, handshakeDcId)
        } else {
            PQInnerDataTempDc(resPq.pq, p, q, nonce, serverNonce, newNonce, handshakeDcId, expiresIn)
        }
        val encrypted = rsaPad(inner.toByteArray(), key, random)
        listener.onStep("req_DH_params")
        val dhParams = call(ReqDHParams(nonce, serverNonce, p, q, key.fingerprint, encrypted), ServerDHParamsOk)
        checkSame(nonce, dhParams.nonce, "nonce")
        checkSame(serverNonce, dhParams.serverNonce, "server_nonce")

        // 6. decrypt and verify server_DH_inner_data
        val (tmpKey, tmpIv) = MtProtoKdf.handshakeKeyIv(newNonce, serverNonce)
        val answer = dhParams.encryptedAnswer
        if (answer.isEmpty() || answer.size % 16 != 0) throw AuthKeyExchangeException("bad encrypted_answer length")
        val answerWithHash = AesIge.decrypt(answer, tmpKey, tmpIv)
        val reader = TlReader(answerWithHash, 20)
        val dhInner = ServerDHInnerData.decode(reader)
        val answerEnd = reader.position
        if (answerWithHash.size - answerEnd >= 16) throw AuthKeyExchangeException("too much padding in encrypted_answer")
        checkSame(sha1(answerWithHash.copyOfRange(20, answerEnd)), answerWithHash.copyOfRange(0, 20), "answer hash")
        checkSame(nonce, dhInner.nonce, "nonce")
        checkSame(serverNonce, dhInner.serverNonce, "server_nonce")
        val dhPrime = unsignedBigInteger(dhInner.dhPrime)
        val g = BigInteger.valueOf(dhInner.g.toLong())
        // checkDhParams only accepts g in 2..7, so 1 < g < dh_prime - 1 holds as well.
        DhChecks.checkDhParams(dhInner.g, dhPrime)
        val gA = unsignedBigInteger(dhInner.gA)
        DhChecks.checkPublicValue(gA, dhPrime, "g_a")
        messageIds.syncWithServerTime(dhInner.serverTime.toLong() and 0xFFFFFFFFL)
        listener.onStep("server_DH_params_ok: g=${dhInner.g}, dh_prime checked")

        // 7-9. set_client_DH_params, retried on dh_gen_retry
        var retryId = 0L
        repeat(MAX_RETRIES) {
            val b = unsignedBigInteger(random.bytes(256))
            val gB = g.modPow(b, dhPrime)
            DhChecks.checkPublicValue(gB, dhPrime, "g_b")
            val clientInner = ClientDHInnerData(nonce, serverNonce, retryId, gB.toUnsignedBytes()).toByteArray()
            val withHash = sha1(clientInner) + clientInner
            val padded = withHash + random.bytes((16 - withHash.size % 16) % 16)
            val encryptedData = AesIge.encrypt(padded, tmpKey, tmpIv)
            listener.onStep("set_client_DH_params (retry_id=$retryId)")
            val result = call(SetClientDHParams(nonce, serverNonce, encryptedData), TypeSetClientDHParamsAnswer)
            val authKey = AuthKey(gA.modPow(b, dhPrime).toFixedBytes(256))
            when (result) {
                is DhGenOk -> {
                    checkSame(nonce, result.nonce, "nonce")
                    checkSame(serverNonce, result.serverNonce, "server_nonce")
                    checkSame(MtProtoKdf.newNonceHash(newNonce, 1, authKey), result.newNonceHash1, "new_nonce_hash1")
                    listener.onStep("dh_gen_ok: auth_key_id ${authKey.id.toULong().toString(16)}")
                    return AuthKeyResult(
                        authKey = authKey,
                        serverSalt = MtProtoKdf.initialServerSalt(newNonce, serverNonce),
                        timeOffsetMillis = messageIds.timeOffsetMillis,
                    )
                }
                is DhGenRetry -> {
                    checkSame(nonce, result.nonce, "nonce")
                    checkSame(serverNonce, result.serverNonce, "server_nonce")
                    checkSame(MtProtoKdf.newNonceHash(newNonce, 2, authKey), result.newNonceHash2, "new_nonce_hash2")
                    listener.onStep("dh_gen_retry")
                    retryId = authKey.auxHash
                }
                is DhGenFail -> {
                    checkSame(nonce, result.nonce, "nonce")
                    checkSame(serverNonce, result.serverNonce, "server_nonce")
                    checkSame(MtProtoKdf.newNonceHash(newNonce, 3, authKey), result.newNonceHash3, "new_nonce_hash3")
                    throw AuthKeyExchangeException("server answered dh_gen_fail")
                }
            }
        }
        throw AuthKeyExchangeException("too many dh_gen_retry answers")
    }

    private fun checkSame(expected: ByteArray, actual: ByteArray, name: String) {
        if (!constantTimeEquals(expected, actual)) throw SecurityCheckException("$name mismatch")
    }

    private suspend fun <T> call(request: TlObject, decoder: TlDecoder<T>): T {
        val message = PlainMessage(messageIds.next(), request.toByteArray())
        transport.send(message.encode())
        return withTimeout(stepTimeoutMillis) { receive(decoder) }
    }

    private suspend fun <T> receive(decoder: TlDecoder<T>): T {
        while (true) {
            when (val packet = transport.receive()) {
                is TransportPacket.QuickAck -> continue
                is TransportPacket.Error -> throw TransportErrorException(-packet.code)
                is TransportPacket.Payload -> {
                    val plain = PlainMessage.decode(packet.bytes)
                    val r = TlReader(plain.body)
                    val value = decoder.decode(r)
                    if (r.remaining != 0) throw AuthKeyExchangeException("trailing bytes in answer")
                    return value
                }
            }
        }
    }

    private companion object {
        const val MAX_RETRIES = 5
    }
}
