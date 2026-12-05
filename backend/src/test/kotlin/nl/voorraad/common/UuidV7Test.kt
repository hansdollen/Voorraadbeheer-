// implements: [T3, DV55] — uuid v7: versie/variant, tijd voorop, strikt oplopend binnen dezelfde milliseconde
package nl.voorraad.common

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

class UuidV7Test {
    private fun ordered(a: java.util.UUID, b: java.util.UUID) =
        java.lang.Long.compareUnsigned(a.mostSignificantBits, b.mostSignificantBits).let { if (it != 0) it else java.lang.Long.compareUnsigned(a.leastSignificantBits, b.leastSignificantBits) } < 0

    @Test
    @DisplayName("E9 (id-volgorde tellingen, DV55): 10.000 id's in dezelfde ms en daarna een eerdere ms -> strikt oplopend (ook als tekst), versie 7, variant 2, tijd = ms")
    fun monotonic() {
        val ms = System.currentTimeMillis() + 3_600_000 // na alle eerder in deze JVM gemaakte id's
        val ids = (1..10_000).map { UuidV7.next(ms) } + UuidV7.next(ms - 5) + UuidV7.next(ms + 1)
        ids.zipWithNext().forEach { (a, b) -> assertTrue(ordered(a, b), "$a < $b"); assertTrue(a.toString() < b.toString()) }
        assertTrue(ids.all { it.version() == 7 && it.variant() == 2 })
        assertEquals(ms, ids.first().mostSignificantBits ushr 16)
        assertEquals(ms + 1, ids.last().mostSignificantBits ushr 16)
    }
}
