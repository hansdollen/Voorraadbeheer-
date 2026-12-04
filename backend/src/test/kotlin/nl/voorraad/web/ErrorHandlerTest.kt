// implements: [T5, AC8, errors.status_map]
package nl.voorraad.web

import nl.voorraad.support.SpringIT
import org.hamcrest.Matchers.matchesPattern
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.header
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status

@AutoConfigureMockMvc
class ErrorHandlerTest : SpringIT() {
    @Autowired lateinit var mvc: MockMvc

    private fun postJson(path: String, body: String) =
        mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON).content(body))

    @Test
    @DisplayName("AC8: onbekend veld -> 400 met veld en Nederlandse reden")
    fun unknownField() {
        postJson("/test/echo", """{"name":"a","qty":"1","extra":1}""")
            .andExpect(status().isBadRequest)
            .andExpect(jsonPath("$.code").value("validatie"))
            .andExpect(jsonPath("$.field").value("extra"))
            .andExpect(jsonPath("$.message").value("Onbekend veld"))
    }

    @Test
    @DisplayName("AC8: ontbrekend verplicht getal -> 400 met veld, nooit stil 0")
    fun missingField() {
        postJson("/test/echo", """{"name":"a"}""")
            .andExpect(status().isBadRequest)
            .andExpect(jsonPath("$.field").value("qty"))
            .andExpect(jsonPath("$.message").value("Verplicht veld ontbreekt"))
    }

    @Test
    @DisplayName("AC8: bean-validatie -> 400 met veld en reden")
    fun beanValidation() {
        postJson("/test/echo", """{"name":"","qty":"1"}""")
            .andExpect(status().isBadRequest)
            .andExpect(jsonPath("$.field").value("name"))
    }

    @Test
    @DisplayName("status_map: unique-violation in de database -> 409, check-violation -> 422, niet 500")
    fun constraintMapping() {
        mvc.perform(post("/test/unique")).andExpect(status().isConflict).andExpect(jsonPath("$.code").value("conflict"))
        mvc.perform(post("/test/check")).andExpect(status().isUnprocessableContent).andExpect(jsonPath("$.code").value("bedrijfsregel"))
    }

    @Test
    @DisplayName("status_map: onverwachte fout -> 500 met correlation-id, geen stacktrace of interne tekst")
    fun unexpected() {
        mvc.perform(post("/test/boom"))
            .andExpect(status().isInternalServerError)
            .andExpect(jsonPath("$.correlationId").value(matchesPattern("[0-9a-f-]{36}")))
            .andExpect(jsonPath("$.message").value("Er ging iets mis. Noem deze code bij contact met support."))
            .andExpect(header().exists("X-Correlation-Id"))
    }

    @Test
    @DisplayName("status_map: niet gevonden -> 404")
    fun notFound() {
        mvc.perform(post("/test/missing")).andExpect(status().isNotFound).andExpect(jsonPath("$.code").value("niet_gevonden"))
    }
}
