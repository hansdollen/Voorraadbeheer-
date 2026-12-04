// implements: [DR8, AC41, AC42, AC43, T16] — skelet (rood)
package nl.voorraad.product

import java.math.BigDecimal

enum class PackProblem { MISSING, OUT_OF_RANGE }

object PackConversion {
    fun receiptQty(orderQty: BigDecimal, unitsPerPack: BigDecimal, creditNote: Boolean): BigDecimal = TODO("T16")
    fun problem(unitsPerPack: BigDecimal?): PackProblem? = TODO("T16")
    fun pricePerStockUnit(priceCents: Long, unitsPerPack: BigDecimal): Long = TODO("T16")
}
