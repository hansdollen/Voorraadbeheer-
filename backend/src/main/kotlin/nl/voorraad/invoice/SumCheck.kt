// implements: [DR4, AC38, T14] — som van alle regeltotalen (incl. verzend/korting) tegen total_excl_cents; tolerantie 1 ct per regel, max 5 ct
package nl.voorraad.invoice

import kotlin.math.abs

const val SUM_TOLERANCE_MAX_CENTS = 5L

object SumCheck {
    /** "ok" | "mismatch" | "unknown" (totaal niet gelezen, een regeltotaal ontbreekt of geen regels). */
    fun check(lineTotals: List<Long?>, totalExcl: Long?): String {
        if (totalExcl == null || lineTotals.isEmpty() || lineTotals.any { it == null }) return "unknown"
        val sum = lineTotals.sumOf { it!! }
        val tolerance = minOf(lineTotals.size.toLong(), SUM_TOLERANCE_MAX_CENTS)
        return if (abs(sum - totalExcl) <= tolerance) "ok" else "mismatch"
    }
}
