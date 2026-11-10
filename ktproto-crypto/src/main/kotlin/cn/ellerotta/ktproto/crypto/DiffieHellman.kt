package cn.ellerotta.ktproto.crypto

import cn.ellerotta.ktproto.InternalKtprotoApi
import java.math.BigInteger

/**
 * checks of Diffie-Hellman parameters
 * see https://core.telegram.org/mtproto/security_guidelines#diffie-hellman-key-exchange
 */
@InternalKtprotoApi
public object DhChecks {
    private val TWO = BigInteger.valueOf(2)
    private val LOWER = TWO.pow(2047)
    private val UPPER = TWO.pow(2048)
    private val GAP = TWO.pow(2048 - 64)

    /** the current `dh_prime` published, see https://core.telegram.org/mtproto/auth_key */
    public val KNOWN_SAFE_PRIME: BigInteger = BigInteger(
        "C71CAEB9C6B1C9048E6C522F70F13F73980D40238E3E21C14934D037563D930F48198A0AA7C14058229493D22530F4DB" +
            "FA336F6E0AC925139543AED44CCE7C3720FD51F69458705AC68CD4FE6B6B13ABDC9746512969328454F18FAF8C595F64" +
            "2477FE96BB2A941D5BCD1D4AC8CC49880708FA9B378E3C4F3A9060BEE67CF9A4A4A695811051907E162753B56B0F6B41" +
            "0DBA74D8A84B2A14B3144E0EF1284754FD17ED950D5965B4B9DD46582DB1178D169C6BC465B0D6FF9CA3928FEF5B9AE4" +
            "E418FC15E83EBEA0F87FA9FF5EED70050DED2849F47BF959D956850CE929851F0D8115F635B105EE2E4E15D04B2454BF" +
            "6F4FADF034B10403119CD8E3B92FCC5B",
        16,
    )

    // primes a server sent before, without the known one: a server sending new ones must not grow it
    private val verifiedPrimes = RecentPrimes(capacity = 8)

    /**
     * checks that [dhPrime] is a safe 2048-bit prime and that [g] generates the subgroup of prime order
     * `(p-1)/2`, using the quadratic reciprocity conditions from the docs; `p` and `(p-1)/2` each pass 64
     * rounds of miller-rabin with bases from `SecureRandom`, and a prime that passed is remembered
     */
    public fun checkDhParams(g: Int, dhPrime: BigInteger) {
        if (dhPrime <= LOWER || dhPrime >= UPPER) throw SecurityCheckException("dh_prime is not 2048 bits")
        val ok = when (g) {
            2 -> dhPrime.mod(BigInteger.valueOf(8)).toInt() == 7
            3 -> dhPrime.mod(BigInteger.valueOf(3)).toInt() == 2
            4 -> true
            5 -> dhPrime.mod(BigInteger.valueOf(5)).toInt() in setOf(1, 4)
            6 -> dhPrime.mod(BigInteger.valueOf(24)).toInt() in setOf(19, 23)
            7 -> dhPrime.mod(BigInteger.valueOf(7)).toInt() in setOf(3, 5, 6)
            else -> false
        }
        if (!ok) throw SecurityCheckException("g=$g does not generate a subgroup of order (p-1)/2")
        if (dhPrime != KNOWN_SAFE_PRIME && !verifiedPrimes.contains(dhPrime)) {
            if (!millerRabin(dhPrime)) throw SecurityCheckException("dh_prime is not prime")
            val half = dhPrime.subtract(BigInteger.ONE).shiftRight(1)
            if (!millerRabin(half)) throw SecurityCheckException("(dh_prime-1)/2 is not prime")
            verifiedPrimes.add(dhPrime)
        }
    }

    /**
     * checks that a DH public value ([value] is `g`, `g_a` or `g_b`) satisfies `1 < value < dh_prime - 1` and
     * `2^(2048-64) <= value <= dh_prime - 2^(2048-64)`
     */
    public fun checkPublicValue(value: BigInteger, dhPrime: BigInteger, name: String) {
        if (value <= BigInteger.ONE || value >= dhPrime.subtract(BigInteger.ONE)) {
            throw SecurityCheckException("$name is out of range (1, dh_prime - 1)")
        }
        if (value < GAP || value > dhPrime.subtract(GAP)) {
            throw SecurityCheckException("$name is out of range [2^1984, dh_prime - 2^1984]")
        }
    }
}

/** the last [capacity] primes that passed the checks, the most recently used kept */
internal class RecentPrimes(private val capacity: Int) {
    private val primes = object : LinkedHashMap<BigInteger, Unit>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<BigInteger, Unit>?): Boolean = size > capacity
    }

    @Synchronized
    fun contains(prime: BigInteger): Boolean = primes[prime] != null

    @Synchronized
    fun add(prime: BigInteger) {
        primes[prime] = Unit
    }

    @get:Synchronized
    val size: Int get() = primes.size
}
