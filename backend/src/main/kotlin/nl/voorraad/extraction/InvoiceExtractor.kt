// implements: [ai_extraction.port, T13] — port: bestand + kandidaatproducten in, ruwe JSON (schema v1) of een nette fout uit
package nl.voorraad.extraction

import java.util.UUID

const val PROMPT_VERSION = "v1"

data class CandidateProduct(val id: UUID, val name: String, val aliases: List<String>)

class ExtractionRequest(val bytes: ByteArray, val mime: String, val candidates: List<CandidateProduct>)

sealed interface ExtractionResult {
    /** Ruwe modeluitvoer; wordt pas na ExtractionValidator opgeslagen. */
    data class Ok(val rawJson: String, val model: String, val promptVersion: String) : ExtractionResult

    /** Reden is altijd eigen Nederlandse tekst, nooit vendortekst. */
    data class Failed(val reason: String, val retryable: Boolean) : ExtractionResult
}

interface InvoiceExtractor {
    fun extract(request: ExtractionRequest): ExtractionResult
}
