// implements: [TH11, AC26, S3, T22] — CSP staat de bestandsviewer toe (img/frame van de opslag-origin), verder niets inline
package nl.voorraad.security

import nl.voorraad.support.SpringIT
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get

@AutoConfigureMockMvc
class CspFileOriginTest : SpringIT() {
    @Autowired lateinit var mvc: MockMvc

    @Test
    @DisplayName("AC55 TH11: CSP heeft img-src en frame-src met alleen 'self' + bestands-origin; geen unsafe-inline; object-src none")
    fun csp() {
        val csp = mvc.perform(get("/api/auth/csrf")).andReturn().response.getHeader("Content-Security-Policy")!!
        val parts = csp.split(";").map { it.trim() }
        assertTrue("img-src 'self' https://files.voorraad.test" in parts, csp)
        assertTrue("frame-src https://files.voorraad.test" in parts, csp)
        assertTrue("default-src 'self'" in parts, csp)
        assertTrue("object-src 'none'" in parts, csp)
        assertFalse(csp.contains("unsafe-inline"), csp)
        assertFalse(csp.contains("*"), csp)
    }
}
