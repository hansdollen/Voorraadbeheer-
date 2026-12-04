// implements: [T4, AC5, TH1]
package nl.voorraad.tenant

import com.tngtech.archunit.core.domain.JavaClasses
import com.tngtech.archunit.core.importer.ClassFileImporter
import com.tngtech.archunit.core.importer.ImportOption
import com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses
import com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noMethods
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.transaction.annotation.Transactional

class TenantArchitectureTest {
    private val main: JavaClasses = ClassFileImporter()
        .withImportOption(ImportOption.DoNotIncludeTests())
        .importPackages("nl.voorraad")

    @Test
    @DisplayName("AC5: geen @Transactional direct in productiecode; alleen @TenantTx of @SystemTx (tenant-guard + rollbackFor)")
    fun noRawTransactional() {
        noMethods().should().beAnnotatedWith(Transactional::class.java).check(main)
        // de annotaties TenantTx/SystemTx zelf dragen @Transactional als meta-annotatie
        noClasses().that().areNotAnnotations().should().beAnnotatedWith(Transactional::class.java).check(main)
    }

    @Test
    @DisplayName("AC5: elke @SystemTx staat met reden op de exemptielijst; lijst groeit niet stil en bevat geen dode regels")
    fun systemTxExemptions() {
        val found = main.flatMap { c -> c.methods.filter { it.isAnnotatedWith(SystemTx::class.java) } }
            .associate { "${it.owner.name}#${it.name}" to it.getAnnotationOfType(SystemTx::class.java).reason }
        found.forEach { (m, reason) -> assertTrue(reason.isNotBlank(), "$m: @SystemTx zonder reden") }
        val listed = javaClass.getResource("/system-tx-exemptions.txt")!!.readText().lines()
            .map { it.substringBefore("#").trim() }.filter { it.isNotEmpty() }.toSet()
        assertEquals(listed, found.keys, "exemptielijst wijkt af van de code (spec-patch nodig voor nieuwe exempties)")
    }

    @Test
    @DisplayName("AC5: controllers en web-laag praten niet direct met repositories")
    fun webDoesNotUseRepositories() {
        noClasses().that().resideInAPackage("..web..")
            .should().dependOnClassesThat().haveSimpleNameEndingWith("Repository")
            .allowEmptyShould(true).check(main)
    }
}
