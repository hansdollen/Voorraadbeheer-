// implements: [T30, DR9, AC93] — rekenwerk van samenvoegen, puur
package nl.voorraad.product

import java.math.BigDecimal
import java.math.RoundingMode

object MergeMath {
    private val MAX_UNITS = BigDecimal("10000")
    private val MAX_FACTOR = BigDecimal("1000000")

    /** DR9 stap 3: verwacht A + verwacht B x f (numeric(12,3), half-up). */
    fun startpoint(expectedA: BigDecimal, expectedB: BigDecimal, factor: BigDecimal): BigDecimal =
        (expectedA + expectedB.multiply(factor).setScale(3, RoundingMode.HALF_UP)).setScale(3, RoundingMode.HALF_UP)

    /** Eerder samengevoegd product (factor g) wijst na het samenvoegen naar A met g x f (numeric(12,6)). */
    fun chainFactor(oldFactor: BigDecimal, factor: BigDecimal): BigDecimal = oldFactor.multiply(factor).setScale(6, RoundingMode.HALF_UP)

    /** Aantal per verpakking van een artikel van B, uitgedrukt in eenheden van A. */
    fun articleUnits(unitsPerPack: BigDecimal, factor: BigDecimal): BigDecimal = unitsPerPack.multiply(factor).setScale(6, RoundingMode.HALF_UP)

    /** E7-grens: > 0 en <= 10.000. */
    fun articleUnitsValid(units: BigDecimal): Boolean = units.signum() > 0 && units <= MAX_UNITS

    /** null = ok; anders de foutmelding (factor > 0, max 6 decimalen, < 1.000.000). */
    fun checkFactor(factor: BigDecimal): String? = when {
        factor.signum() <= 0 -> "Factor moet groter dan 0 zijn"
        factor.stripTrailingZeros().scale() > 6 || factor >= MAX_FACTOR -> "Factor is ongeldig (maximaal 6 decimalen en kleiner dan 1.000.000)"
        else -> null
    }
}
