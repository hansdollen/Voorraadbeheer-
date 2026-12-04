// implements: [T5, AS7, DR4] — stack-trap geld
package nl.voorraad.traps

import com.tngtech.archunit.core.importer.ClassFileImporter
import com.tngtech.archunit.core.importer.ImportOption
import com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses
import nl.voorraad.common.Money
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import java.math.BigDecimal

class MoneyTrapTest {
    @ParameterizedTest(name = "DR4: {0} x {1} ct = {2} ct (half-up)")
    @CsvSource(
        "10, 695, 6950",
        "2, 1250, 2500",
        "0.5, 1, 1",      // banker's rounding zou 0 geven
        "2.5, 1, 3",      // banker's rounding zou 2 geven
        "-0.5, 1, -1",    // creditnota: half-up = weg van nul
        "0.333, 300, 100",
        "1.005, 100, 101",
    )
    fun halfUp(qty: String, cents: Long, expected: Long) {
        assertEquals(expected, Money.lineTotalCents(BigDecimal(qty), cents))
    }

    @Test
    @DisplayName("AS7: overflow bij qty x prijs geeft fout i.p.v. stil omslaan")
    fun overflow() {
        assertThrows<ArithmeticException> { Money.lineTotalCents(BigDecimal("10000000"), Long.MAX_VALUE / 2) }
    }

    @Test
    @DisplayName("trap: BigDecimal vergelijken met compareTo (2.0 == 2.00), niet equals")
    fun compareNotEquals() {
        assertEquals(true, Money.sameQuantity(BigDecimal("2.0"), BigDecimal("2.00")))
    }

    @Test
    @DisplayName("trap: productiecode gebruikt nooit new BigDecimal(double) of double/float voor geld")
    fun noDoubleConstructor() {
        val main = ClassFileImporter().withImportOption(ImportOption.DoNotIncludeTests()).importPackages("nl.voorraad")
        noClasses().should().callConstructor(BigDecimal::class.java, Double::class.javaPrimitiveType)
            .check(main)
        noClasses().should().callMethod(BigDecimal::class.java, "valueOf", Double::class.javaPrimitiveType)
            .check(main)
    }
}
