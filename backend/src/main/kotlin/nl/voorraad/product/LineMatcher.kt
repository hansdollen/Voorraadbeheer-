// implements: [DR6, AS12, AC36, T15] — regelkoppeling: 1) (leverancier, sku) uit E7 -> auto_sku; 2) AI-suggestie, voorgeselecteerd vanaf 0,60
package nl.voorraad.product

import java.math.BigDecimal
import java.util.UUID

data class Article(val productId: UUID, val unitsPerPack: BigDecimal)
data class LineMatch(val productId: UUID?, val status: String?, val confidence: BigDecimal?, val unitsPerPack: BigDecimal?, val preselected: Boolean)

val AI_PRESELECT_THRESHOLD = BigDecimal("0.60")

object LineMatcher {
    fun match(sku: String?, supplierId: UUID?, aiProductId: UUID?, aiConfidence: BigDecimal?, article: (UUID, String) -> Article?): LineMatch {
        val cleanSku = sku?.trim()?.takeIf { it.isNotEmpty() }
        if (supplierId != null && cleanSku != null) {
            article(supplierId, cleanSku)?.let { return LineMatch(it.productId, "auto_sku", null, it.unitsPerPack, true) }
        }
        if (aiProductId != null) return LineMatch(aiProductId, "ai_suggested", aiConfidence, null, preselected("ai_suggested", aiConfidence))
        return LineMatch(null, null, null, null, false)
    }

    /** Onder 0,60 blijft de AI-suggestie zichtbaar als optie, maar staat ze niet klaar (DR6). */
    fun preselected(status: String?, confidence: BigDecimal?): Boolean = when (status) {
        "auto_sku", "confirmed", "new_product" -> true
        "ai_suggested" -> confidence != null && confidence >= AI_PRESELECT_THRESHOLD
        else -> false
    }
}
