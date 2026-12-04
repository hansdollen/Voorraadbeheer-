// implements: [T14, AC38, DR4]
package nl.voorraad.invoice

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

class SumCheckTest {
    private fun lines(n: Int, each: Long) = List<Long?>(n) { each }

    @Test
    @DisplayName("AC38/DR4: 10 regels verschil 5 ct ok, 6 ct mismatch; 3 regels 3 ct ok, 4 ct mismatch")
    fun boundaries() {
        assertEquals("ok", SumCheck.check(lines(10, 100), 1005))
        assertEquals("ok", SumCheck.check(lines(10, 100), 995))
        assertEquals("mismatch", SumCheck.check(lines(10, 100), 1006))
        assertEquals("mismatch", SumCheck.check(lines(10, 100), 994))
        assertEquals("ok", SumCheck.check(lines(3, 100), 303))
        assertEquals("mismatch", SumCheck.check(lines(3, 100), 304))
        assertEquals("ok", SumCheck.check(lines(20, 100), 2005))
        assertEquals("mismatch", SumCheck.check(lines(20, 100), 2006))
        assertEquals("ok", SumCheck.check(listOf(6950L, 2500L, 750L, -100L), 10100))
    }

    @Test
    @DisplayName("AC38/DR4: totaal niet gelezen of een regeltotaal ontbreekt of geen regels -> unknown")
    fun unknown() {
        assertEquals("unknown", SumCheck.check(lines(3, 100), null))
        assertEquals("unknown", SumCheck.check(listOf(100L, null), 200))
        assertEquals("unknown", SumCheck.check(emptyList(), 0))
    }
}
