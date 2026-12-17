package cn.ellerotta.ktproto.transport

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** the shared frames of a WEB proxy carrier: their big endian layout, a message of several, and every shape refused */
class WebFramesTest {
    @Test
    fun framesAreTypeStreamLengthAndPayloadBigEndian() {
        val frame = WebFrames.encode(WebFrames.DATA, 0x010203, byteArrayOf(9, 8, 7))
        assertContentEquals(byteArrayOf(0x02, 0x01, 0x02, 0x03, 0, 0, 0, 3, 9, 8, 7), frame)
        assertContentEquals(byteArrayOf(0x04, 0, 0, 5, 0, 0, 0, 4, 0, 4, 0, 0), WebFrames.window(5, 256 * 1024))
        assertContentEquals(byteArrayOf(0x10, 0, 0, 0, 0, 0, 0, 1, 1), WebFrames.encode(WebFrames.HELLO, 0, byteArrayOf(1)))
        // a slice of a larger array, as a write is cut into DATA
        assertContentEquals(byteArrayOf(0x02, 0, 0, 1, 0, 0, 0, 2, 5, 6), WebFrames.encode(WebFrames.DATA, 1, byteArrayOf(4, 5, 6, 7), 1, 2))
    }

    @Test
    fun aMessageOfSeveralFramesDecodesInOrder() {
        val message = WebFrames.encode(WebFrames.WELCOME, 0) +
            WebFrames.encode(WebFrames.DATA, 7, byteArrayOf(1, 2)) +
            WebFrames.window(7, 65_536) +
            WebFrames.encode(WebFrames.CLOSE, 0xffffff) +
            WebFrames.encode(WebFrames.PING, 0, byteArrayOf(42)) +
            WebFrames.encode(WebFrames.BYE, 0, "later".toByteArray())
        val frames = WebFrames.decode(message)
        assertEquals(listOf(WebFrames.WELCOME, WebFrames.DATA, WebFrames.WINDOW, WebFrames.CLOSE, WebFrames.PING, WebFrames.BYE), frames.map { it.type })
        assertEquals(listOf(0, 7, 7, 0xffffff, 0, 0), frames.map { it.streamId })
        assertContentEquals(byteArrayOf(1, 2), frames[1].payload)
        assertEquals(65_536L, WebFrames.credit(frames[2]))
        assertEquals("DATA(stream=7, 2 bytes)", frames[1].toString())
    }

    @Test
    fun malformedMessagesAreProtocolErrors() {
        val data = WebFrames.encode(WebFrames.DATA, 1, byteArrayOf(1))
        val oversized = byteArrayOf(0x02, 0, 0, 1, 0, 0x10, 0, 1) + ByteArray(WebFrames.MAX_PAYLOAD + 1)
        val bad = mapOf(
            "empty message" to ByteArray(0),
            "cut header" to data.copyOfRange(0, 5),
            "cut payload" to data.copyOfRange(0, data.size - 1),
            "trailing partial frame" to data + data.copyOfRange(0, 3),
            "payload over 1 MiB" to oversized,
            "unknown type" to WebFrames.encode(0x12, 0),
            "OPEN on stream 0" to WebFrames.encode(WebFrames.OPEN, 0),
            "OPEN with a payload" to WebFrames.encode(WebFrames.OPEN, 1, byteArrayOf(0)),
            "empty DATA" to WebFrames.encode(WebFrames.DATA, 1),
            "DATA on stream 0" to WebFrames.encode(WebFrames.DATA, 0, byteArrayOf(1)),
            "CLOSE with a payload" to WebFrames.encode(WebFrames.CLOSE, 1, byteArrayOf(1)),
            "WINDOW of 0" to WebFrames.encode(WebFrames.WINDOW, 1, ByteArray(4)),
            "WINDOW of 3 bytes" to WebFrames.encode(WebFrames.WINDOW, 1, byteArrayOf(0, 0, 1)),
            "PING on a stream" to WebFrames.encode(WebFrames.PING, 1, byteArrayOf(1)),
            "HELLO of version 2" to WebFrames.encode(WebFrames.HELLO, 0, byteArrayOf(2)),
            "WELCOME with a payload" to WebFrames.encode(WebFrames.WELCOME, 0, byteArrayOf(1)),
            "BYE on a stream" to WebFrames.encode(WebFrames.BYE, 3),
            "long BYE" to WebFrames.encode(WebFrames.BYE, 0, ByteArray(WebFrames.MAX_BYE + 1)),
            "more than 4096 frames" to ByteArray(data.size * (WebFrames.MAX_FRAMES + 1)) { data[it % data.size] },
        )
        for ((name, message) in bad) assertFailsWith<WebProxyProtocolException>(name) { WebFrames.decode(message) }
        assertEquals(WebFrames.MAX_FRAMES, WebFrames.decode(ByteArray(data.size * WebFrames.MAX_FRAMES) { data[it % data.size] }).size)
    }
}
