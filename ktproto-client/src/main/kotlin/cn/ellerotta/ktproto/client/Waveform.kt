package cn.ellerotta.ktproto.client

/**
 * packs voice message [samples] (0..31, others clamped) into the `waveform` bytes of
 * `documentAttributeAudio`: 5 bits per sample, sample i at bit i * 5, least significant bit
 * first; telegram clients send up to 100 samples
 *
 * see https://core.telegram.org/constructor/documentAttributeAudio
 */
public fun encodeWaveform(samples: IntArray): ByteArray {
    val bytes = ByteArray((samples.size * 5 + 7) / 8)
    samples.forEachIndexed { i, sample ->
        val value = sample.coerceIn(0, 31)
        val bit = i * 5
        val at = bit / 8
        val shifted = value shl (bit % 8)
        bytes[at] = (bytes[at].toInt() or shifted).toByte()
        if (shifted > 0xff) bytes[at + 1] = (bytes[at + 1].toInt() or (shifted shr 8)).toByte()
    }
    return bytes
}

/**
 * the samples (0..31) of a `waveform` from `documentAttributeAudio`: every whole 5 bit group,
 * so padding bits of the last byte may add a trailing sample
 *
 * see https://core.telegram.org/constructor/documentAttributeAudio
 */
public fun decodeWaveform(bytes: ByteArray): IntArray = IntArray(bytes.size * 8 / 5) { i ->
    val bit = i * 5
    val at = bit / 8
    val word = (bytes[at].toInt() and 0xff) or ((bytes.getOrElse(at + 1) { 0 }.toInt() and 0xff) shl 8)
    (word shr (bit % 8)) and 31
}
