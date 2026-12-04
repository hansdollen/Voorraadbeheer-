// implements: [T15, AC36, DR6]
package nl.voorraad.product

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.math.BigDecimal
import java.util.UUID

class LineMatcherTest {
    private val supplier = UUID.randomUUID()
    private val known = UUID.randomUUID()
    private val aiPick = UUID.randomUUID()
    private val articles = { s: UUID, sku: String -> if (s == supplier && sku == "6033A2") Article(known, BigDecimal("4")) else null }

    @Test
    @DisplayName("AC36/DR6: (leverancier, sku) bekend in E7 -> auto_sku met units_per_pack uit E7, ook als de AI iets anders voorstelt")
    fun autoSku() {
        val m = LineMatcher.match(" 6033A2 ", supplier, aiPick, BigDecimal("0.95"), articles)
        assertEquals(LineMatch(known, "auto_sku", null, BigDecimal("4"), true), m)
        val noSupplier = LineMatcher.match("6033A2", null, null, null, articles)
        assertNull(noSupplier.productId)
        val otherSku = LineMatcher.match("6033A3", supplier, null, null, articles)
        assertNull(otherSku.status)
    }

    @Test
    @DisplayName("AC36/DR6: AI-suggestie 0,60 voorgeselecteerd; 0,59 alleen als optie (product blijft zichtbaar, niet voorgeselecteerd)")
    fun threshold() {
        val at = LineMatcher.match(null, supplier, aiPick, BigDecimal("0.60"), articles)
        assertEquals("ai_suggested", at.status); assertEquals(aiPick, at.productId); assertTrue(at.preselected)
        val below = LineMatcher.match(null, supplier, aiPick, BigDecimal("0.59"), articles)
        assertEquals("ai_suggested", below.status); assertEquals(aiPick, below.productId); assertFalse(below.preselected)
        assertEquals(BigDecimal("0.59"), below.confidence)
        assertEquals(LineMatch(null, null, null, null, false), LineMatcher.match(null, supplier, null, null, articles))
    }

    @Test
    @DisplayName("DR6: voorselectie per status: auto_sku/confirmed/new_product ja, ai_suggested vanaf 0,60, ignored/leeg nee")
    fun preselected() {
        assertTrue(LineMatcher.preselected("auto_sku", null))
        assertTrue(LineMatcher.preselected("confirmed", null))
        assertTrue(LineMatcher.preselected("new_product", null))
        assertTrue(LineMatcher.preselected("ai_suggested", BigDecimal("0.60")))
        assertFalse(LineMatcher.preselected("ai_suggested", BigDecimal("0.59")))
        assertFalse(LineMatcher.preselected("ai_suggested", null))
        assertFalse(LineMatcher.preselected("ignored", null))
        assertFalse(LineMatcher.preselected(null, null))
    }
}
