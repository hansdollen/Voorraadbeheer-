// implements: [T3, E1, E2, E3, E4, E5, E6, E7, E8, E9, E10, E11, E12, E13]
package nl.voorraad.db

import jakarta.persistence.EntityManager
import nl.voorraad.support.SpringIT
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired

class SchemaValidationTest : SpringIT() {
    @Autowired lateinit var em: EntityManager

    @Test
    @DisplayName("E1-E13: Hibernate valideert alle entities tegen de Flyway-migraties (ddl-auto=validate)")
    fun allEntitiesMapped() {
        // context start alleen als validate slaagt; daarnaast: precies de verwachte entities
        val names = em.metamodel.entities.map { it.name }.toSortedSet()
        assertEquals(
            sortedSetOf(
                "Alert", "AppUser", "AuditEvent", "Category", "ConsumptionEstimate", "Invoice", "InvoiceLine",
                "Practice", "Product", "StockCount", "StockMovement", "Supplier", "SupplierArticle",
            ),
            names,
        )
    }
}
