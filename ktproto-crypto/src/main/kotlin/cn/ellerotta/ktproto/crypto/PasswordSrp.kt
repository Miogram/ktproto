package cn.ellerotta.ktproto.crypto

import cn.ellerotta.ktproto.InternalKtprotoApi
import java.math.BigInteger
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** `A` and `M1` for `inputCheckPasswordSRP`, 256 and 32 bytes */
@InternalKtprotoApi
public class SrpAnswer(public val a: ByteArray, public val m1: ByteArray)

/** a new password's `salt1` (the server's plus 32 random bytes) and its verifier, for `new_algo` and `new_password_hash` */
@InternalKtprotoApi
public class SrpNewPassword(public val salt1: ByteArray, public val verifier: ByteArray)

/**
 * 2fa password check with srp 6a, algorithm
 * `passwordKdfAlgoSHA256SHA256PBKDF2HMACSHA512iter100000SHA256ModPow`
 * see https://core.telegram.org/api/srp
 */
@InternalKtprotoApi
public object PasswordSrp {
    private const val SIZE = 256
    private const val ITERATIONS = 100_000
    private const val MAX_TRIES = 16
    // https://core.telegram.org/api/srp#setting-a-new-2fa-password: the client adds 32 random bytes to salt1
    private const val SALT1_EXTRA = 32
    // shiftLeft, not BigInteger.TWO: android has TWO only from api 33
    private val GAP = BigInteger.ONE.shiftLeft(2048 - 64)

    /** `x = PH2(password, salt1, salt2)`, 32 bytes */
    public fun passwordHash(password: ByteArray, salt1: ByteArray, salt2: ByteArray): ByteArray {
        val inner = sh(password, salt1)
        val ph1 = sh(inner, salt2)
        val slow = pbkdf2Sha512(ph1, salt1, ITERATIONS)
        val x = sh(slow, salt2)
        for (part in arrayOf(inner, ph1, slow)) part.fill(0)
        return x
    }

    /**
     * `v = g^x mod p`, 256 bytes: what the server stores, and `new_password_hash` when setting a password; the
     * caller must extend the server's `salt1` by 32 random bytes before hashing, as [newPassword] does
     */
    public fun verifier(passwordHash: ByteArray, g: Int, p: ByteArray): ByteArray {
        val prime = unsignedBigInteger(p)
        return BigInteger.valueOf(g.toLong()).modPow(unsignedBigInteger(passwordHash), prime).toFixedBytes(SIZE)
    }

    /**
     * the `salt1` and verifier of a new password for the server's `new_algo`: `salt1` gets 32 random bytes
     * appended, p and g are checked first ([SecurityCheckException] if unsafe)
     * see https://core.telegram.org/api/srp#setting-a-new-2fa-password
     */
    public fun newPassword(
        password: ByteArray,
        salt1: ByteArray,
        salt2: ByteArray,
        g: Int,
        p: ByteArray,
        random: RandomSource = SecureRandomSource(),
    ): SrpNewPassword {
        DhChecks.checkDhParams(g, unsignedBigInteger(p))
        val newSalt1 = salt1 + random.bytes(SALT1_EXTRA)
        val x = passwordHash(password, newSalt1, salt2)
        val v = verifier(x, g, p)
        x.fill(0)
        return SrpNewPassword(newSalt1, v)
    }

    /** `k = H(p | g)` */
    public fun multiplier(g: Int, p: ByteArray): BigInteger =
        unsignedBigInteger(sha256(pad(unsignedBigInteger(p)), pad(BigInteger.valueOf(g.toLong()))))

