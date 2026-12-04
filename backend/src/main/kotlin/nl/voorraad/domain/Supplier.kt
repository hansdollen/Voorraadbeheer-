// implements: [E3, E7, AS12]
package nl.voorraad.domain

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.Table
import jakarta.persistence.Version
import org.hibernate.annotations.JdbcTypeCode
import org.hibernate.type.SqlTypes
import java.math.BigDecimal
import java.time.Instant
import java.util.UUID

@Entity
@Table(name = "supplier")
class Supplier(
    @Column(name = "practice_id", nullable = false, updatable = false) var practiceId: UUID = UUID(0, 0),
    @Column(name = "name", nullable = false) var name: String = "",
    @Column(name = "vat_number") var vatNumber: String? = null,
    @Column(name = "aliases", nullable = false) @JdbcTypeCode(SqlTypes.ARRAY) var aliases: Array<String> = emptyArray(),
    @Column(name = "lead_time_days") var leadTimeDays: Int? = null,
    @Column(name = "created_at", nullable = false, updatable = false) var createdAt: Instant = Instant.now(),
) : BaseEntity() {
    companion object {
        fun new(practiceId: UUID, name: String) = Supplier(practiceId = practiceId, name = name)
    }
}

@Entity
@Table(name = "supplier_article")
class SupplierArticle(
    @Column(name = "practice_id", nullable = false, updatable = false) var practiceId: UUID = UUID(0, 0),
    @Column(name = "supplier_id", nullable = false) var supplierId: UUID = UUID(0, 0),
    @Column(name = "supplier_sku") var supplierSku: String? = null,
    @Column(name = "normalized_description", nullable = false) var normalizedDescription: String = "",
    @Column(name = "brand") var brand: String? = null,
    @Column(name = "order_unit", nullable = false) var orderUnit: String = "",
    @Column(name = "units_per_pack", nullable = false, precision = 12, scale = 6) var unitsPerPack: BigDecimal = BigDecimal.ONE,
    @Column(name = "product_id", nullable = false) var productId: UUID = UUID(0, 0),
    @Column(name = "confirmed_count", nullable = false) var confirmedCount: Int = 0,
    @Column(name = "last_seen_at", nullable = false) var lastSeenAt: Instant = Instant.now(),
    @Version @Column(name = "version", nullable = false) var version: Int = 0,
) : BaseEntity()
