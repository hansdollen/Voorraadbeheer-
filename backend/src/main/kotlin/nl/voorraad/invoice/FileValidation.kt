// implements: [TH4, AC21, AC22, T11, PA6, AC150, AC151, T43] — type uit magic bytes (nooit uit naam of header), grenzen 20 MB / 10 pagina's / 40 MP, actieve inhoud geweigerd
package nl.voorraad.invoice

import nl.voorraad.common.ApiException
import org.apache.pdfbox.Loader
import org.apache.pdfbox.cos.COSDictionary
import org.apache.pdfbox.cos.COSName
import org.apache.pdfbox.pdmodel.PDDocument
import org.springframework.http.HttpStatus
import java.io.ByteArrayInputStream
import java.io.IOException
import java.nio.ByteBuffer
import javax.imageio.ImageIO

object FileValidation {
    const val MAX_BYTES = 20 * 1024 * 1024
    const val MAX_PAGES = 10
    const val MAX_PIXELS = 40_000_000L

    const val PDF = "application/pdf"
    const val JPEG = "image/jpeg"
    const val PNG = "image/png"
    const val HEIC = "image/heic"
    const val XML = "application/xml"
    const val UNSUPPORTED = "Alleen PDF, JPG, PNG, HEIC of XML (e-factuur)"

    private val heicBrands = setOf("heic", "heix", "heim", "heis", "hevc", "hevx", "mif1", "msf1")
    // Lange markers: kans op toevallige treffer in gecomprimeerde data is verwaarloosbaar. Beelden: alleen kop en staart
    // (daar snuffelt een browser); de echte verdediging is serveren met geforceerd type vanaf een eigen domein (TH-files).
    private val htmlMarkers = listOf("<script", "<html", "<iframe").map { it.toByteArray() }
    private val activeActions = setOf("JavaScript", "Launch", "ImportData", "RichMediaExecute", "SubmitForm", "GoToE")
    private val activeKeys = listOf("JS", "XFA", "RichMedia", "AA").map(COSName::getPDFName)
    // PA6: ingesloten bestanden alleen als e-factuur-XML (Factur-X/ZUGFeRD); elke andere bijlage blijft geweigerd (TH4)
    private val embeddedFile = COSName.getPDFName("EF")
    private val rawActive = listOf("/JavaScript", "/Launch", "/RichMedia", "/XFA").map { it.toByteArray() }

    private fun unsupported(message: String) = ApiException(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "bestand_geweigerd", message, "file")

    /** Geeft het vastgestelde MIME-type terug of gooit 400/413/415 met een Nederlandse reden. */
    fun check(bytes: ByteArray): String {
        if (bytes.isEmpty()) throw ApiException(HttpStatus.BAD_REQUEST, "validatie", "Bestand is leeg", "file")
        if (bytes.size > MAX_BYTES) throw ApiException(HttpStatus.CONTENT_TOO_LARGE, "te_groot", "Bestand is groter dan 20 MB", "file")
        val mime = sniff(bytes) ?: throw unsupported(UNSUPPORTED)
        if (mime == XML && bytes.size > nl.voorraad.extraction.EINVOICE_MAX_BYTES) throw ApiException(HttpStatus.CONTENT_TOO_LARGE, "te_groot", "E-factuur (XML) is groter dan 5 MB", "file")
        val scanned = if (mime == PDF || bytes.size <= 2048) bytes else bytes.copyOfRange(0, 1024) + bytes.copyOfRange(bytes.size - 1024, bytes.size)
        if (htmlMarkers.any { indexOfIgnoreCase(scanned, it) >= 0 }) throw unsupported("Bestand bevat HTML of script en wordt geweigerd")
        when (mime) {
            PDF -> checkPdf(bytes)
            HEIC -> checkPixels(heicSize(bytes) ?: throw unsupported("Foto kan niet worden gelezen"))
            XML -> Unit // inhoud wordt pas in J2 met de veilige parser gelezen (TH17)
            else -> checkPixels(imageSize(bytes))
        }
        return mime
    }

