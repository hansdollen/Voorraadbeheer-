// implements: [E13, TH14, T6, T10] — audit in dezelfde transactie als de mutatie
package nl.voorraad.audit

import nl.voorraad.domain.AuditEvent
import nl.voorraad.domain.AuditEventRepository
import nl.voorraad.tenant.TenantContext
import nl.voorraad.tenant.TenantTx
import org.springframework.stereotype.Service
import java.time.Clock
import java.util.UUID

@Service
class AuditService(private val events: AuditEventRepository, private val clock: Clock) {
    @TenantTx
    fun record(userId: UUID?, action: AuditAction, entity: String, entityId: UUID, before: String? = null, after: String? = null) {
        events.save(
            AuditEvent(
                practiceId = TenantContext.current(), userId = userId, action = action.code, entity = entity,
                entityId = entityId, before = before, after = after, at = clock.instant(),
            ),
        )
        AuditGuard.recorded(action.code)
    }
}
