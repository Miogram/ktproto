package cn.ellerotta.ktproto.transport

import cn.ellerotta.ktproto.crypto.RandomSource
import cn.ellerotta.ktproto.crypto.constantTimeEquals
import java.math.BigInteger
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * the fake tls of mtproxy `ee` secrets: a tls 1.3 client hello signed with the secret's key, the
 * server's answer checked against it, then every byte inside tls application data records. built
 * like telegram android's (`TLSHello.cpp`, `ConnectionSocket.cpp` in DrKLO/Telegram's `tgnet`)
 */
internal class FakeTlsConnection private constructor(private val inner: Connection) : Connection {
    private var first = true
    private var record = EMPTY
    private var position = 0

    override suspend fun write(bytes: ByteArray) {
        val chunks = (bytes.size + MAX_RECORD - 1) / MAX_RECORD
        val prefix = if (first) CHANGE_CIPHER_SPEC.size else 0
        val out = ByteArray(prefix + chunks * 5 + bytes.size)
        if (first) CHANGE_CIPHER_SPEC.copyInto(out)
        first = false
        var at = prefix
        var from = 0
        while (from < bytes.size) {
            val size = minOf(MAX_RECORD, bytes.size - from)
            APPLICATION_DATA.copyInto(out, at)
            out[at + 3] = (size shr 8).toByte()
            out[at + 4] = size.toByte()
            bytes.copyInto(out, at + 5, from, from + size)
            at += 5 + size
            from += size
        }
        inner.write(out)
    }

    // grows like readGrowing: the count comes from a frame header the proxy or the path can forge
    override suspend fun readExactly(count: Int): ByteArray {
        var out = growingBuffer(count)
        var filled = 0
        while (filled < count) {
            if (position == record.size) {
                val header = inner.readExactly(5)
                if (!header.startsWith(APPLICATION_DATA)) throw TransportClosedException("not a tls application data record")
                record = inner.readExactly(length(header, 3))
                position = 0
            }
            if (filled == out.size) out = out.grownFor(count)
            val take = minOf(out.size - filled, record.size - position)
            record.copyInto(out, filled, position, position + take)
            position += take
            filled += take
        }
        return out
    }

    override val bytesRead: Long get() = inner.bytesRead

    override fun close() = inner.close()

    companion object {
        /** sends the client hello for [domain] signed with [key] over [inner] and checks the server's answer */
        suspend fun open(inner: Connection, key: ByteArray, domain: String, random: RandomSource, unixTime: Int): FakeTlsConnection {
            val hello = clientHello(domain, random)
            val digest = hmac(key, hello)
            // the last four bytes carry the time, little-endian like telegram's
            for (i in 0 until 4) digest[28 + i] = (digest[28 + i].toInt() xor (unixTime shr (8 * i))).toByte()
            digest.copyInto(hello, RANDOM_OFFSET)
            inner.write(hello)

            val handshake = inner.readExactly(5)
            if (!handshake.startsWith(SERVER_HELLO)) throw TransportClosedException("not a tls server hello")
            val serverHello = inner.readExactly(length(handshake, 3))
            val middle = inner.readExactly(11)
            if (!middle.startsWith(CHANGE_CIPHER_SPEC + APPLICATION_DATA)) throw TransportClosedException("unexpected tls records after the server hello")
            val extra = inner.readExactly(length(middle, 9))
            val answer = handshake + serverHello + middle + extra
            if (answer.size < RANDOM_OFFSET + 32) throw TransportClosedException("tls server hello too short")
            val signed = answer.copyOfRange(RANDOM_OFFSET, RANDOM_OFFSET + 32)
            answer.fill(0, RANDOM_OFFSET, RANDOM_OFFSET + 32)
            if (!constantTimeEquals(signed, hmac(key, digest + answer))) throw TransportClosedException("the proxy's tls answer does not match the secret")
            return FakeTlsConnection(inner)
        }

        /** hmac-sha256 of [data] with [key] */
        internal fun hmac(key: ByteArray, data: ByteArray): ByteArray {
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(key, "HmacSHA256"))
            return mac.doFinal(data)
        }