    /** `M1 = H(H(p) xor H(g) | H(salt1) | H(salt2) | g_a | g_b | k_a)` with every number padded to 256 bytes */
    public fun proof(g: Int, p: ByteArray, salt1: ByteArray, salt2: ByteArray, gA: ByteArray, gB: ByteArray, s: BigInteger): ByteArray {
        val pHash = sha256(pad(unsignedBigInteger(p)))
        val gHash = sha256(pad(BigInteger.valueOf(g.toLong())))
        val kA = pad(s)
        val kAHash = sha256(kA)
        val m1 = sha256(xor(pHash, gHash), sha256(salt1), sha256(salt2), gA, gB, kAHash)
        kA.fill(0)
        kAHash.fill(0)
        return m1
    }

    /** `u = H(g_a | g_b)` */
    public fun scrambler(gA: ByteArray, gB: ByteArray): BigInteger = unsignedBigInteger(sha256(gA, gB))

    /**
     * computes `A` and `M1` for [password] (utf-8 bytes) against the server's `srp_B`; checks p, g and
     * `srp_B` first and throws [SecurityCheckException] if they are unsafe
     */
    public fun check(
        password: ByteArray,
        salt1: ByteArray,
        salt2: ByteArray,
        g: Int,
        p: ByteArray,
        srpB: ByteArray,
        random: RandomSource,
    ): SrpAnswer {
        val x = passwordHash(password, salt1, salt2)
        try {
            return checkWithHash(x, salt1, salt2, g, p, srpB, random)
        } finally {
            x.fill(0)
        }
    }

    /** [check] with a precomputed `x` from [passwordHash] */
    public fun checkWithHash(
        passwordHash: ByteArray,
        salt1: ByteArray,
        salt2: ByteArray,
        g: Int,
        p: ByteArray,
        srpB: ByteArray,
        random: RandomSource,
    ): SrpAnswer {
        val prime = unsignedBigInteger(p)
        DhChecks.checkDhParams(g, prime)
        val generator = BigInteger.valueOf(g.toLong())
        val gB = unsignedBigInteger(srpB)
        if (gB.signum() <= 0 || gB >= prime) throw SecurityCheckException("srp_B is out of range (0, p)")
        val gBBytes = pad(gB)
        val x = unsignedBigInteger(passwordHash)
        val kv = multiplier(g, p).multiply(generator.modPow(x, prime)).mod(prime)
        val t = gB.subtract(kv).mod(prime)
        if (!isGood(t, prime)) throw SecurityCheckException("srp_B - k*v is out of range")
        repeat(MAX_TRIES) {
            val aBytes = random.bytes(SIZE)
            val a = unsignedBigInteger(aBytes)
            aBytes.fill(0)
            val gA = generator.modPow(a, prime)
            if (!isGood(gA, prime)) return@repeat
            val gABytes = pad(gA)
            val u = scrambler(gABytes, gBBytes)
            if (u.signum() == 0) return@repeat
            val s = t.modPow(a.add(u.multiply(x)), prime)
            return SrpAnswer(gABytes, proof(g, p, salt1, salt2, gABytes, gBBytes, s))
        }
        throw SecurityCheckException("no usable random a after $MAX_TRIES tries")
    }

    private fun isGood(value: BigInteger, prime: BigInteger): Boolean = value >= GAP && value <= prime.subtract(GAP)

    private fun pad(value: BigInteger): ByteArray = value.toFixedBytes(SIZE)

    private fun sh(data: ByteArray, salt: ByteArray): ByteArray = sha256(salt, data, salt)

    /** pbkdf2 with hmac-sha512, one 64 byte block */
    internal fun pbkdf2Sha512(password: ByteArray, salt: ByteArray, iterations: Int): ByteArray {
        val mac = Mac.getInstance("HmacSHA512")
        mac.init(SecretKeySpec(password, "HmacSHA512"))
        mac.update(salt)
        // one block for every round, zeroed at the end
        val block = mac.doFinal(byteArrayOf(0, 0, 0, 1))
        val out = block.copyOf()
        repeat(iterations - 1) {
            mac.update(block)
            mac.doFinal(block, 0)
            for (i in out.indices) out[i] = (out[i].toInt() xor block[i].toInt()).toByte()
        }
        block.fill(0)
        return out
    }
}
