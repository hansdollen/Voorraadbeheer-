// implements: [T4, AC3, AC5, TH1, TH6, P_sys]
package nl.voorraad.tenant

import nl.voorraad.db.Fixtures
import nl.voorraad.domain.ProductRepository
import nl.voorraad.support.Pg
import nl.voorraad.support.SpringIT
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.stereotype.Service
import java.util.UUID

@Service
class TenantProbe(private val products: ProductRepository) {
    @TenantTx(readOnly = true)
    fun productCount(): Long = products.count()

    @SystemTx(reason = "test: systeemtransactie zonder tenant ziet niets van tenant-tabellen")
    fun systemProductCount(): Long = products.count()
}

class TenantTransactionTest : SpringIT() {
    @Autowired lateinit var probe: TenantProbe

    @Test
    @DisplayName("AC3: transactie onder praktijk A ziet alleen producten van A (RLS via SET LOCAL)")
    fun onlyOwnRows() {
        val (a, _) = Pg.newPractice()
        val (b, _) = Pg.newPractice()
        Pg.owner().use { c -> Fixtures.product(c, a); Fixtures.product(c, a); Fixtures.product(c, b) }
        assertEquals(2L, TenantContext.runAs(a) { probe.productCount() })
        assertEquals(1L, TenantContext.runAs(b) { probe.productCount() })
    }

    @Test
    @DisplayName("AC5: tenant-transactie zonder praktijk-context wordt geweigerd (geen stille 0 of lek)")
    fun noContextRefused() {
        assertThrows<TenantMissingException> { probe.productCount() }
    }

    @Test
    @DisplayName("AC5/TH6: systeemtransactie (expliciet gemarkeerd) ziet 0 tenant-rijen")
    fun systemTxSeesNothing() {
        val (a, _) = Pg.newPractice()
        Pg.owner().use { c -> Fixtures.product(c, a) }
        assertEquals(0L, probe.systemProductCount())
    }

    @Test
    @DisplayName("TH6: geneste runAs met een andere praktijk wordt geweigerd; context is na afloop leeg")
    fun nestedOtherPracticeRefused() {
        val a = UUID.randomUUID()
        val b = UUID.randomUUID()
        assertThrows<IllegalStateException> { TenantContext.runAs(a) { TenantContext.runAs(b) { } } }
        assertNull(TenantContext.currentOrNull())
        TenantContext.runAs(a) { TenantContext.runAs(a) { assertEquals(a, TenantContext.current()) } }
        assertNull(TenantContext.currentOrNull())
    }
}
