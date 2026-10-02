package cn.ellerotta.ktproto.transport

import cn.ellerotta.ktproto.InternalKtprotoApi
import cn.ellerotta.ktproto.crypto.AesCtr
import cn.ellerotta.ktproto.crypto.RandomSource
import cn.ellerotta.ktproto.crypto.sha256

/**
 * Transport obfuscation (https://core.telegram.org/mtproto/mtproto-transports#transport-obfuscation).
 *
 * A 64-byte random initialization payload carries the protocol tag at offset 56 (and, for
 * MTProxy, the DC id at offset 60). Bytes 8..40 and 40..56 of the payload are the encryption key
 * and IV, the same ranges of the reversed payload are the decryption key and IV. With a proxy
 * [secret] each key is `SHA256(key + secret)`. All traffic, starting with the payload itself, is
 * then encrypted with AES-256-CTR; only bytes 56..64 of the encrypted payload replace the plain
 * ones on the wire.
 */
@InternalKtprotoApi
public class ObfuscatedConnection private constructor(
    private val inner: Connection,
    private val encryptor: AesCtr,
    private val decryptor: AesCtr,
) : Connection {
    override suspend fun write(bytes: ByteArray) {
        inner.write(encryptor.process(bytes))
    }

    override suspend fun readExactly(count: Int): ByteArray = decryptor.process(inner.readExactly(count))

    override fun close() {
        inner.close()
    }

    public companion object {
        private val forbiddenFirstInts = setOf(
            0x44414548, // HEAD
            0x54534f50, // POST
            0x20544547, // GET
            0x4954504f, // OPTI
            0x02010316, // TLS handshake
            0xdddddddd.toInt(),
            0xeeeeeeee.toInt(),
        )

        /**
         * Generates the initialization payload for [protocolTag] (4 bytes, e.g. `0xefefefef` for
         * abridged), sends it and returns the obfuscated connection.
         *
         * @param dcId DC id encoded at offset 60 (only needed by MTProxy); 0 leaves random bytes.
         * @param secret 16-byte MTProxy secret, or null for direct connections.
         */
        public suspend fun open(
            inner: Connection,
            protocolTag: ByteArray,
            random: RandomSource,
            dcId: Int = 0,
            secret: ByteArray? = null,
        ): ObfuscatedConnection {
            require(protocolTag.size == 4) { "protocol tag must be 4 bytes" }
            val init = generateInit(protocolTag, random, dcId)
            val (encryptor, decryptor) = ciphers(init, secret)
            val encrypted = encryptor.process(init)
            val wire = init.copyOfRange(0, 56) + encrypted.copyOfRange(56, 64)
            inner.write(wire)
            return ObfuscatedConnection(inner, encryptor, decryptor)
        }

        /**
         * Server side: reads the 64-byte initialization payload from [inner] and returns the
         * deobfuscated connection plus the protocol tag. Used by the in-process test server.
         */
        public suspend fun accept(inner: Connection, secret: ByteArray? = null): Pair<ObfuscatedConnection, ByteArray> {
            val init = inner.readExactly(64)
            // The server decrypts with the client's encryption key (offsets of the plain payload).
            val (clientEncrypt, clientDecrypt) = ciphers(init, secret)
            val decryptedInit = clientEncrypt.process(init)
            val tag = decryptedInit.copyOfRange(56, 60)
            return ObfuscatedConnection(inner, encryptor = clientDecrypt, decryptor = clientEncrypt) to tag
        }

        internal fun generateInit(protocolTag: ByteArray, random: RandomSource, dcId: Int): ByteArray {
            while (true) {
                val init = random.bytes(64)
                if (init[0] == 0xef.toByte()) continue
                if (readIntLe(init) in forbiddenFirstInts) continue
                if (readIntLe(init, 4) == 0) continue
                protocolTag.copyInto(init, 56)
                if (dcId != 0) {
                    init[60] = dcId.toByte()
                    init[61] = (dcId shr 8).toByte()
                }
                return init
            }
        }

        /**
         * Returns (encryptor, decryptor) for the client. The server uses the same pair the other
         * way round. Only bytes 8..56 of [init] are used, which are sent in clear.
         */
        private fun ciphers(init: ByteArray, secret: ByteArray?): Pair<AesCtr, AesCtr> {
            val reversed = init.reversedArray()
            var encryptKey = init.copyOfRange(8, 40)
            val encryptIv = init.copyOfRange(40, 56)
            var decryptKey = reversed.copyOfRange(8, 40)
            val decryptIv = reversed.copyOfRange(40, 56)
            if (secret != null) {
                val s = if (secret.size == 17) secret.copyOfRange(1, 17) else secret
                encryptKey = sha256(encryptKey, s)
                decryptKey = sha256(decryptKey, s)
            }
            return AesCtr(encryptKey, encryptIv) to AesCtr(decryptKey, decryptIv)
        }
    }
}
