// implements: [E9, E10, E11, E12, E13, DR1, AS26]
package nl.voorraad.domain

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.Id
import jakarta.persistence.Table
import org.hibernate.annotations.Immutable
import org.hibernate.annotations.JdbcTypeCode
import org.hibernate.type.SqlTypes
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/** E9: append-only; @Immutable zodat Hibernate nooit een UPDATE probeert (DB weigert het ook). */
@Entity
@Immutable
@Table(name = "stock_movement")
class StockMovement(
    @Column(name = "practice_id", nullable = false, updatable = false) var practiceId: UUID = UUID(0, 0),
    @Column(name = "product_id", nullable = false, updatable = false) var productId: UUID = UUID(0, 0),
    @Column(name = "type", nullable = false, updatable = false) var type: String = "",
    @Column(name = "qty_delta", nullable = false, updatable = false, precision = 12, scale = 3) var qtyDelta: BigDecimal = BigDecimal.ZERO,
    @Column(name = "order_qty", updatable = false, precision = 10, scale = 3) var orderQty: BigDecimal? = null,
    @Column(name = "units_per_pack_used", updatable = false, precision = 12, scale = 6) var unitsPerPackUsed: BigDecimal? = null,
    @Column(name = "occurred_on", nullable = false, updatable = false) var occurredOn: LocalDate = LocalDate.EPOCH,
    @Column(name = "invoice_line_id", updatable = false) var invoiceLineId: UUID? = null,
    @Column(name = "stock_count_id", updatable = false) var stockCountId: UUID? = null,
    @Column(name = "user_id", updatable = false) var userId: UUID? = null,
    @Column(name = "reason", updatable = false) var reason: String? = null,
    @Column(name = "created_at", nullable = false, updatable = false) var createdAt: Instant = Instant.now(),
) : BaseEntity()

@Entity
@Table(name = "stock_count")
class StockCount(
    @Column(name = "practice_id", nullable = false, updatable = false) var practiceId: UUID = UUID(0, 0),
    @Column(name = "product_id", nullable = false) var productId: UUID = UUID(0, 0),
    @Column(name = "kind", nullable = false) var kind: String = "physical",
    @Column(name = "counted_qty", nullable = false, precision = 12, scale = 3) var countedQty: BigDecimal = BigDecimal.ZERO,
    @Column(name = "counted_on", nullable = false) var countedOn: LocalDate = LocalDate.EPOCH,
    @Column(name = "user_id", nullable = false) var userId: UUID = UUID(0, 0),
    @Column(name = "expected_qty_at_count", nullable = false, precision = 12, scale = 3) var expectedQtyAtCount: BigDecimal = BigDecimal.ZERO,
    @Column(name = "created_at", nullable = false, updatable = false) var createdAt: Instant = Instant.now(),
) : BaseEntity()

/** E11: afgeleid per product; PK = product_id. */
@Entity
@Table(name = "consumption_estimate")
class ConsumptionEstimate(
    @Id @Column(name = "product_id", nullable = false, updatable = false) var productId: UUID = UUID(0, 0),
    @Column(name = "practice_id", nullable = false) var practiceId: UUID = UUID(0, 0),
    @Column(name = "daily_usage", precision = 10, scale = 4) var dailyUsage: BigDecimal? = null,
    @Column(name = "method", nullable = false) var method: String = "insufficient_data",
    @Column(name = "data_points", nullable = false) var dataPoints: Int = 0,
    @Column(name = "window_days", nullable = false) var windowDays: Int = 0,
    @Column(name = "expected_qty", nullable = false, precision = 12, scale = 3) var expectedQty: BigDecimal = BigDecimal.ZERO,
    @Column(name = "reorder_point_qty", precision = 12, scale = 3) var reorderPointQty: BigDecimal? = null,
    @Column(name = "predicted_stockout_on") var predictedStockoutOn: LocalDate? = null,
    @Column(name = "stock_status", nullable = false) var stockStatus: String = "unknown",
    @Column(name = "computed_at", nullable = false) var computedAt: Instant = Instant.now(),
) {
    override fun equals(other: Any?): Boolean = this === other || (other is ConsumptionEstimate && other.productId == productId)

    override fun hashCode(): Int = productId.hashCode()
}

@Entity
@Table(name = "alert")
class Alert(
    @Column(name = "practice_id", nullable = false, updatable = false) var practiceId: UUID = UUID(0, 0),
    @Column(name = "product_id") var productId: UUID? = null,
    @Column(name = "invoice_id") var invoiceId: UUID? = null,
    @Column(name = "kind", nullable = false) var kind: String = "",
    @Column(name = "status", nullable = false) var status: String = "open",
    @Column(name = "snoozed_until") var snoozedUntil: LocalDate? = null,
    @Column(name = "acknowledged_at") var acknowledgedAt: Instant? = null,
    @Column(name = "created_at", nullable = false, updatable = false) var createdAt: Instant = Instant.now(),
    @Column(name = "resolved_at") var resolvedAt: Instant? = null,
) : BaseEntity()

/** E13: append-only. */
@Entity
@Immutable
@Table(name = "audit_event")
class AuditEvent(
    @Column(name = "practice_id", nullable = false, updatable = false) var practiceId: UUID = UUID(0, 0),
    @Column(name = "user_id", updatable = false) var userId: UUID? = null,
    @Column(name = "action", nullable = false, updatable = false) var action: String = "",
    @Column(name = "entity", nullable = false, updatable = false) var entity: String = "",
    @Column(name = "entity_id", nullable = false, updatable = false) var entityId: UUID = UUID(0, 0),
    @Column(name = "before", updatable = false) @JdbcTypeCode(SqlTypes.JSON) var before: String? = null,
    @Column(name = "after", updatable = false) @JdbcTypeCode(SqlTypes.JSON) var after: String? = null,
    @Column(name = "at", nullable = false, updatable = false) var at: Instant = Instant.now(),
) : BaseEntity()
