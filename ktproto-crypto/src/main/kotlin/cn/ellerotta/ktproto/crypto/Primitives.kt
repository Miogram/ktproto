package cn.ellerotta.ktproto.crypto

import cn.ellerotta.ktproto.InternalKtprotoApi
import java.math.BigInteger
import java.security.MessageDigest
import java.security.SecureRandom

/** SHA-1 of the concatenation of [parts]. */
@InternalKtprotoApi
public fun sha1(vararg parts: ByteArray): ByteArray {
    val digest = MessageDigest.getInstance("SHA-1")
    for (part in parts) digest.update(part)
    return digest.digest()
}

/** SHA-256 of the concatenation of [parts]. */
@InternalKtprotoApi
public fun sha256(vararg parts: ByteArray): ByteArray {
    val digest = MessageDigest.getInstance("SHA-256")
    for (part in parts) digest.update(part)
    return digest.digest()
}

/**
 * Compares two arrays in time that depends only on their lengths, not on their contents.
 * Used for every hash and nonce check, as recommended by the
 * [security guidelines](https://core.telegram.org/mtproto/security_guidelines).
 */
@InternalKtprotoApi
public fun constantTimeEquals(a: ByteArray, b: ByteArray): Boolean {
    if (a.size != b.size) return false
    var diff = 0
    for (i in a.indices) diff = diff or (a[i].toInt() xor b[i].toInt())
    return diff == 0
}

/** XOR of two equally long arrays. */
@InternalKtprotoApi
public fun xor(a: ByteArray, b: ByteArray): ByteArray {
    require(a.size == b.size) { "length mismatch ${a.size} != ${b.size}" }
    return ByteArray(a.size) { (a[it].toInt() xor b[it].toInt()).toByte() }
}

/** Reads 8 bytes at [offset] as a little-endian long. */
@InternalKtprotoApi
public fun ByteArray.readLongLe(offset: Int = 0): Long {
    var value = 0L
    for (i in 7 downTo 0) value = (value shl 8) or (this[offset + i].toLong() and 0xFF)
    return value
}

/** Writes [value] as 8 little-endian bytes. */
@InternalKtprotoApi
public fun longToBytesLe(value: Long): ByteArray = ByteArray(8) { (value ushr (8 * it)).toByte() }

/** Interprets [bytes] as an unsigned big-endian integer. */
@InternalKtprotoApi
public fun unsignedBigInteger(bytes: ByteArray): BigInteger = BigInteger(1, bytes)

/**
 * Encodes a non-negative [value] as exactly [length] big-endian bytes, with leading zeros if
 * needed.
 */
@InternalKtprotoApi
public fun BigInteger.toFixedBytes(length: Int): ByteArray {
    require(signum() >= 0) { "negative value" }
    val raw = toByteArray()
    val start = if (raw.size > 1 && raw[0] == 0.toByte()) 1 else 0
    val size = raw.size - start
    require(size <= length) { "value needs $size bytes, more than $length" }
    val out = ByteArray(length)
    raw.copyInto(out, length - size, start, raw.size)
    return out
}

/** Minimal big-endian encoding of a non-negative [BigInteger] without a sign byte. */
@InternalKtprotoApi
public fun BigInteger.toUnsignedBytes(): ByteArray {
    val raw = toByteArray()
    return if (raw.size > 1 && raw[0] == 0.toByte()) raw.copyOfRange(1, raw.size) else raw
}

/**
 * Source of random bytes. The default is [SecureRandomSource]; tests inject deterministic
 * sources to replay documented exchanges.
 */
@InternalKtprotoApi
public fun interface RandomSource {
    /** Fills [bytes] with random data. */
    public fun nextBytes(bytes: ByteArray)

    /** Returns [count] random bytes. */
    public fun bytes(count: Int): ByteArray = ByteArray(count).also { nextBytes(it) }

    /** Returns a random long. */
    public fun nextLong(): Long = bytes(8).readLongLe()
}

/** [RandomSource] backed by [SecureRandom], as required for nonces and DH exponents. */
@InternalKtprotoApi
public class SecureRandomSource(private val random: SecureRandom = SecureRandom()) : RandomSource {
    override fun nextBytes(bytes: ByteArray) {
        random.nextBytes(bytes)
    }
}

/** Thrown when a cryptographic or protocol security check fails. */
public class SecurityCheckException(message: String) : RuntimeException(message)
