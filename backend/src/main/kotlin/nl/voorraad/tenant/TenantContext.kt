// implements: [TH1, TH6, P_sys, T4] — praktijk-context per request of per job; nooit stil wisselen
package nl.voorraad.tenant

import java.util.UUID

class TenantMissingException : RuntimeException("tenant-transactie zonder praktijk-context")

object TenantContext {
    private val holder = ThreadLocal<UUID?>()

    fun currentOrNull(): UUID? = holder.get()

    fun current(): UUID = holder.get() ?: throw TenantMissingException()

    /** Voert [block] uit onder [practiceId]. Een andere praktijk binnen een lopende context is een fout (TH6). */
    fun <T> runAs(practiceId: UUID, block: () -> T): T {
        val previous = holder.get()
        check(previous == null || previous == practiceId) { "praktijk-context wisselen binnen een context is niet toegestaan" }
        holder.set(practiceId)
        try {
            return block()
        } finally {
            if (previous == null) holder.remove() else holder.set(previous)
        }
    }
}
