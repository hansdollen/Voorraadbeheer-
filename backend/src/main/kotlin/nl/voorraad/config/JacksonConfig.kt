// implements: [AC8, T5] — strikt JSON: onbekend/ontbrekend/null geweigerd; BigDecimal als string
package nl.voorraad.config

import com.fasterxml.jackson.annotation.JsonFormat
import org.springframework.boot.jackson.autoconfigure.JsonMapperBuilderCustomizer
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import tools.jackson.databind.DeserializationFeature
import java.math.BigDecimal

@Configuration(proxyBeanMethods = false)
class JacksonConfig {
    @Bean
    fun strictJson(): JsonMapperBuilderCustomizer = JsonMapperBuilderCustomizer { b ->
        b.enable(
            DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES,
            DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES,
            DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES,
            DeserializationFeature.FAIL_ON_NULL_CREATOR_PROPERTIES,
        )
        b.withConfigOverride(BigDecimal::class.java) { it.setFormat(JsonFormat.Value.forShape(JsonFormat.Shape.STRING)) }
    }
}
