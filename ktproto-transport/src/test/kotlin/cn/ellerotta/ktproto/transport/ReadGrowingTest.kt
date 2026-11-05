package cn.ellerotta.ktproto.transport

import java.io.EOFException
import java.io.InputStream
import java.lang.management.ManagementFactory
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** a frame is read into a buffer that grows with the bytes that came, not with the length it announced */
class ReadGrowingTest {
    private val threads = ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean

    /** at most [step] bytes per read, like a socket */
    private class Trickle(private val data: ByteArray, private val step: Int) : InputStream() {
        private var position = 0

        override fun read(): Int = if (position < data.size) data[position++].toInt() and 0xFF else -1

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (position == data.size) return -1
            val count = minOf(len, step, data.size - position)
            data.copyInto(b, off, position, position + count)
            position += count
            return count
        }
    }

    @Test
    fun aShortFrameDoesNotAllocateTheAnnouncedLength() {
        val sent = Random(1).nextBytes(100)
        // the first round loads the classes
        assertFailsWith<EOFException> { readGrowing(Trickle(sent, 7), MAX_PACKET_SIZE) }
        val before = threads.currentThreadAllocatedBytes
        assertFailsWith<EOFException> { readGrowing(Trickle(sent, 7), MAX_PACKET_SIZE) }
        val allocated = threads.currentThreadAllocatedBytes - before
        // 16 mib used to be allocated before the first byte
        assertTrue(allocated < 256 * 1024, "$allocated bytes for 100 bytes of a frame announced as 16 mib")
    }

    @Test
    fun everyLengthArrivesWhole() {
        for (size in listOf(0, 1, 65_535, 65_536, 65_537, 300_000, 1_048_576, 1_048_577)) {
            val data = Random(size).nextBytes(size)
            assertContentEquals(data, readGrowing(Trickle(data + ByteArray(5), 4093), size), "$size bytes")
        }
    }
}
