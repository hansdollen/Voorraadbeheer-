// implements: [ai_extraction.input, T13] — beeld naar JPEG, lange zijde max 2.000 px, EXIF-oriëntatie rechtgezet; HEIC niet op de server (DV18)
package nl.voorraad.extraction

import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.imageio.IIOImage
import javax.imageio.ImageIO
import javax.imageio.ImageWriteParam
import kotlin.math.max
import kotlin.math.roundToInt

class UnsupportedImageException(message: String) : RuntimeException(message)

const val MAX_LONG_SIDE = 2000

object ImageNormalizer {
    fun toJpeg(bytes: ByteArray, mime: String): ByteArray {
        if (mime !in setOf("image/jpeg", "image/png")) {
            throw UnsupportedImageException("Dit fotoformaat kan niet automatisch worden uitgelezen; upload als JPEG of PNG")
        }
        val img = read(bytes) ?: throw UnsupportedImageException("Afbeelding is niet leesbaar")
        val oriented = if (mime == "image/jpeg") orient(img, exifOrientation(bytes)) else img
        return encode(scale(oriented))
    }

    /** Subsampling bij het lezen houdt het geheugen laag bij grote telefoonfoto's. */
    private fun read(bytes: ByteArray): BufferedImage? = ImageIO.createImageInputStream(ByteArrayInputStream(bytes)).use { iis ->
        val reader = ImageIO.getImageReaders(iis).asSequence().firstOrNull() ?: return null
        try {
            reader.input = iis
            val step = max(1, max(reader.getWidth(0), reader.getHeight(0)) / MAX_LONG_SIDE)
            val param = reader.defaultReadParam.apply { setSourceSubsampling(step, step, 0, 0) }
            reader.read(0, param)
        } catch (_: Exception) { null } finally { reader.dispose() }
    }

    private fun scale(src: BufferedImage): BufferedImage {
        val long = max(src.width, src.height)
        val f = if (long > MAX_LONG_SIDE) MAX_LONG_SIDE.toDouble() / long else 1.0
        val w = (src.width * f).roundToInt().coerceAtLeast(1)
        val h = (src.height * f).roundToInt().coerceAtLeast(1)
        if (f == 1.0 && src.type == BufferedImage.TYPE_INT_RGB) return src
        return BufferedImage(w, h, BufferedImage.TYPE_INT_RGB).also { out ->
            val g = out.createGraphics()
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
            g.color = java.awt.Color.WHITE; g.fillRect(0, 0, w, h)
            g.drawImage(src, 0, 0, w, h, null); g.dispose()
        }
    }

    private fun orient(src: BufferedImage, o: Int): BufferedImage {
        val quarter = when (o) { 3 -> 2; 6 -> 1; 8 -> 3; else -> return src }
        val (w, h) = if (quarter % 2 == 1) src.height to src.width else src.width to src.height
        val out = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB)
        val g = out.createGraphics()
        g.translate(w / 2.0, h / 2.0); g.rotate(quarter * Math.PI / 2); g.translate(-src.width / 2.0, -src.height / 2.0)
        g.drawImage(src, 0, 0, null); g.dispose()
        return out
    }

    private fun encode(img: BufferedImage): ByteArray {
        val writer = ImageIO.getImageWritersByFormatName("jpeg").next()
        val out = ByteArrayOutputStream()
        ImageIO.createImageOutputStream(out).use { ios ->
            writer.output = ios
            val p = writer.defaultWriteParam.apply { compressionMode = ImageWriteParam.MODE_EXPLICIT; compressionQuality = 0.85f }
            writer.write(null, IIOImage(img, null, null), p)
            writer.dispose()
        }
        return out.toByteArray()
    }

    /** EXIF-tag 0x0112 uit het APP1-segment; 1 als er niets (geldigs) staat. */
    internal fun exifOrientation(b: ByteArray): Int {
        var i = 2
        while (i + 4 <= b.size && b[i] == 0xFF.toByte()) {
            val marker = b[i + 1].toInt() and 0xFF
            val len = ((b[i + 2].toInt() and 0xFF) shl 8) or (b[i + 3].toInt() and 0xFF)
            if (marker == 0xDA || len < 2) return 1
            if (marker == 0xE1 && len >= 16 && i + 2 + len <= b.size && String(b, i + 4, 6, Charsets.ISO_8859_1) == "Exif\u0000\u0000") {
                return runCatching { tiffOrientation(ByteBuffer.wrap(b, i + 10, len - 8).slice()) }.getOrDefault(1)
            }
            i += 2 + len
        }
        return 1
    }

    private fun tiffOrientation(t: ByteBuffer): Int {
        t.order(if (t.get(0) == 'I'.code.toByte()) ByteOrder.LITTLE_ENDIAN else ByteOrder.BIG_ENDIAN)
        val ifd = t.getInt(4)
        val n = t.getShort(ifd).toInt() and 0xFFFF
        for (k in 0 until n) {
            val e = ifd + 2 + k * 12
            if ((t.getShort(e).toInt() and 0xFFFF) == 0x0112) return (t.getShort(e + 8).toInt() and 0xFFFF).takeIf { it in 1..8 } ?: 1
        }
        return 1
    }
}
