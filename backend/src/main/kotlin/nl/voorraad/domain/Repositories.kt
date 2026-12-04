// implements: [E1, E2, E3, E4, E5, E6, E7, E8, E9, E10, E11, E12, E13, T4] — Spring Data; tenant-filter via RLS + TenantTransactionManager
package nl.voorraad.domain

import org.springframework.data.jpa.repository.JpaRepository
import java.util.UUID

interface PracticeRepository : JpaRepository<Practice, UUID>
interface AppUserRepository : JpaRepository<AppUser, UUID>
interface CategoryRepository : JpaRepository<Category, UUID>
interface SupplierRepository : JpaRepository<Supplier, UUID>
interface SupplierArticleRepository : JpaRepository<SupplierArticle, UUID>
interface ProductRepository : JpaRepository<Product, UUID>
interface InvoiceRepository : JpaRepository<Invoice, UUID>
interface InvoiceLineRepository : JpaRepository<InvoiceLine, UUID>
interface StockMovementRepository : JpaRepository<StockMovement, UUID>
interface StockCountRepository : JpaRepository<StockCount, UUID>
interface ConsumptionEstimateRepository : JpaRepository<ConsumptionEstimate, UUID>
interface AlertRepository : JpaRepository<Alert, UUID>
interface AuditEventRepository : JpaRepository<AuditEvent, UUID>
