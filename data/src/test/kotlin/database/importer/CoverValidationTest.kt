package database.importer

import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CoverValidationTest {
    private fun image(format: String): ByteArray {
        val pixels = BufferedImage(4, 4, BufferedImage.TYPE_INT_RGB)
        val output = ByteArrayOutputStream()
        check(ImageIO.write(pixels, format, output))
        return output.toByteArray()
    }

    private fun webpHeader(): ByteArray =
        ("RIFF" + "\u0000\u0000\u0000\u0000" + "WEBP").toByteArray(Charsets.US_ASCII)

    @Test
    fun detectsMimeByMagicBytes() {
        assertEquals("image/jpeg", detectImageMime(image("jpg")))
        assertEquals("image/png", detectImageMime(image("png")))
        assertEquals("image/webp", detectImageMime(webpHeader()))
        assertNull(detectImageMime(byteArrayOf(1, 2, 3)))
        assertNull(detectImageMime(ByteArray(0)))
    }

    @Test
    fun validatesDecodableImages() {
        assertTrue(isValidImage(image("jpg")))
        assertTrue(isValidImage(image("png")))
        assertFalse(isValidImage(byteArrayOf(1, 2, 3)))
        assertFalse(isValidImage(webpHeader()))
    }
}
