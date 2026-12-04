// implements: [A21, S7, T23] — GET /api/me: eigen gegevens voor "Mijn gegevens"; alleen de eigen rij
package nl.voorraad.users

import nl.voorraad.support.MutableClock
import nl.voorraad.support.Sessions
import nl.voorraad.support.SpringIT
import nl.voorraad.support.TestClockConfig
import nl.voorraad.support.Users
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import
import org.springframework.http.HttpMethod.GET
import org.springframework.mock.web.MockHttpSession
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status

@AutoConfigureMockMvc
@Import(TestClockConfig::class)
class MeReadTest : SpringIT() {
    @Autowired lateinit var mvc: MockMvc
    @Autowired lateinit var encoder: PasswordEncoder
    @Autowired lateinit var clock: MutableClock

    @Test
    @DisplayName("A21: GET /api/me geeft de eigen naam, rol en notifyEmail; anoniem -> 401; wachtwoordhash en TOTP-geheim komen er nooit in")
    fun me() {
        val owner = Users.create(encoder, role = "R1")
        val assistant = Users.create(encoder, role = "R2", practiceId = owner.practiceId)
        val body = Sessions.send(mvc, GET, "/api/me", Sessions.of(assistant, "R2", clock)).andExpect(status().isOk)
            .andExpect(jsonPath("$.id").value(assistant.id.toString()))
            .andExpect(jsonPath("$.role").value("R2"))
            .andExpect(jsonPath("$.name").value("Test Gebruiker"))
            .andExpect(jsonPath("$.notifyEmail").exists())
            .andReturn().response.contentAsString
        org.junit.jupiter.api.Assertions.assertFalse(body.contains("password", ignoreCase = true) || body.contains("totp", ignoreCase = true), body)
        Sessions.send(mvc, GET, "/api/me", MockHttpSession()).andExpect(status().isUnauthorized)
    }
}
