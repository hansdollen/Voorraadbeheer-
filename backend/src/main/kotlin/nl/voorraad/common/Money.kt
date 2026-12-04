// implements: [AS7, DR4, T5] — geld in eurocent (Long); half-up alleen bij qty x prijs (DR4.money)
package nl.voorraad.common

import java.math.BigDecimal
import java.math.RoundingMode

object Money {
    /** Regeltotaal in cent: aantal x stukprijs, half-up (weg van nul) naar hele cent; overflow -> ArithmeticException. */
    fun lineTotalCents(quantity: BigDecimal, unitPriceCents: Long): Long =
        quantity.multiply(BigDecimal.valueOf(unitPriceCents))
            .setScale(0, RoundingMode.HALF_UP)
            .longValueExact()

    /** Aantallen vergelijken zonder schaalverschil (2.0 == 2.00). */
    fun sameQuantity(a: BigDecimal, b: BigDecimal): Boolean = a.compareTo(b) == 0
}
