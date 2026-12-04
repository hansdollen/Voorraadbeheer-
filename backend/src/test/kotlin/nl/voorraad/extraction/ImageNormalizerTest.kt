// implements: [T13, ai_extraction.input]
package nl.voorraad.extraction

import nl.voorraad.support.TestFiles
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.io.ByteArrayInputStream
import javax.imageio.ImageIO

class ImageNormalizerTest {
    private fun size(b: ByteArray) = ImageIO.read(ByteArrayInputStream(b)).let { it.width to it.height }

    @Test
    @DisplayName("ai_extraction.input: lange zijde verkleind tot 2.000 px als JPEG; kleiner beeld houdt zijn maat")
    fun resize() {
        assertEquals(2000 to 1500, size(ImageNormalizer.toJpeg(TestFiles.realJpeg(4000, 3000), "image/jpeg")))
        assertEquals(800 to 600, size(ImageNormalizer.toJpeg(TestFiles.realPng(800, 600), "image/png")))
    }

    @Test
    @DisplayName("ai_extraction.input: EXIF-oriëntatie 6 (telefoon rechtop) wordt rechtgezet: 4000x3000 -> 1500x2000")
    fun exifRotation() {
        assertEquals(1500 to 2000, size(ImageNormalizer.toJpeg(TestFiles.withExifOrientation(TestFiles.realJpeg(4000, 3000), 6), "image/jpeg")))
    }

    @Test
    @DisplayName("ai_extraction.input: HEIC kan de server niet decoderen -> duidelijke fout (DV18)")
    fun heic() {
        assertThrows(UnsupportedImageException::class.java) { ImageNormalizer.toJpeg(TestFiles.heic(4032, 3024), "image/heic") }
    }
}
