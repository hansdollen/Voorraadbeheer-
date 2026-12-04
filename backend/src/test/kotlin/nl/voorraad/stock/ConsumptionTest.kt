// implements: [T26, AC68, AC69, AC70, AC71, AC72, AC73, DR1, DR2, DR8]
package nl.voorraad.stock

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.math.BigDecimal
import java.time.LocalDate
import java.util.UUID

class ConsumptionTest {
    private fun d(s: String) = BigDecimal(s)
    private fun day(s: String) = LocalDate.parse(s)
    private fun receipt(on: String, qty: String, line: UUID? = UUID.randomUUID(), factor: String = "1") =
        Movement(MovementType.RECEIPT, d(qty), day(on), line, d(factor))
    private fun physical(on: String, qty: String, seq: Long = 0) = Count(CountKind.PHYSICAL, d(qty), day(on), seq)
    private fun eq(expected: String, actual: BigDecimal?) = assertEquals(0, d(expected).compareTo(actual), "verwacht $expected, kreeg $actual")

    @Test
    @DisplayName("AC68: ontvangst op de telldag zit in de telling (8 op 10 mrt); factuur van 11 mrt komt erbij (13)")
    fun sameDay() {
        val count = physical("2026-03-10", "8")
        eq("8", Expected.qty(day("2026-03-10"), listOf(count), listOf(receipt("2026-03-10", "5")), null))
        eq("13", Expected.qty(day("2026-03-11"), listOf(count), listOf(receipt("2026-03-10", "5"), receipt("2026-03-11", "5")), null))
        // de laatste telling is het anker, ook als een oudere eerder is gemaakt of dezelfde dag heeft
        eq("9", Expected.qty(day("2026-03-10"), listOf(physical("2026-03-10", "8", 1), physical("2026-03-10", "9", 2), physical("2026-03-01", "100")), emptyList(), null))
    }

    @Test
    @DisplayName("AC69: zonder telling is het anker 0 op de dag vóór de eerste ontvangst; verbruik wordt afgetrokken, nooit onder 0")
    fun anchorAndFloor() {
        eq("0", Expected.qty(day("2026-03-10"), emptyList(), emptyList(), null))
        val movements = listOf(receipt("2026-03-01", "10"))
        eq("10", Expected.qty(day("2026-03-01"), emptyList(), movements, null))
        // anker 28 feb (dag vóór eerste ontvangst): op 5 mrt zijn dat 5 dagen
        eq("7.5", Expected.qty(day("2026-03-05"), emptyList(), movements, d("0.5")))
        eq("0", Expected.qty(day("2026-04-01"), emptyList(), movements, d("0.5")))
        // creditnota/terugdraaien en handmatige correctie tellen mee; telling-correctie niet (zit in de telling)
        val mixed = movements + Movement(MovementType.REVERSAL, d("-4"), day("2026-03-02")) + Movement(MovementType.MANUAL_ADJUSTMENT, d("1"), day("2026-03-02")) +
            Movement(MovementType.COUNT_CORRECTION, d("99"), day("2026-03-02"))
        eq("7", Expected.qty(day("2026-03-02"), emptyList(), mixed, null))
        // toekomstige bewegingen tellen nog niet
        eq("10", Expected.qty(day("2026-03-01"), emptyList(), movements + receipt("2026-03-09", "50"), null))
    }

    @Test
    @DisplayName("AC70: volgorde override > tellingen > ontvangsten > insufficient_data, met datapunten en venster")
    fun precedence() {
        val today = day("2026-03-31")
        val counts = listOf(physical("2026-03-01", "10"), physical("2026-03-11", "5"))
        val receipts = listOf(receipt("2026-01-01", "10"), receipt("2026-02-01", "10"), receipt("2026-03-03", "10"))
        val manual = ConsumptionEstimator.usage(today, d("0.2"), counts, receipts)
        assertEquals(UsageMethod.MANUAL, manual.method); eq("0.2", manual.perDay)
        val viaCounts = ConsumptionEstimator.usage(today, null, counts, receipts)
        assertEquals(UsageMethod.COUNTS, viaCounts.method); assertEquals(2, viaCounts.dataPoints); assertEquals(10, viaCounts.windowDays)
        val viaOrders = ConsumptionEstimator.usage(today, null, emptyList(), receipts)
        assertEquals(UsageMethod.ORDERS, viaOrders.method); assertEquals(3, viaOrders.dataPoints)
        val none = ConsumptionEstimator.usage(today, null, emptyList(), emptyList())
        assertEquals(UsageMethod.INSUFFICIENT_DATA, none.method); assertNull(none.perDay)
        // override 0 is een bewuste keuze en wint
        eq("0", ConsumptionEstimator.usage(today, BigDecimal.ZERO, counts, receipts).perDay)
    }

