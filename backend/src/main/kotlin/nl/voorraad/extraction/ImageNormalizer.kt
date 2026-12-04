// implements: [ai_extraction.input, T13] — skelet (rood)
package nl.voorraad.extraction

class UnsupportedImageException(message: String) : RuntimeException(message)

object ImageNormalizer {
    fun toJpeg(@Suppress("UNUSED_PARAMETER") bytes: ByteArray, @Suppress("UNUSED_PARAMETER") mime: String): ByteArray = TODO("T13")
}
