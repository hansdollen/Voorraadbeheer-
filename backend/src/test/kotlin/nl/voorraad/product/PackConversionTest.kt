// implements: [T16, AC41, AC42, AC43, DR8]
package nl.voorraad.product

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.math.BigDecimal

class PackConversionTest {
    private fun d(s: String) = BigDecimal(s)

    @Test
    @DisplayName("AC41/DR8: merk P 10 doos x 1 = +10; merk C 5 doos x 2 = +10; 0,5 per verpakking: 3 -> 1,5; afronding op 3 decimalen half-up")
    fun receipt() {
        assertEquals(d("10.000"), PackConversion.receiptQty(d("10"), d("1"), creditNote = false))
        assertEquals(d("10.000"), PackConversion.receiptQty(d("5"), d("2"), creditNote = false))
        assertEquals(d("1.500"), PackConversion.receiptQty(d("3"), d("0.5"), creditNote = false))
        assertEquals(d("0.333"), PackConversion.receiptQty(d("1"), d("0.333333"), creditNote = false))
        assertEquals(d("0.334"), PackConversion.receiptQty(d("1"), d("0.3335"), creditNote = false))
    }

    @Test
    @DisplayName("AC43/DR8: creditnota C 1 doos (upp 2) -> -2, ook als het aantal al negatief op de regel staat")
    fun creditNote() {
        assertEquals(d("-2.000"), PackConversion.receiptQty(d("1"), d("2"), creditNote = true))
        assertEquals(d("-2.000"), PackConversion.receiptQty(d("-1"), d("2"), creditNote = true))
    }

    @Test
    @DisplayName("AC42/DR8: aantal per verpakking 0 of leeg -> 'vul aantal per verpakking in'; 0,5 en 10000 ok; 10001 ongeldig")
    fun unitsPerPack() {
        assertEquals(PackProblem.MISSING, PackConversion.problem(null))
        assertEquals(PackProblem.MISSING, PackConversion.problem(d("0")))
        assertEquals(PackProblem.MISSING, PackConversion.problem(d("-1")))
        assertNull(PackConversion.problem(d("0.5")))
        assertNull(PackConversion.problem(d("10000")))
        assertEquals(PackProblem.OUT_OF_RANGE, PackConversion.problem(d("10001")))
        assertEquals(PackProblem.OUT_OF_RANGE, PackConversion.problem(d("0.0000001")))
        assertThrows(IllegalArgumentException::class.java) { PackConversion.receiptQty(d("1"), d("0"), false) }
    }

    @Test
    @DisplayName("DR8: prijs per voorraadeenheid = prijs per besteleenheid / upp, half-up op hele centen")
    fun unitPrice() {
        assertEquals(695L, PackConversion.pricePerStockUnit(695, d("1")))
        assertEquals(695L, PackConversion.pricePerStockUnit(1390, d("2")))
        assertEquals(333L, PackConversion.pricePerStockUnit(1000, d("3")))
        assertEquals(2500L, PackConversion.pricePerStockUnit(1250, d("0.5")))
        assertEquals(1L, PackConversion.pricePerStockUnit(1, d("2")))
    }
}
