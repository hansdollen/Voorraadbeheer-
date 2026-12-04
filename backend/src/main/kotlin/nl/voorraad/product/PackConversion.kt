// implements: [DR8, AC41, AC42, AC43, T16] — ontvangst in voorraadeenheden = factuuraantal x units_per_pack (snapshot); creditnota negatief
package nl.voorraad.product

import java.math.BigDecimal
import java.math.RoundingMode

enum class PackProblem { MISSING, OUT_OF_RANGE }

val MAX_UNITS_PER_PACK = BigDecimal("10000")

object PackConversion {
    /** numeric(12,3), half-up; creditnota altijd negatief, ongeacht het teken op de regel. */
    fun receiptQty(orderQty: BigDecimal, unitsPerPack: BigDecimal, creditNote: Boolean): BigDecimal {
        require(problem(unitsPerPack) == null) { "ongeldig aantal per verpakking" }
        val q = orderQty.multiply(unitsPerPack).setScale(3, RoundingMode.HALF_UP)
        return if (creditNote) q.abs().negate() else q
    }

    /** 0 of leeg -> MISSING (gebruiker moet het invullen); > 10000 of meer dan 6 decimalen -> OUT_OF_RANGE. */
    fun problem(unitsPerPack: BigDecimal?): PackProblem? = when {
        unitsPerPack == null || unitsPerPack.signum() <= 0 -> PackProblem.MISSING
        unitsPerPack > MAX_UNITS_PER_PACK || unitsPerPack.stripTrailingZeros().scale() > 6 -> PackProblem.OUT_OF_RANGE
        else -> null
    }

    /** Prijs per voorraadeenheid (E6.last_unit_price_cents), half-up op hele centen. */
    fun pricePerStockUnit(priceCents: Long, unitsPerPack: BigDecimal): Long =
        BigDecimal.valueOf(priceCents).divide(unitsPerPack, 0, RoundingMode.HALF_UP).longValueExact()
}
