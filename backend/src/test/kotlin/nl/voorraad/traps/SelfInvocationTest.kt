// implements: [T5, T8] — stack-trap @Transactional self-invocation: een @TenantTx/@SystemTx-methode wordt nooit vanuit de eigen klasse aangeroepen
package nl.voorraad.traps

import com.tngtech.archunit.core.importer.ClassFileImporter
import com.tngtech.archunit.core.importer.ImportOption
import nl.voorraad.tenant.SystemTx
import nl.voorraad.tenant.TenantTx
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

class SelfInvocationTest {
    @Test
    @DisplayName("trap: geen self-invocation van transactionele methoden (anders geen transactie en geen app.practice_id)")
    fun noSelfInvocation() {
        val main = ClassFileImporter().withImportOption(ImportOption.DoNotIncludeTests()).importPackages("nl.voorraad")
        val violations = main.flatMap { c ->
            c.methods.filter { it.isAnnotatedWith(TenantTx::class.java) || it.isAnnotatedWith(SystemTx::class.java) }
                // Kotlin-bridges foo$default krijgen de proxy als receiver mee: geen self-invocation
                .flatMap { m -> m.callsOfSelf.filter { it.originOwner == c && !it.origin.name.endsWith("\$default") }.map { "${c.simpleName}.${it.origin.name} -> ${m.name}" } }
        }
        assertEquals(emptyList<String>(), violations)
    }
}
