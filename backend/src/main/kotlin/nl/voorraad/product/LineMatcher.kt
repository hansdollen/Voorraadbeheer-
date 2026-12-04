// implements: [DR6, AS12, AC36, T15] — skelet (rood)
package nl.voorraad.product

import java.math.BigDecimal
import java.util.UUID

data class Article(val productId: UUID, val unitsPerPack: BigDecimal)
data class LineMatch(val productId: UUID?, val status: String?, val confidence: BigDecimal?, val unitsPerPack: BigDecimal?, val preselected: Boolean)

object LineMatcher {
    fun match(sku: String?, supplierId: UUID?, aiProductId: UUID?, aiConfidence: BigDecimal?, article: (UUID, String) -> Article?): LineMatch = TODO("T15")
    fun preselected(status: String?, confidence: BigDecimal?): Boolean = TODO("T15")
}
