// implements: [ai_extraction.port, T13] — skelet (rood)
package nl.voorraad.extraction

class StubExtractor : InvoiceExtractor {
    var next: ExtractionResult = ExtractionResult.Failed("niet ingesteld", false)
    val calls = mutableListOf<ExtractionRequest>()
    override fun extract(request: ExtractionRequest): ExtractionResult = TODO("T13")
}
