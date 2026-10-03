package cn.ellerotta.ktproto.client

import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.IIOImage
import javax.imageio.ImageIO
import javax.imageio.ImageWriteParam
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ThumbnailsTest {
    /** a jpeg with the header telegram strips: quality 20, standard tables, 4:2:0 */
    private fun jpeg(image: BufferedImage): ByteArray {
        val writer = ImageIO.getImageWritersByFormatName("jpeg").next()
        val out = ByteArrayOutputStream()
        ImageIO.createImageOutputStream(out).use { stream ->
            writer.output = stream
            val param = writer.defaultWriteParam.apply {
                compressionMode = ImageWriteParam.MODE_EXPLICIT
                compressionQuality = 0.2f
            }
            writer.write(null, IIOImage(image, null, null), param)
        }
        writer.dispose()
        return out.toByteArray()
    }

    /** strips [jpeg] the way the server does: version 1, height, width, then the scan data */
    private fun strip(jpeg: ByteArray, width: Int, height: Int): ByteArray {
        var at = 2
        while (true) {
            val marker = jpeg[at + 1].toInt() and 0xff
            val length = ((jpeg[at + 2].toInt() and 0xff) shl 8) or (jpeg[at + 3].toInt() and 0xff)
            at += 2 + length
            if (marker == 0xda) break
        }
        return byteArrayOf(1, height.toByte(), width.toByte()) + jpeg.copyOfRange(at, jpeg.size - 2)
    }

    @Test
    fun aStrippedJpegDecodesAgain() {
        val image = BufferedImage(40, 24, BufferedImage.TYPE_INT_RGB)
        for (x in 0 until 40) for (y in 0 until 24) image.setRGB(x, y, if (x < 20) 0xd04040 else 0x3050c0)
        val stripped = strip(jpeg(image), 40, 24)
        assertTrue(stripped.size < 300, "stripped thumbnails are tiny")
        val decoded = assertNotNull(ImageIO.read(expandStrippedThumbnail(stripped)!!.inputStream()))
        assertEquals(40, decoded.width)
        assertEquals(24, decoded.height)
        val left = decoded.getRGB(5, 12)
        val right = decoded.getRGB(35, 12)
        assertTrue((left shr 16 and 0xff) > 150 && (left and 0xff) < 120, "left stays red: ${Integer.toHexString(left)}")
        assertTrue((right and 0xff) > 150 && (right shr 16 and 0xff) < 120, "right stays blue: ${Integer.toHexString(right)}")
    }

    @Test
    fun otherBytesAreRejected() {
        assertNull(expandStrippedThumbnail(byteArrayOf(1, 2)))
        assertNull(expandStrippedThumbnail(byteArrayOf(2, 10, 10, 0)))
    }
}
