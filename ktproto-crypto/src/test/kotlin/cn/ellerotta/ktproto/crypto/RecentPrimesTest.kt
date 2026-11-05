package cn.ellerotta.ktproto.crypto

import java.math.BigInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** the cache of checked dh primes stays small however many primes servers send */
class RecentPrimesTest {
    @Test
    fun onlyTheLastPrimesAreKept() {
        val cache = RecentPrimes(capacity = 8)
        val primes = (1..1000L).map { BigInteger.valueOf(it) }
        primes.take(8).forEach { cache.add(it) }
        // the first one is used again, so the second is the oldest when the ninth comes
        assertTrue(cache.contains(primes[0]))
        cache.add(primes[8])
        assertTrue(cache.contains(primes[0]))
        assertFalse(cache.contains(primes[1]))
        primes.drop(9).forEach { cache.add(it) }
        assertEquals(8, cache.size)
        assertTrue(primes.takeLast(8).all { cache.contains(it) })
        assertFalse(cache.contains(primes[0]))
    }
}
