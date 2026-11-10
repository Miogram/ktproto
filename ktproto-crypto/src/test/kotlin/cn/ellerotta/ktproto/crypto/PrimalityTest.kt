package cn.ellerotta.ktproto.crypto

import java.math.BigInteger
import java.util.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** the explicit miller-rabin behind the dh prime checks (security review 10-11, isProbablePrime note) */
class PrimalityTest {
    // the 2048-bit modp group of rfc 3526, a safe prime telegram does not use, so DhChecks tests it
    private val rfc3526 = BigInteger(
        "FFFFFFFFFFFFFFFFC90FDAA22168C234C4C6628B80DC1CD129024E088A67CC74020BBEA63B139B22514A08798E3404DD" +
            "EF9519B3CD3A431B302B0A6DF25F14374FE1356D6D51C245E485B576625E7EC6F44C42E9A637ED6B0BFF5CB6F406B7ED" +
            "EE386BFB5A899FA5AE9F24117C4B1FE649286651ECE45B3DC2007CB8A163BF0598DA48361C55D39A69163FA8FD24CF5F" +
            "83655D23DCA3AD961C62F356208552BB9ED529077096966D670C354E4ABC9804F1746C08CA18217C32905E462E36CE3B" +
            "E39E772C180E86039B2783A2EC07A28FB5C55DF06F4C52C9DE2BCBF6955817183995497CEA956AE515D2261898FA0510" +
            "15728E5A8AACAA68FFFFFFFFFFFFFFFF",
        16,
    )

    @Test
    fun knownSafePrimesPass() {
        val p = DhChecks.KNOWN_SAFE_PRIME
        assertTrue(millerRabin(p))
        assertTrue(millerRabin(p.subtract(BigInteger.ONE).shiftRight(1)))
        assertTrue(millerRabin(rfc3526))
        assertTrue(millerRabin(rfc3526.subtract(BigInteger.ONE).shiftRight(1)))
        // not the cached known prime, so this runs both tests
        DhChecks.checkDhParams(2, rfc3526)
        DhChecks.checkDhParams(4, rfc3526)
    }

    @Test
    fun smallNumbers() {
        val primes = (0..200).filter { n -> n > 1 && (2 until n).none { n % it == 0 } }
        for (n in 0..200) assertEquals(n in primes, millerRabin(BigInteger.valueOf(n.toLong())), "$n")
        assertFalse(millerRabin(BigInteger.valueOf(-7)))
    }

    @Test
    fun strongPseudoprimesAreRejected() {
        // strong pseudoprimes to the first 4, 9, 12 and 13 prime bases: a fixed-base test with those bases accepts them
        val pseudoprimes = listOf("3215031751", "3825123056546413051", "318665857834031151167461", "3317044064679887385961981")
        for (n in pseudoprimes) {
            repeat(20) { assertFalse(millerRabin(BigInteger(n)), n) }
        }
        // carmichael numbers without factors below 100 (101·151·251, 109·163·379, 113·337·449)
        for (n in listOf("3828001", "6733693", "17098369")) assertFalse(millerRabin(BigInteger(n)), n)
    }

    @Test
    fun compositesAreRejected() {
        val random = Random(7)
        val a = BigInteger.probablePrime(1024, random)
        val b = BigInteger.probablePrime(1024, random)
        assertFalse(millerRabin(a.multiply(b)))
        assertFalse(millerRabin(DhChecks.KNOWN_SAFE_PRIME.add(BigInteger.TWO)))
        assertFailsWith<SecurityCheckException> { DhChecks.checkDhParams(4, rfc3526.add(BigInteger.TWO)) }
    }

    @Test
    fun aPrimeWhoseHalfIsCompositeIsRefused() {
        val random = Random(11)
        var p: BigInteger
        do {
            p = BigInteger.probablePrime(2048, random)
        } while (millerRabin(p.subtract(BigInteger.ONE).shiftRight(1)))
        val e = assertFailsWith<SecurityCheckException> { DhChecks.checkDhParams(4, p) }
        assertEquals("(dh_prime-1)/2 is not prime", e.message)
    }
}
