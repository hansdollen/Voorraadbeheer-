// implements: [T27, AC74, AC75, AC76, AC77, DR3, DR7]
package nl.voorraad.stock

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.math.BigDecimal
import java.time.LocalDate

class ReorderTest {
    private val today = LocalDate.parse("2026-06-10")
    private fun d(s: String) = BigDecimal(s)
    private fun assess(expected: String, usage: String?, lead: Int = 3, safety: Int = 7) = Reorder.assess(today, d(expected), usage?.let(::d), lead, safety)
    private fun eq(expected: String, actual: BigDecimal?) = assertEquals(0, d(expected).compareTo(actual), "verwacht $expected, kreeg $actual")

    @Test
    @DisplayName("AC74: punt 5,0 bij 0,5/dag, 3+7 dagen; 5,0 reorder_now, 5,01 reorder_soon, 0 out, grens punt+7 dagen, zonder verbruik unknown")
    fun statusBoundaries() {
        eq("5.0", assess("5.0", "0.5").reorderPoint)
        assertEquals(StockStatus.REORDER_NOW, assess("5.0", "0.5").status)
        assertEquals(StockStatus.REORDER_SOON, assess("5.01", "0.5").status)
        // punt 5,0 + 0,5 x 7 = 8,5: grens inclusief
        assertEquals(StockStatus.REORDER_SOON, assess("8.5", "0.5").status)
        assertEquals(StockStatus.OK, assess("8.51", "0.5").status)
        assertEquals(StockStatus.OUT, assess("0", "0.5").status)
        assertEquals(StockStatus.OUT, assess("0.000", "0.5").status)
        assertEquals(StockStatus.UNKNOWN, assess("50", null).status)
        // geen verbruik: punt en datum blijven leeg
        val unknown = assess("50", null)
        assertNull(unknown.reorderPoint); assertNull(unknown.predictedStockoutOn)
        // verbruik 0 (override): niet unknown; leeg -> out, anders ok, nooit een leegdatum
        assertEquals(StockStatus.OK, assess("3", "0").status); assertNull(assess("3", "0").predictedStockoutOn)
        assertEquals(StockStatus.OUT, assess("0", "0").status)
    }

    @Test
    @DisplayName("AC75: doorlooptijd product > leverancier > praktijk; leegdatum = vandaag + floor(verwacht/verbruik)")
    fun leadAndStockout() {
        assertEquals(5, Reorder.leadTimeDays(5, 4, 3))
        assertEquals(4, Reorder.leadTimeDays(null, 4, 3))
        assertEquals(3, Reorder.leadTimeDays(null, null, 3))
        assertEquals(0, Reorder.leadTimeDays(0, 4, 3)) // 0 dagen is een bewuste waarde, geen 'leeg'
        // 10 / 0,3 = 33,33 -> 33 dagen
        assertEquals(today.plusDays(33), assess("10", "0.3").predictedStockoutOn)
        assertEquals(today.plusDays(10), assess("5", "0.5").predictedStockoutOn)
        assertEquals(today, assess("0", "0.5").predictedStockoutOn)
        // lead+safety verandert het punt: 0,5 x (10 + 7) = 8,5
        eq("8.5", assess("20", "0.5", lead = 10).reorderPoint)
    }

    @Test
    @DisplayName("AC76: DR7-voorbeelden 8 en 2; minimum 1")
    fun suggestions() {
        val a = assess("4.0", "0.5")
        eq("8", Reorder.need(a, d("4.0"), d("0.5")))
        assertEquals(8, Reorder.suggested(Reorder.need(a, d("4.0"), d("0.5"))!!))
        val b = assess("0.95", "0.1")
        eq("1.45", Reorder.need(b, d("0.95"), d("0.1")))
        assertEquals(2, Reorder.suggested(d("1.45")))
        // minimum 1, ook als de berekening 0 of lager geeft (afrondingsrand)
        assertEquals(1, Reorder.suggested(d("0")))
        assertEquals(1, Reorder.suggested(d("-0.2")))
        assertEquals(1, Reorder.suggested(d("0.001")))
        assertEquals(8, Reorder.suggested(d("8.000")))
    }

    @Test
    @DisplayName("AC77: alleen reorder_now en out krijgen een voorstel; per artikel ceil(nodig / units_per_pack): 8,5 bij doos-à-200 -> 5")
    fun onlyWhenNeeded() {
        assertNull(Reorder.need(assess("6", "0.5"), d("6"), d("0.5")))       // reorder_soon
        assertNull(Reorder.need(assess("50", "0.5"), d("50"), d("0.5")))     // ok
        assertNull(Reorder.need(assess("2", null), d("2"), null))            // unknown
        val out = assess("0", "0.5")
        eq("12", Reorder.need(out, d("0"), d("0.5"))) // 5 + 7 - 0
        assertEquals(5, Reorder.packs(d("8.5"), d("2")))
        assertEquals(1, Reorder.packs(d("0.2"), d("2")))
        assertEquals(1, Reorder.packs(d("-1"), d("2")))
        assertEquals(9, Reorder.packs(d("8.5"), d("1")))
        assertEquals(6, Reorder.packs(d("8.5"), d("1.5"))) // niet-gehele verpakking: 5,67 -> 6
    }
}
