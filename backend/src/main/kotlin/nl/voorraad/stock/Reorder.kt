// implements: [T27, DR3, DR7, AC74, AC75, AC76, AC77] — puur domein: bestelpunt, status en bestelvoorstel, geen I/O
package nl.voorraad.stock

import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate

enum class StockStatus { OK, REORDER_SOON, REORDER_NOW, OUT, UNKNOWN }

data class Assessment(val status: StockStatus, val reorderPoint: BigDecimal?, val predictedStockoutOn: LocalDate?)

object Reorder {
    const val SOON_DAYS = 7L
    const val ORDER_CYCLE_DAYS = 14L

    /** DR3: doorlooptijd product > leverancier > praktijk. */
    fun leadTimeDays(product: Int?, supplier: Int?, practice: Int): Int = product ?: supplier ?: practice

    fun assess(today: LocalDate, expected: BigDecimal, usagePerDay: BigDecimal?, leadDays: Int, safetyDays: Int): Assessment {
        if (usagePerDay == null) return Assessment(StockStatus.UNKNOWN, null, null)
        val point = usagePerDay.multiply(BigDecimal.valueOf((leadDays + safetyDays).toLong()))
        val soonLimit = point + usagePerDay.multiply(BigDecimal.valueOf(SOON_DAYS))
        val status = when {
            expected.signum() <= 0 -> StockStatus.OUT
            expected <= point -> StockStatus.REORDER_NOW
            expected <= soonLimit -> StockStatus.REORDER_SOON
            else -> StockStatus.OK
        }
        val stockout = if (usagePerDay.signum() > 0) today.plusDays(expected.max(BigDecimal.ZERO).divide(usagePerDay, 0, RoundingMode.FLOOR).toLong()) else null
        return Assessment(status, point, stockout)
    }

    /** DR7: nodig = punt + verbruik x 14 - verwacht (in voorraadeenheden); null als er geen voorstel hoort bij de status. */
    fun need(assessment: Assessment, expected: BigDecimal, usagePerDay: BigDecimal?): BigDecimal? {
        if (assessment.status != StockStatus.REORDER_NOW && assessment.status != StockStatus.OUT) return null
        val point = assessment.reorderPoint ?: return null
        return point + (usagePerDay ?: return null).multiply(BigDecimal.valueOf(ORDER_CYCLE_DAYS)) - expected
    }

    /** DR7: voorgesteld aantal in voorraadeenheden, minimum 1. */
    fun suggested(need: BigDecimal): Int = need.setScale(0, RoundingMode.CEILING).toInt().coerceAtLeast(1)

    /** DR7 per artikel: aantal verpakkingen van het laatst gebruikte artikel, minimum 1. */
    fun packs(need: BigDecimal, unitsPerPack: BigDecimal): Int =
        need.divide(unitsPerPack, 0, RoundingMode.CEILING).toInt().coerceAtLeast(1)
}