    @Test
    @DisplayName("AC71: 1 ontvangst of 2 op dezelfde dag -> insufficient_data; precies 365 dagen terug telt mee, 366 niet")
    fun boundaries() {
        val today = day("2026-12-31")
        assertEquals(UsageMethod.INSUFFICIENT_DATA, ConsumptionEstimator.usage(today, null, emptyList(), listOf(receipt("2026-12-01", "10"))).method)
        val sameDay = ConsumptionEstimator.usage(today, null, emptyList(), listOf(receipt("2026-12-01", "10"), receipt("2026-12-01", "7")))
        assertEquals(UsageMethod.INSUFFICIENT_DATA, sameDay.method); assertNull(sameDay.perDay)
        val edge = today.minusDays(365)
        val in365 = ConsumptionEstimator.usage(today, null, emptyList(), listOf(receipt(edge.toString(), "10"), receipt("2026-12-01", "7")))
        assertEquals(UsageMethod.ORDERS, in365.method); assertEquals(2, in365.dataPoints)
        val out366 = ConsumptionEstimator.usage(today, null, emptyList(), listOf(receipt(edge.minusDays(1).toString(), "10"), receipt("2026-12-01", "7")))
        assertEquals(UsageMethod.INSUFFICIENT_DATA, out366.method)
        // twee tellingen op dezelfde dag geven geen venster: val terug
        val sameCounts = ConsumptionEstimator.usage(today, null, listOf(physical("2026-12-01", "5", 1), physical("2026-12-01", "4", 2)), emptyList())
        assertEquals(UsageMethod.INSUFFICIENT_DATA, sameCounts.method)
    }

    @Test
    @DisplayName("AC72: telling-methode (oud + ontvangsten - nieuw)/dagen; negatief valt terug op ontvangsten met markering; merge-telling telt niet")
    fun countMethod() {
        val today = day("2026-03-31")
        // 10 op 1 mrt, +20 op 5 mrt, 14 op 11 mrt -> (10+20-14)/10 = 1,6
        val u = ConsumptionEstimator.usage(today, null, listOf(physical("2026-03-01", "10"), physical("2026-03-11", "14")), listOf(receipt("2026-03-05", "20")))
        assertEquals(UsageMethod.COUNTS, u.method); eq("1.6", u.perDay); assertFalse(u.countInconsistent)
        // ontvangst op de dag van de oude telling zit in die telling, op de dag van de nieuwe telling zit hij in de nieuwe
        val edges = ConsumptionEstimator.usage(today, null, listOf(physical("2026-03-01", "10"), physical("2026-03-11", "14")), listOf(receipt("2026-03-01", "100"), receipt("2026-03-11", "4")))
        eq("0", edges.perDay) // (10 + 4 - 14)/10
        // negatief: telling hoger dan oud + ontvangsten -> terugval op ontvangsten, gemarkeerd
        val receipts = listOf(receipt("2026-01-01", "10"), receipt("2026-02-01", "10"), receipt("2026-03-03", "10"))
        val neg = ConsumptionEstimator.usage(today, null, listOf(physical("2026-03-01", "10"), physical("2026-03-11", "50")), receipts)
        assertEquals(UsageMethod.ORDERS, neg.method); assertTrue(neg.countInconsistent)
        // een merge-telling is geen fysieke telling
        val merge = ConsumptionEstimator.usage(today, null, listOf(physical("2026-03-01", "10"), Count(CountKind.MERGE, d("4"), day("2026-03-11"))), emptyList())
        assertEquals(UsageMethod.INSUFFICIENT_DATA, merge.method)
    }

    @Test
    @DisplayName("AC73: DR8-voorbeeld (20/61 = 0,3279); merge_factor telt mee; teruggedraaide ontvangst en creditnota niet")
    fun orderMethod() {
        val today = day("2026-04-01")
        val p1 = receipt("2026-01-01", "10"); val c = receipt("2026-02-01", "10") /* 5 doos x 2, al omgerekend */; val p2 = receipt("2026-03-03", "10")
        val u = ConsumptionEstimator.usage(today, null, emptyList(), listOf(p1, c, p2))
        assertEquals(UsageMethod.ORDERS, u.method); eq("0.3279", u.perDay); assertEquals(61, u.windowDays)
        // samengevoegd product B x 2 telt mee: 10 x 2 + 10 = 30 over 61 dagen
        val merged = ConsumptionEstimator.usage(today, null, emptyList(), listOf(receipt("2026-01-01", "10", factor = "2"), c, p2))
        eq("0.4918", merged.perDay)
        // teruggedraaid (zelfde lineId in een reversal) telt niet; zonder de eerste ontvangst blijven 2 over: 10/30
        val reversal = Movement(MovementType.REVERSAL, d("-10"), day("2026-01-02"), p1.lineId)
        val reversed = ConsumptionEstimator.usage(today, null, emptyList(), listOf(p1, reversal, c, p2))
        eq("0.3333", reversed.perDay); assertEquals(2, reversed.dataPoints)
        // creditnota (negatieve ontvangst) is geen aankoop
        val credit = ConsumptionEstimator.usage(today, null, emptyList(), listOf(p1, c, p2, receipt("2026-03-20", "-3")))
        eq("0.3279", credit.perDay)
    }
}
