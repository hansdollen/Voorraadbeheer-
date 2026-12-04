// implements: [T5, AC8] — stack-trap Jackson 3 + Kotlin: onbekende velden, ontbrekende velden, BigDecimal als string
package nl.voorraad.traps

import nl.voorraad.support.SpringIT
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.beans.factory.annotation.Autowired
import tools.jackson.core.JacksonException
import tools.jackson.databind.json.JsonMapper
import tools.jackson.module.kotlin.readValue
import java.math.BigDecimal

data class QtyBody(val productId: String, val qty: BigDecimal, val count: Long)

class JsonStrictnessTest : SpringIT() {
    @Autowired lateinit var mapper: JsonMapper

    @Test
    @DisplayName("AC8: onbekend veld wordt geweigerd")
    fun unknownField() {
        assertThrows<JacksonException> { mapper.readValue<QtyBody>("""{"productId":"p","qty":"1","count":1,"extra":true}""") }
    }

    @Test
    @DisplayName("AC8: ontbrekend getal wordt geweigerd, nooit stil 0")
    fun missingNumber() {
        assertThrows<JacksonException> { mapper.readValue<QtyBody>("""{"productId":"p","qty":"1"}""") }
        assertThrows<JacksonException> { mapper.readValue<QtyBody>("""{"productId":"p","count":1}""") }
    }

    @Test
    @DisplayName("AC8: null voor een niet-nullable veld wordt geweigerd")
    fun nullField() {
        assertThrows<JacksonException> { mapper.readValue<QtyBody>("""{"productId":null,"qty":"1","count":1}""") }
    }

    @Test
    @DisplayName("trap: BigDecimal gaat als string over de lijn (JS verliest precisie), schaal blijft behouden")
    fun bigDecimalAsString() {
        val json = mapper.writeValueAsString(QtyBody("p", BigDecimal("0.333"), 3))
        assertEquals("""{"productId":"p","qty":"0.333","count":3}""", json)
        assertEquals(BigDecimal("12.500"), mapper.readValue<QtyBody>("""{"productId":"p","qty":"12.500","count":1}""").qty)
    }
}
