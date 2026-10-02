package cn.ellerotta.ktproto.crypto

import cn.ellerotta.ktproto.InternalKtprotoApi

/**
 * Factorizes the proof-of-work number `pq` from `resPQ` into `p < q`
 * (https://core.telegram.org/mtproto/auth_key, step 3).
 *
 * Uses Pollard's rho with Brent's cycle detection. `pq` is the product of two distinct odd
 * primes and fits in 63 bits; all modular arithmetic is done with overflow-safe additions, so
 * no `BigInteger` and no JDK 9+ math helpers are needed.
 */
@InternalKtprotoApi
public object PqFactorization {
    /** Result of a factorization, `p < q` and `p * q == pq`. */
    public data class Factors(val p: Long, val q: Long)

    /**
     * Factorizes [pqBytes] (big-endian, as received in `resPQ.pq`).
     *
     * @throws SecurityCheckException if the value is out of range or cannot be split.
     */
    public fun factorize(pqBytes: ByteArray): Factors {
        if (pqBytes.isEmpty() || pqBytes.size > 8) throw SecurityCheckException("pq has ${pqBytes.size} bytes")
        var pq = 0L
        for (b in pqBytes) pq = (pq shl 8) or (b.toLong() and 0xFF)
        if (pq <= 3) throw SecurityCheckException("pq out of range")
        return factorize(pq)
    }

    /** Factorizes a positive [pq] into two factors `p < q`. */
    public fun factorize(pq: Long): Factors {
        if (pq <= 3) throw SecurityCheckException("pq out of range")
        val divisor = if (pq % 2 == 0L) 2L else rho(pq)
        val other = pq / divisor
        val p = minOf(divisor, other)
        val q = maxOf(divisor, other)
        if (p <= 1 || p * q != pq) throw SecurityCheckException("pq could not be factorized")
        return Factors(p, q)
    }

    private fun rho(n: Long): Long {
        var seed = 1L
        while (seed < 64) {
            val d = brent(n, seed, c = seed * 2 + 1)
            if (d != n && d > 1) return d
            seed++
        }
        throw SecurityCheckException("pq could not be factorized")
    }

    private fun brent(n: Long, seed: Long, c: Long): Long {
        var y = seed % n
        var r = 1L
        var q = 1L
        var g: Long
        var x: Long
        var ys = y
        val m = 128L
        do {
            x = y
            for (i in 0 until r) y = f(y, c, n)
            var k = 0L
            do {
                ys = y
                for (i in 0 until minOf(m, r - k)) {
                    y = f(y, c, n)
                    q = mulMod(q, if (x > y) x - y else y - x, n)
                }
                g = gcd(q, n)
                k += m
            } while (k < r && g == 1L)
            r *= 2
        } while (g == 1L)
        if (g == n) {
            do {
                ys = f(ys, c, n)
                g = gcd(if (x > ys) x - ys else ys - x, n)
            } while (g == 1L)
        }
        return g
    }

    private fun f(x: Long, c: Long, n: Long): Long = addMod(mulMod(x, x, n), c % n, n)

    /** `(a + b) mod n` for `0 <= a, b < n < 2^63`, without overflow. */
    private fun addMod(a: Long, b: Long, n: Long): Long = if (a >= n - b) a - (n - b) else a + b

    /** `(a * b) mod n` for `0 <= a, b < n < 2^63` by double-and-add. */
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
