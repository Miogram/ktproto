package cn.ellerotta.ktproto.crypto

import java.math.BigInteger
import java.security.SecureRandom
import java.util.Random

/** rounds of [millerRabin] for the dh primes: a composite passes all of them with probability at most 4^-64 */
internal const val MILLER_RABIN_ROUNDS: Int = 64

private val secureRandom by lazy { SecureRandom() }

// not BigInteger.TWO: android has it only from api 33
private val TWO = BigInteger.valueOf(2)

private val SMALL_PRIMES = intArrayOf(
    2, 3, 5, 7, 11, 13, 17, 19, 23, 29, 31, 37, 41, 43, 47, 53, 59, 61, 67, 71, 73, 79, 83, 89, 97,
).map { BigInteger.valueOf(it.toLong()) }

/**
 * miller-rabin with [rounds] bases drawn uniformly from `2..n-2` by [random]. `BigInteger.isProbablePrime`
 * runs 2 rounds on numbers of 1024 bits and more whatever certainty is asked (plus a lucas test), with
 * bases from `ThreadLocalRandom`; here the rounds and the source of the bases are fixed, so a server
 * cannot pick a composite for bases it can predict
 * see https://core.telegram.org/mtproto/security_guidelines#diffie-hellman-key-exchange
 */
internal fun millerRabin(n: BigInteger, rounds: Int = MILLER_RABIN_ROUNDS, random: Random = secureRandom): Boolean {
    require(rounds > 0) { "rounds must be positive" }
    if (n.signum() <= 0 || n == BigInteger.ONE) return false
    for (p in SMALL_PRIMES) {
        if (n == p) return true
        if (n.mod(p).signum() == 0) return false
    }
    val nMinusOne = n.subtract(BigInteger.ONE)
    val s = nMinusOne.lowestSetBit
    val d = nMinusOne.shiftRight(s)
    val nMinusThree = n.subtract(BigInteger.valueOf(3))
    repeat(rounds) {
        // a uniform in 2..n-2 by rejection
        var a: BigInteger
        do {
            a = BigInteger(n.bitLength(), random)
        } while (a > nMinusThree)
        a = a.add(TWO)
        var x = a.modPow(d, n)
        if (x == BigInteger.ONE || x == nMinusOne) return@repeat
        var witness = true
        for (i in 1 until s) {
            x = x.multiply(x).mod(n)
            if (x == nMinusOne) {
                witness = false
                break
            }
        }
        if (witness) return false
    }
    return true
}
