// implements: [T11] — testbestanden: echte headers, afmetingen gepatcht zodat 40 MP geen 160 MB geheugen kost
package nl.voorraad.support

import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.PDPage
import org.apache.pdfbox.pdmodel.interactive.action.PDActionJavaScript
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.util.zip.CRC32
import javax.imageio.ImageIO

object TestFiles {
    const val MB20 = 20 * 1024 * 1024

    private fun image(format: String): ByteArray =
        ByteArrayOutputStream().also { ImageIO.write(BufferedImage(16, 16, BufferedImage.TYPE_BYTE_GRAY), format, it) }.toByteArray()

    /** PNG met IHDR-afmetingen w x h (CRC hersteld); optioneel aangevuld tot exact padTo bytes (na IEND). */
    fun png(w: Int = 16, h: Int = 16, padTo: Int? = null, salt: Int = 0): ByteArray {
        val b = image("png")
        ByteBuffer.wrap(b, 16, 8).putInt(w).putInt(h)
        val crc = CRC32().apply { update(b, 12, 17) }.value.toInt()
        ByteBuffer.wrap(b, 29, 4).putInt(crc)
        val withSalt = b + "salt$salt".toByteArray()
        return if (padTo == null) withSalt else withSalt + ByteArray(padTo - withSalt.size)
    }

    /** JPEG met SOF0-afmetingen w x h (alleen de header; scan-data blijft 16x16). */
    fun jpeg(w: Int, h: Int): ByteArray {
        val b = image("jpg")
        val i = (0 until b.size - 1).first { b[it] == 0xFF.toByte() && b[it + 1] == 0xC0.toByte() }
        ByteBuffer.wrap(b, i + 5, 4).putShort(h.toShort()).putShort(w.toShort())
        return b
    }

    fun pdf(pages: Int, javascript: Boolean = false, html: Boolean = false, salt: String = ""): ByteArray {
        val out = ByteArrayOutputStream()
        PDDocument().use { doc ->
            repeat(pages) { doc.addPage(PDPage()) }
            doc.documentInformation.title = "factuur $salt"
            if (javascript) doc.documentCatalog.openAction = PDActionJavaScript("app.alert('x')")
            doc.save(out)
        }
        val bytes = out.toByteArray()
        return if (html) bytes + "\n%<html><body><script>alert(document.cookie)</script></body></html>\n".toByteArray() else bytes
    }

    /** Echt decodeerbare beelden (voor normalisatie). */
    fun realJpeg(w: Int, h: Int): ByteArray =
        ByteArrayOutputStream().also { ImageIO.write(BufferedImage(w, h, BufferedImage.TYPE_INT_RGB), "jpg", it) }.toByteArray()

    fun realPng(w: Int, h: Int): ByteArray =
        ByteArrayOutputStream().also { ImageIO.write(BufferedImage(w, h, BufferedImage.TYPE_INT_RGB), "png", it) }.toByteArray()

    /** Voegt na SOI een APP1-Exif-segment in met alleen de Orientation-tag (big endian TIFF). */
    fun withExifOrientation(jpeg: ByteArray, orientation: Int): ByteArray {
        val tiff = ByteBuffer.allocate(26).put("MM".toByteArray()).putShort(42).putInt(8)
            .putShort(1).putShort(0x0112).putShort(3).putInt(1).putShort(orientation.toShort()).putShort(0).putInt(0).array()
        val payload = "Exif".toByteArray() + byteArrayOf(0, 0) + tiff
        val seg = ByteBuffer.allocate(4 + payload.size).put(0xFF.toByte()).put(0xE1.toByte()).putShort((payload.size + 2).toShort()).put(payload).array()
        return jpeg.copyOfRange(0, 2) + seg + jpeg.copyOfRange(2, jpeg.size)
    }

    fun docx(): ByteArray = byteArrayOf(0x50, 0x4B, 0x03, 0x04) + ByteArray(200)

    /** Minimale HEIC: ftyp 'heic' + meta/iprp/ipco/ispe met w x h. */
    fun heic(w: Int, h: Int): ByteArray {
        fun box(type: String, body: ByteArray) = ByteBuffer.allocate(8 + body.size).putInt(8 + body.size).put(type.toByteArray()).put(body).array()
        val ftyp = box("ftyp", "heic".toByteArray() + ByteArray(4) + "mif1heic".toByteArray())
        val ispe = box("ispe", ByteBuffer.allocate(12).putInt(0).putInt(w).putInt(h).array())
        val meta = box("meta", ByteArray(4) + box("iprp", box("ipco", ispe)))
        return ftyp + meta
    }
}
