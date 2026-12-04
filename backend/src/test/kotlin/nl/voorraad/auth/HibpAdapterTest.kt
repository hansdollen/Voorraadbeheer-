// implements: [T6, AC12] — k-anonimiteit: alleen de eerste 5 hex-tekens van SHA-1 verlaten het systeem
package nl.voorraad.auth

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

class HibpAdapterTest {
    @Test
    @DisplayName("AC12: adapter vraagt range op met 5-teken prefix en matcht de suffix uit het antwoord")
    fun kAnonymity() {
        val asked = mutableListOf<String>()
        // SHA-1("password") = 5BAA61E4C9B93F3F0682250B6CF8331B7EE68FD8
        val adapter = HibpBreachedPasswords { prefix ->
            asked += prefix
            "1E4C9B93F3F0682250B6CF8331B7EE68FD8:3861493\r\n0018A45C4D1DEF81644B54AB7F969B88D65:1"
        }
        assertTrue(adapter.isBreached("password"))
        assertEquals(listOf("5BAA6"), asked)
        assertFalse(HibpBreachedPasswords { "0018A45C4D1DEF81644B54AB7F969B88D65:1" }.isBreached("password"))
    }
}
