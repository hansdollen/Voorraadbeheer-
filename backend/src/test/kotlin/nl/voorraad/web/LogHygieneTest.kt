// implements: [T5, AC9, observability.logs]
package nl.voorraad.web

import nl.voorraad.support.SpringIT
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.system.CapturedOutput
import org.springframework.boot.test.system.OutputCaptureExtension
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post

@AutoConfigureMockMvc
@ExtendWith(OutputCaptureExtension::class)
class LogHygieneTest : SpringIT() {
    @Autowired lateinit var mvc: MockMvc

    @Test
    @DisplayName("AC9: fout-log bevat correlation-id maar geen e-mail, naam, token, bestandsnaam of request-body (canary bewijst dat de log gezien wordt)")
    fun noPiiInLogs(out: CapturedOutput) {
        mvc.perform(
            post("/test/boom?token=SECRET-TOKEN-123")
                .header("X-Correlation-Id", "11111111-2222-3333-4444-555555555555")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"email":"jan.jansen@praktijk.nl","name":"Jan Jansen","file":"factuur-jansen.pdf"}"""),
        )
        val log = out.all
        assertTrue(log.contains("LOG-CANARY-boom"), "canary ontbreekt: test ziet de logbron niet")
        assertTrue(log.contains("11111111-2222-3333-4444-555555555555"), "correlation-id ontbreekt in log")
        listOf("jan.jansen@praktijk.nl", "Jan Jansen", "factuur-jansen.pdf", "SECRET-TOKEN-123").forEach {
            assertFalse(log.contains(it), "log bevat '$it'")
        }
    }
}
