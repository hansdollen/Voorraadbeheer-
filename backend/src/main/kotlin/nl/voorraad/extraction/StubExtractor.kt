// implements: [ai_extraction.port, T13] — adapter zonder netwerk (tests, lokaal, staging zonder sleutel)
package nl.voorraad.extraction

import java.util.concurrent.CopyOnWriteArrayList

class StubExtractor : InvoiceExtractor {
    @Volatile var next: ExtractionResult = ExtractionResult.Failed("Geen stub-antwoord ingesteld", false)
    val calls: MutableList<ExtractionRequest> = CopyOnWriteArrayList()

    override fun extract(request: ExtractionRequest): ExtractionResult {
        calls += request
        return next
    }
}
