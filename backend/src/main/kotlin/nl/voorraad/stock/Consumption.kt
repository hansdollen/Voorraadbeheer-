// implements: [T26, T40, DR1, DR2, DR8, PA4, AC68, AC69, AC70, AC71, AC72, AC73] — puur domein: verwachte voorraad en dagverbruik, geen I/O
package nl.voorraad.stock

import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.UUID

enum class MovementType {
    RECEIPT, REVERSAL, MANUAL_ADJUSTMENT, COUNT_CORRECTION, COUNT_VOID;

    /** Boekingen van tellingen (correctie en het terugdraaien daarvan, PA4) zitten al in het anker; DR1/DR2 tellen ze niet als beweging. */
    val countBooking: Boolean get() = this == COUNT_CORRECTION || this == COUNT_VOID
}
enum class CountKind { PHYSICAL, MERGE }
enum class UsageMethod { MANUAL, COUNTS, ORDERS, INSUFFICIENT_DATA }

/** [factor]: merge_factor van een samengevoegd product (DR9), 1 voor eigen bewegingen. */
data class Movement(val type: MovementType, val qtyDelta: BigDecimal, val occurredOn: LocalDate, val lineId: UUID? = null, val factor: BigDecimal = BigDecimal.ONE)

/** [seq]: volgorde van aanmaken, beslist bij gelijke datum welke telling de laatste is. */
data class Count(val kind: CountKind, val qty: BigDecimal, val on: LocalDate, val seq: Long = 0)

data class Usage(val perDay: BigDecimal?, val method: UsageMethod, val dataPoints: Int, val windowDays: Int, val countInconsistent: Boolean = false)

object Expected {
    /** DR1. [usagePerDay] null = onbekend (telt als 0). Resultaat numeric(12,3), nooit onder 0. */
    fun qty(today: LocalDate, counts: List<Count>, movements: List<Movement>, usagePerDay: BigDecimal?): BigDecimal {
        val stockMoves = movements.filter { !it.type.countBooking && !it.occurredOn.isAfter(today) }
        val anchor = counts.filter { !it.on.isAfter(today) }.maxWithOrNull(compareBy<Count>({ it.on }, { it.seq }))
        val anchorDate: LocalDate
        val anchorQty: BigDecimal
        if (anchor != null) {
            anchorDate = anchor.on; anchorQty = anchor.qty
        } else {
            // AS9: zonder telling 0 op de dag vóór de eerste ontvangst (anders de eerste beweging)
            val first = stockMoves.filter { it.type == MovementType.RECEIPT }.minOfOrNull { it.occurredOn } ?: stockMoves.minOfOrNull { it.occurredOn }
                ?: return BigDecimal.ZERO.setScale(3)
            anchorDate = first.minusDays(1); anchorQty = BigDecimal.ZERO
        }
        // AS26: bewegingen op of vóór de telldag zitten in de telling
        val delta = stockMoves.filter { it.occurredOn.isAfter(anchorDate) }.fold(BigDecimal.ZERO) { a, m -> a + m.qtyDelta }
        val days = maxOf(0L, ChronoUnit.DAYS.between(anchorDate, today))
        val used = (usagePerDay ?: BigDecimal.ZERO).multiply(BigDecimal.valueOf(days))
        return (anchorQty + delta - used).max(BigDecimal.ZERO).setScale(3, RoundingMode.HALF_UP)
    }
}

object ConsumptionEstimator {
    const val WINDOW_DAYS = 365L

    /** DR2: override > tellingen > ontvangsten > insufficient_data. */
    fun usage(today: LocalDate, override: BigDecimal?, counts: List<Count>, movements: List<Movement>): Usage {
        if (override != null) return Usage(override, UsageMethod.MANUAL, 0, 0)
        val from = today.minusDays(WINDOW_DAYS)
        var inconsistent = false
        fromCounts(today, from, counts, movements)?.let { raw ->
            if (raw.first.signum() >= 0) return Usage(round(raw.first), UsageMethod.COUNTS, 2, raw.second)
            inconsistent = true
        }
        val reversed = movements.filter { it.type == MovementType.REVERSAL && it.lineId != null }.map { it.lineId }.toSet()
        val receipts = movements
            .filter { it.type == MovementType.RECEIPT && it.qtyDelta.signum() > 0 && it.lineId !in reversed && !it.occurredOn.isBefore(from) && !it.occurredOn.isAfter(today) }
            .sortedBy { it.occurredOn }
        if (receipts.size >= 2) {
            val days = ChronoUnit.DAYS.between(receipts.first().occurredOn, receipts.last().occurredOn)
            if (days > 0) {
                val sum = receipts.dropLast(1).fold(BigDecimal.ZERO) { a, m -> a + m.qtyDelta.multiply(m.factor) }
                return Usage(round(sum.divide(BigDecimal.valueOf(days), MathContext.DECIMAL64)), UsageMethod.ORDERS, receipts.size, days.toInt(), inconsistent)
            }
        }
        return Usage(null, UsageMethod.INSUFFICIENT_DATA, receipts.size, 0, inconsistent)
    }

    private fun round(v: BigDecimal) = v.setScale(4, RoundingMode.HALF_UP)

    /** (oud + ontvangsten ertussen - nieuw) / dagen, over de twee laatste fysieke tellingen binnen het venster; null als dat niet kan. */
    private fun fromCounts(today: LocalDate, from: LocalDate, counts: List<Count>, movements: List<Movement>): Pair<BigDecimal, Int>? {
        val physical = counts.filter { it.kind == CountKind.PHYSICAL && !it.on.isBefore(from) && !it.on.isAfter(today) }.sortedWith(compareBy({ it.on }, { it.seq }))
        val newer = physical.lastOrNull() ?: return null
        val older = physical.lastOrNull { it.on.isBefore(newer.on) } ?: return null
        val days = ChronoUnit.DAYS.between(older.on, newer.on)
        val between = movements.filter { !it.type.countBooking && it.occurredOn.isAfter(older.on) && !it.occurredOn.isAfter(newer.on) }
            .fold(BigDecimal.ZERO) { a, m -> a + m.qtyDelta }
        return (older.qty + between - newer.qty).divide(BigDecimal.valueOf(days), MathContext.DECIMAL64) to days.toInt()
    }
}