    fun sniff(b: ByteArray): String? = when {
        b.startsWith("%PDF-".toByteArray()) -> PDF
        b.size >= 3 && b[0] == 0xFF.toByte() && b[1] == 0xD8.toByte() && b[2] == 0xFF.toByte() -> JPEG
        b.startsWith(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)) -> PNG
        b.size >= 12 && String(b, 4, 4, Charsets.US_ASCII) == "ftyp" && String(b, 8, 4, Charsets.US_ASCII) in heicBrands -> HEIC
        looksLikeXml(b) -> XML
        else -> null
    }

    /** Na een eventuele UTF-8-BOM en witruimte: '<?xml' of '<' gevolgd door een letter. */
    private fun looksLikeXml(b: ByteArray): Boolean {
        var i = if (b.size >= 3 && b[0] == 0xEF.toByte() && b[1] == 0xBB.toByte() && b[2] == 0xBF.toByte()) 3 else 0
        while (i < b.size && b[i].toInt().toChar() in " \t\r\n") i++
        if (i + 1 >= b.size || b[i] != '<'.code.toByte()) return false
        val next = b[i + 1].toInt().toChar()
        return next == '?' && b.size >= i + 5 && String(b, i, 5, Charsets.US_ASCII) == "<?xml" || next.isLetter()
    }

    private fun checkPixels(size: Pair<Long, Long>) {
        if (size.first <= 0 || size.second <= 0) throw unsupported("Foto kan niet worden gelezen")
        if (size.first * size.second > MAX_PIXELS) throw unsupported("Foto is te groot: maximaal 40 megapixel")
    }

    /** Alleen de header lezen: een decompressiebom wordt nooit gedecodeerd. */
    private fun imageSize(bytes: ByteArray): Pair<Long, Long> {
        try {
            ImageIO.createImageInputStream(ByteArrayInputStream(bytes)).use { iis ->
                val reader = ImageIO.getImageReaders(iis).asSequence().firstOrNull() ?: throw unsupported("Foto kan niet worden gelezen")
                try {
                    reader.setInput(iis, true, true)
                    return reader.getWidth(0).toLong() to reader.getHeight(0).toLong()
                } finally {
                    reader.dispose()
                }
            }
        } catch (e: IOException) {
            throw unsupported("Foto kan niet worden gelezen")
        }
    }

    /** HEIC (ISOBMFF): grootste 'ispe'-box = afmeting van het hoofdbeeld. */
    private fun heicSize(b: ByteArray): Pair<Long, Long>? {
        val marker = "ispe".toByteArray()
        var best: Pair<Long, Long>? = null
        var i = indexOf(b, marker, 0)
        while (i >= 0 && i + 16 <= b.size) {
            val buf = ByteBuffer.wrap(b, i + 8, 8)
            val w = buf.int.toLong() and 0xFFFFFFFFL
            val h = buf.int.toLong() and 0xFFFFFFFFL
            if (best == null || w * h > best.first * best.second) best = w to h
            i = indexOf(b, marker, i + 4)
        }
        return best
    }

    private fun checkPdf(bytes: ByteArray) {
        if (rawActive.any { indexOf(bytes, it, 0) >= 0 }) throw unsupported("PDF bevat actieve inhoud (JavaScript) en wordt geweigerd")
        val doc: PDDocument = try {
            Loader.loadPDF(bytes)
        } catch (e: IOException) {
            throw unsupported("PDF is beschadigd of beveiligd met een wachtwoord")
        }
        doc.use {
            val pages = it.numberOfPages
            if (pages == 0) throw unsupported("PDF heeft geen pagina's")
            if (pages > MAX_PAGES) throw unsupported("PDF heeft $pages pagina's; maximaal $MAX_PAGES")
            if (hasActiveContent(it)) throw unsupported("PDF bevat actieve inhoud (JavaScript) en wordt geweigerd")
        }
    }

    /** Alle objecten via de xref (ook in gecomprimeerde object streams, die de ruwe scan niet ziet). */
    private fun hasActiveContent(doc: PDDocument): Boolean {
        val cos = doc.document
        return cos.xrefTable.keys.any { key ->
            val o = try {
                cos.getObjectFromPool(key).getObject()
            } catch (e: IOException) {
                null
            }
            o is COSDictionary && (activeKeys.any(o::containsKey) || o.getCOSName(COSName.S)?.name in activeActions || nonXmlAttachment(o))
        }
    }

    /** Bestandsspecificatie met ingesloten bestand (/EF) waarvan de naam niet op .xml eindigt. */
    private fun nonXmlAttachment(o: COSDictionary): Boolean {
        if (!o.containsKey(embeddedFile)) return false
        val name = o.getString(COSName.UF) ?: o.getString(COSName.F) ?: return true
        return !name.lowercase().endsWith(".xml")
    }

    private fun ByteArray.startsWith(p: ByteArray) = size >= p.size && p.indices.all { this[it] == p[it] }

    private fun indexOf(b: ByteArray, p: ByteArray, from: Int): Int {
        outer@ for (i in from..b.size - p.size) {
            for (j in p.indices) if (b[i + j] != p[j]) continue@outer
            return i
        }
        return -1
    }

    private fun indexOfIgnoreCase(b: ByteArray, p: ByteArray): Int {
        outer@ for (i in 0..b.size - p.size) {
            for (j in p.indices) {
                val c = b[i + j].toInt()
                val lower = if (c in 'A'.code..'Z'.code) c + 32 else c
                if (lower != p[j].toInt()) continue@outer
            }
            return i
        }
        return -1
    }
}