        /** the client hello telegram android sends (`TLSHello::getDefault`), its random field zero */
        internal fun clientHello(domain: String, random: RandomSource): ByteArray {
            val grease = greaseValues(random)
            val name = domain.toByteArray(Charsets.UTF_8).let { if (it.size > 253) it.copyOf(253) else it }
            val extensions = listOf<HelloWriter.() -> Unit>(
                { bytes(0x00, 0x00); scope { scope { bytes(0x00); scope { raw(name) } } } },
                { bytes(0x00, 0x05, 0x00, 0x05, 0x01, 0x00, 0x00, 0x00, 0x00) },
                { bytes(0x00, 0x0a, 0x00, 0x0c, 0x00, 0x0a); grease(grease, 4); bytes(0x11, 0xec, 0x00, 0x1d, 0x00, 0x17, 0x00, 0x18) },
                { bytes(0x00, 0x0b, 0x00, 0x02, 0x01, 0x00) },
                {
                    bytes(
                        0x00, 0x0d, 0x00, 0x18, 0x00, 0x16, 0x09, 0x04, 0x09, 0x05, 0x09, 0x06, 0x04, 0x03, 0x08, 0x04,
                        0x04, 0x01, 0x05, 0x03, 0x08, 0x05, 0x05, 0x01, 0x08, 0x06, 0x06, 0x01,
                    )
                },
                { bytes(0x00, 0x10, 0x00, 0x0e, 0x00, 0x0c, 0x02, 0x68, 0x32, 0x08, 0x68, 0x74, 0x74, 0x70, 0x2f, 0x31, 0x2e, 0x31) },
                { bytes(0x00, 0x12, 0x00, 0x00) },
                { bytes(0x00, 0x17, 0x00, 0x00) },
                { bytes(0x00, 0x1b, 0x00, 0x03, 0x02, 0x00, 0x02) },
                { bytes(0x00, 0x23, 0x00, 0x00) },
                { bytes(0x00, 0x2b, 0x00, 0x07, 0x06); grease(grease, 6); bytes(0x03, 0x04, 0x03, 0x03) },
                { bytes(0x00, 0x2d, 0x00, 0x02, 0x01, 0x01) },
                {
                    bytes(0x00, 0x33, 0x04, 0xef, 0x04, 0xed)
                    grease(grease, 4)
                    bytes(0x00, 0x01, 0x00, 0x11, 0xec, 0x04, 0xc0)
                    raw(mlKem768Key(random))
                    raw(x25519Key(random))
                    bytes(0x00, 0x1d, 0x00, 0x20)
                    raw(x25519Key(random))
                },
                { bytes(0x44, 0xcd, 0x00, 0x05, 0x00, 0x03, 0x02, 0x68, 0x32) },
                {
                    bytes(0xfe, 0x0d)
                    scope {
                        bytes(0x00, 0x00, 0x01, 0x00, 0x01)
                        raw(random.bytes(1))
                        bytes(0x00, 0x20)
                        raw(x25519Key(random))
                        scope { raw(random.bytes(ECH_LENGTHS[random.bytes(1)[0].toInt() and 3])) }
                    }
                },
                { bytes(0xff, 0x01, 0x00, 0x01, 0x00) },
            )
            val w = HelloWriter()
            w.bytes(0x16, 0x03, 0x01)
            w.scope {
                bytes(0x01, 0x00)
                scope {
                    bytes(0x03, 0x03)
                    raw(ByteArray(32))
                    bytes(0x20)
                    raw(random.bytes(32))
                    bytes(0x00, 0x20)
                    grease(grease, 0)
                    bytes(
                        0x13, 0x01, 0x13, 0x02, 0x13, 0x03, 0xc0, 0x2b, 0xc0, 0x2f, 0xc0, 0x2c, 0xc0, 0x30, 0xcc, 0xa9,
                        0xcc, 0xa8, 0xc0, 0x13, 0xc0, 0x14, 0x00, 0x9c, 0x00, 0x9d, 0x00, 0x2f, 0x00, 0x35, 0x01, 0x00,
                    )
                    scope {
                        grease(grease, 2)
                        bytes(0x00, 0x00)
                        for (extension in shuffled(extensions, random)) extension()
                        grease(grease, 3)
                        bytes(0x00, 0x01, 0x00)
                        // padding to 517 bytes, only for hellos shorter than that (the key share makes this one longer)
                        val length = size
                        if (length <= 513) {
                            bytes(0x00, 0x15)
                            scope { raw(ByteArray(513 - length)) }
                        }
                    }
                }
            }
            return w.toByteArray()
        }

        // the order of the extensions changes with every hello, like chrome's
        private fun <T> shuffled(list: List<T>, random: RandomSource): List<T> {
            val out = list.toMutableList()
            for (i in 0 until out.size - 1) {
                val j = i + ((random.nextLong() ushr 1) % (out.size - i)).toInt()
                if (i != j) out[i] = out[j].also { out[j] = out[i] }
            }
            return out
        }

        private fun greaseValues(random: RandomSource): ByteArray {
            val grease = random.bytes(GREASE_COUNT)
            for (i in grease.indices) grease[i] = ((grease[i].toInt() and 0xf0) + 0x0a).toByte()
            for (i in 1 until GREASE_COUNT step 2) if (grease[i] == grease[i - 1]) grease[i] = (grease[i].toInt() xor 0x10).toByte()
            return grease
        }

