package cn.ellerotta.ktproto.crypto

import cn.ellerotta.ktproto.InternalKtprotoApi
import java.math.BigInteger

/**
 * factorizes the proof-of-work number `pq` from `resPQ` into `p < q`
 * see https://core.telegram.org/mtproto/auth_key
 */
@InternalKtprotoApi
public object PqFactorization {
    /** result of a factorization, `p < q` and `p * q == pq` */
    public data class Factors(val p: Long, val q: Long)

    /** factorizes [pqBytes] (big-endian, as received in `resPQ.pq`) */
    public fun factorize(pqBytes: ByteArray): Factors {
        if (pqBytes.isEmpty() || pqBytes.size > 8) throw SecurityCheckException("pq has ${pqBytes.size} bytes")
        var pq = 0L
        for (b in pqBytes) pq = (pq shl 8) or (b.toLong() and 0xFF)
        if (pq <= 3) throw SecurityCheckException("pq out of range")
        return factorize(pq)
    }

    /**
     * factorizes a positive [pq] into two factors `p < q`; a prime, or a number that takes more than
     * [MAX_STEPS] steps of pollard's rho, fails with [SecurityCheckException]
     */
    public fun factorize(pq: Long): Factors = factorize(pq, MAX_STEPS)

    internal fun factorize(pq: Long, maxSteps: Long): Factors {
        if (pq <= 3) throw SecurityCheckException("pq out of range")
        // rho would walk the whole cycle of a prime for every seed
        if (BigInteger.valueOf(pq).isProbablePrime(64)) throw SecurityCheckException("pq is prime")
        val divisor = if (pq % 2 == 0L) 2L else rho(pq, Budget(maxSteps))
        val other = pq / divisor
        val p = minOf(divisor, other)
        val q = maxOf(divisor, other)
        if (p <= 1 || p * q != pq) throw SecurityCheckException("pq could not be factorized")
        return Factors(p, q)
    }

    /** steps of pollard's rho for one `pq`: telegram's, two primes below 2^32, take about 2^16 */
    public const val MAX_STEPS: Long = 1L shl 22

    private class Budget(val max: Long) {
        var used = 0L
    }

    private fun rho(n: Long, budget: Budget): Long {
        var seed = 1L
        while (seed < 64) {
            val d = brent(n, seed, c = seed * 2 + 1, budget)
            if (d != n && d > 1) return d
            seed++
        }
        throw SecurityCheckException("pq could not be factorized")
    }

    private fun brent(n: Long, seed: Long, c: Long, budget: Budget): Long {
        var y = seed % n
        var r = 1L
        var q = 1L
        var g: Long
        var x: Long
        var ys = y
        val m = 128L
        do {
            x = y
            for (i in 0 until r) y = step(y, c, n, budget)
            var k = 0L
            do {
                ys = y
                for (i in 0 until minOf(m, r - k)) {
                    y = step(y, c, n, budget)
                    q = mulMod(q, if (x > y) x - y else y - x, n)
                }
                g = gcd(q, n)
                k += m
            } while (k < r && g == 1L)
            r *= 2
        } while (g == 1L)
        if (g == n) {
            do {
                ys = step(ys, c, n, budget)
                g = gcd(if (x > ys) x - ys else ys - x, n)
            } while (g == 1L)
        }
        return g
    }

    // a server-chosen pq must not hold a thread for long: the handshake fails instead
    private fun step(x: Long, c: Long, n: Long, budget: Budget): Long {
        if (++budget.used > budget.max) throw SecurityCheckException("pq not factorized within ${budget.max} steps")
        return f(x, c, n)
    }

    private fun f(x: Long, c: Long, n: Long): Long = addMod(mulMod(x, x, n), c % n, n)

    /** `(a + b) mod n` for `0 <= a, b < n < 2^63`, without overflow */
    private fun addMod(a: Long, b: Long, n: Long): Long = if (a >= n - b) a - (n - b) else a + b

    /** `(a * b) mod n` for `0 <= a, b < n < 2^63` by double-and-add */
    internal fun mulMod(a: Long, b: Long, n: Long): Long {
        var result = 0L
        var x = a % n
        var y = b % n
        while (y > 0) {
            if (y and 1L == 1L) result = addMod(result, x, n)
            x = addMod(x, x, n)
            y = y shr 1
        }
        return result
    }

    private tailrec fun gcd(a: Long, b: Long): Long = if (b == 0L) a else gcd(b, a % b)
}
