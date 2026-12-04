// implements: [T5] — stack-trap: rollback ook bij checked exceptions; transactie loopt echt (geen self-invocation)
package nl.voorraad.traps

import nl.voorraad.db.Fixtures
import nl.voorraad.domain.ProductRepository
import nl.voorraad.domain.SupplierRepository
import nl.voorraad.domain.Supplier
import nl.voorraad.support.Pg
import nl.voorraad.support.SpringIT
import nl.voorraad.tenant.TenantContext
import nl.voorraad.tenant.TenantTx
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.stereotype.Service
import java.util.UUID

class CheckedFailure : Exception("checked")

@Service
class TxProbe(private val suppliers: SupplierRepository) {
    @TenantTx
    fun insertThenFail(practice: UUID, name: String) {
        suppliers.save(Supplier.new(practice, name))
        suppliers.flush()
        throw CheckedFailure()
    }

    @TenantTx(readOnly = true)
    fun countByName(name: String): Int = suppliers.findAll().count { it.name == name }
}

class TransactionTrapTest : SpringIT() {
    @Autowired lateinit var probe: TxProbe

    @Test
    @DisplayName("trap: @TenantTx rolt terug bij een checked exception (Spring-default doet dat niet)")
    fun checkedRollsBack() {
        val (p, _) = Pg.newPractice()
        val name = "Rollback ${UUID.randomUUID()}"
        TenantContext.runAs(p) {
            assertThrows<CheckedFailure> { probe.insertThenFail(p, name) }
            assertEquals(0, probe.countByName(name))
        }
    }
}
