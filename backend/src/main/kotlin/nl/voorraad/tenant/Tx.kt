// implements: [AC5, TH1, T4] — de enige twee transactie-annotaties in productiecode (architectuurtest)
package nl.voorraad.tenant

import org.springframework.core.annotation.AliasFor
import org.springframework.transaction.annotation.Transactional

const val TENANT_LABEL = "tenant"
const val SYSTEM_LABEL = "system"

/** Transactie onder de praktijk uit [TenantContext]; zonder context -> [TenantMissingException]. Rollback ook bij checked exceptions. */
@Target(AnnotationTarget.FUNCTION, AnnotationTarget.CLASS)
@Retention(AnnotationRetention.RUNTIME)
@MustBeDocumented
@Transactional(rollbackFor = [Exception::class], label = [TENANT_LABEL])
annotation class TenantTx(
    @get:AliasFor(annotation = Transactional::class, attribute = "readOnly")
    val readOnly: Boolean = false,
)

/** Transactie zonder praktijk (ziet 0 tenant-rijen door RLS). Alleen met reden én regel in system-tx-exemptions.txt. */
@Target(AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.RUNTIME)
@MustBeDocumented
@Transactional(rollbackFor = [Exception::class], label = [SYSTEM_LABEL])
annotation class SystemTx(val reason: String)
