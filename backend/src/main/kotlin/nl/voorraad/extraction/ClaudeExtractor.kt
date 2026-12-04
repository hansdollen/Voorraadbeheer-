// implements: [ai_extraction.model, ai_extraction.sdk, TH5, AC27, T13] — skelet (rood)
package nl.voorraad.extraction

data class ClaudeSettings(val apiKey: String, val baseUrl: String? = null, val maxRetries: Int = 2, val model: String = "claude-opus-5-5")

class ClaudeExtractor(@Suppress("unused") private val settings: ClaudeSettings) : InvoiceExtractor {
    override fun extract(request: ExtractionRequest): ExtractionResult = TODO("T13")
}