        /** a random ml-kem-768 public key's shape: 384 pairs of 12 bit values below q, then 32 random bytes */
        private fun mlKem768Key(random: RandomSource): ByteArray {
            val key = ByteArray(ML_KEM_KEY_SIZE)
            val values = random.bytes(ML_KEM_N * 2 * 4)
            fun value(index: Int): Int {
                val raw = (values[index * 4].toLong() and 0xff) or ((values[index * 4 + 1].toLong() and 0xff) shl 8) or
                    ((values[index * 4 + 2].toLong() and 0xff) shl 16) or ((values[index * 4 + 3].toLong() and 0xff) shl 24)
                return (raw % ML_KEM_Q).toInt()
            }
            for (i in 0 until ML_KEM_N) {
                val a = value(i * 2)
                val b = value(i * 2 + 1)
                key[i * 3] = a.toByte()
                key[i * 3 + 1] = ((a shr 8) or ((b and 0x0f) shl 4)).toByte()
                key[i * 3 + 2] = (b shr 4).toByte()
            }
            random.bytes(32).copyInto(key, ML_KEM_N * 3)
            return key
        }

        /** a random point of curve25519 that is a valid x25519 public key, little-endian (`generate_public_key`) */
        internal fun x25519Key(random: RandomSource): ByteArray {
            var x: BigInteger
            while (true) {
                val bytes = random.bytes(32)
                bytes[31] = (bytes[31].toInt() and 127).toByte()
                x = BigInteger(1, bytes).pow(2).mod(P)
                if (y2(x).modPow(HALF, P) == BigInteger.ONE) break
            }
            repeat(3) { x = doubleX(x) }
            val big = x.toByteArray().let { if (it.size > 32) it.copyOfRange(it.size - 32, it.size) else it }
            val out = ByteArray(32)
            big.copyInto(out, 32 - big.size)
            out.reverse()
            return out
        }

        // y^2 = x^3 + 486662 x^2 + x
        private fun y2(x: BigInteger): BigInteger = x.add(A).multiply(x).add(BigInteger.ONE).multiply(x).mod(P)

        // the x of the point doubled: (x^2 - 1)^2 / (4 y^2)
        private fun doubleX(x: BigInteger): BigInteger {
            val denominator = y2(x).multiply(FOUR).mod(P).modInverse(P)
            val numerator = x.multiply(x).subtract(BigInteger.ONE).pow(2).mod(P)
            return numerator.multiply(denominator).mod(P)
        }

        private fun length(header: ByteArray, at: Int): Int = ((header[at].toInt() and 0xff) shl 8) or (header[at + 1].toInt() and 0xff)

        private fun ByteArray.startsWith(prefix: ByteArray): Boolean = size >= prefix.size && prefix.indices.all { this[it] == prefix[it] }

        /** where the hello's and the server hello's 32 byte random field starts */
        internal const val RANDOM_OFFSET = 11

        private const val MAX_RECORD = 2878
        private const val GREASE_COUNT = 8
        private const val ML_KEM_N = 384
        private const val ML_KEM_Q = 3329L
        private const val ML_KEM_KEY_SIZE = 1184
        private val ECH_LENGTHS = intArrayOf(144, 176, 208, 240)
        private val EMPTY = ByteArray(0)
        private val SERVER_HELLO = byteArrayOf(0x16, 0x03, 0x03)
        private val CHANGE_CIPHER_SPEC = byteArrayOf(0x14, 0x03, 0x03, 0x00, 0x01, 0x01)
        private val APPLICATION_DATA = byteArrayOf(0x17, 0x03, 0x03)
        private val P = BigInteger("7fffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffed", 16)
        private val HALF = BigInteger("3ffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff6", 16)
        private val A = BigInteger.valueOf(486662)
        private val FOUR = BigInteger.valueOf(4)
    }
}

/** bytes with two byte big-endian lengths in front of nested scopes */
private class HelloWriter {
    private var buffer = ByteArray(2048)

    var size = 0
        private set

    fun bytes(vararg values: Int) {
        ensure(values.size)
        for (value in values) buffer[size++] = value.toByte()
    }

    fun raw(values: ByteArray) {
        ensure(values.size)
        values.copyInto(buffer, size)
        size += values.size
    }

    fun grease(grease: ByteArray, seed: Int) = bytes(grease[seed].toInt(), grease[seed].toInt())

    fun scope(body: HelloWriter.() -> Unit) {
        val start = size
        bytes(0, 0)
        body()
        val length = size - start - 2
        buffer[start] = (length shr 8).toByte()
        buffer[start + 1] = length.toByte()
    }

    fun toByteArray(): ByteArray = buffer.copyOf(size)

    private fun ensure(more: Int) {
        if (size + more > buffer.size) buffer = buffer.copyOf(maxOf(buffer.size * 2, size + more))
    }
}
