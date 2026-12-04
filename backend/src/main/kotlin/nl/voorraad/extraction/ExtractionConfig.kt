// implements: [ai_extraction.port, ai_extraction.sdk, T13] — adapterkeuze: claude (productie) of stub (tests/lokaal); sleutel alleen uit de omgeving
package nl.voorraad.extraction

import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

@Configuration(proxyBeanMethods = false)
class ExtractionConfig {
    @Bean
    @ConditionalOnProperty("voorraad.extraction.adapter", havingValue = "claude", matchIfMissing = true)
    fun claudeExtractor(
        @Value("\${ANTHROPIC_API_KEY:}") apiKey: String,
        @Value("\${voorraad.extraction.base-url:}") baseUrl: String,
        @Value("\${voorraad.extraction.model:claude-opus-5-5}") model: String,
    ): InvoiceExtractor {
        require(apiKey.isNotBlank()) { "ANTHROPIC_API_KEY ontbreekt (of zet voorraad.extraction.adapter=stub)" }
        return ClaudeExtractor(ClaudeSettings(apiKey, baseUrl.ifBlank { null }, model = model))
    }

    @Bean
    @ConditionalOnProperty("voorraad.extraction.adapter", havingValue = "stub")
    fun stubExtractor(): StubExtractor = StubExtractor()
}
