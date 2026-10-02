package cn.ellerotta.ktproto.mtproto

import cn.ellerotta.ktproto.mtproto.samples.allSamples
import cn.ellerotta.ktproto.tl.decode
import cn.ellerotta.ktproto.tl.toByteArray
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Serializes a minimal and a full sample of every generated constructor and function, decodes
 * it with the decoder of its boxed type and checks that nothing is lost.
 */
class GeneratedRoundTripTest {
    @Test
    fun everyGeneratedCombinatorRoundTrips() {
        val samples = allSamples()
        assertTrue(samples.size > MIN_SAMPLES, "only ${samples.size} samples")
        for (sample in samples) {
            val bytes = sample.value.toByteArray()
            assertEquals(0, bytes.size % 4, sample.name)
            val decoded = sample.decoder.decode(bytes)
            assertEquals(sample.value, decoded, sample.name)
            assertEquals(sample.value.hashCode(), decoded.hashCode(), sample.name)
            assertEquals(sample.value.toString(), decoded.toString(), sample.name)
            assertContentEquals(bytes, decoded.toByteArray(), sample.name)
        }
    }

    private companion object {
        const val MIN_SAMPLES = 40
    }
}
