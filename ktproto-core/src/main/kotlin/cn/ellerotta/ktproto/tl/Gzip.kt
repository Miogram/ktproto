package cn.ellerotta.ktproto.tl

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/** default upper bound for unpacked `gzip_packed` data, to defend against decompression bombs */
public const val DEFAULT_MAX_GUNZIP_SIZE: Int = 32 * 1024 * 1024

// the output starts at four times the input, at most 1 mib, and grows from there: a large frame of garbage costs no 64 mib at once
private const val GUNZIP_PRESIZE = 1024 * 1024

/** decompresses gzip [data] */
public fun gunzip(data: ByteArray, maxSize: Int = DEFAULT_MAX_GUNZIP_SIZE): ByteArray {
    try {
        GZIPInputStream(ByteArrayInputStream(data)).use { input ->
            val out = ByteArrayOutputStream(minOf(data.size.toLong() * 4, GUNZIP_PRESIZE.toLong(), maxSize.toLong()).toInt())
            val chunk = ByteArray(8192)
            while (true) {
                val n = input.read(chunk)
                if (n < 0) break
                if (out.size() + n > maxSize) throw TlDecodeException("gzip data exceeds $maxSize bytes")
                out.write(chunk, 0, n)
            }
            return out.toByteArray()
        }
    } catch (e: java.io.IOException) {
        throw TlDecodeException("invalid gzip data: ${e.message}")
    }
}

/** compresses [data] with gzip */
public fun gzip(data: ByteArray): ByteArray {
    val out = ByteArrayOutputStream(data.size / 2 + 32)
    GZIPOutputStream(out).use { it.write(data) }
    return out.toByteArray()
}

/**
 * if the next value is `gzip_packed#3072cfa1 packed_data:bytes = Object;`, consumes it and returns a reader
 * over the unpacked object
 * see https://core.telegram.org/mtproto/service_messages#packed-object
 */
public fun TlReader.unwrapGzipPacked(maxSize: Int = DEFAULT_MAX_GUNZIP_SIZE): TlReader {
    if (remaining < 4 || peekInt() != TlConstants.GZIP_PACKED) return this
    readInt()
    return TlReader(gunzip(readBytes(), maxSize))
}

/** wraps already serialized [data] into a `gzip_packed` object */
public fun gzipPacked(data: ByteArray): ByteArray {
    val writer = TlWriter(data.size / 2 + 16)
    writer.writeInt(TlConstants.GZIP_PACKED)
    writer.writeBytes(gzip(data))
    return writer.toByteArray()
}
