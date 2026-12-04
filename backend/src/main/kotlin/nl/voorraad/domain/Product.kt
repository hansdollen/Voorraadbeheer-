// implements: [E6, DR9, AS29]
package nl.voorraad.domain

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.Table
import jakarta.persistence.Version
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

@Entity
@Table(name = "product")
class Product(
    @Column(name = "practice_id", nullable = false, updatable = false) var practiceId: UUID = UUID(0, 0),
    @Column(name = "name", nullable = false) var name: String = "",
    @Column(name = "category_id", nullable = false) var categoryId: UUID = UUID(0, 0),
    @Column(name = "stock_unit", nullable = false) var stockUnit: String = "",
    @Column(name = "lead_time_days") var leadTimeDays: Int? = null,
    @Column(name = "safety_days") var safetyDays: Int? = null,
    @Column(name = "usage_override_per_day", precision = 10, scale = 4) var usageOverridePerDay: BigDecimal? = null,
    @Column(name = "tracking", nullable = false) var tracking: Boolean = true,
    @Column(name = "status", nullable = false) var status: String = "active",
    @Column(name = "merged_into") var mergedInto: UUID? = null,
    @Column(name = "merge_factor", precision = 12, scale = 6) var mergeFactor: BigDecimal? = null,
    @Column(name = "merged_at") var mergedAt: LocalDate? = null,
    @Column(name = "last_unit_price_cents") var lastUnitPriceCents: Long? = null,
    @Column(name = "created_at", nullable = false, updatable = false) var createdAt: Instant = Instant.now(),
    @Column(name = "updated_at", nullable = false) var updatedAt: Instant = Instant.now(),
    @Version @Column(name = "version", nullable = false) var version: Int = 0,
) : BaseEntity()
