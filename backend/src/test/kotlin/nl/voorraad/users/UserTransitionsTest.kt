// implements: [T9, A20, AC20] — statusovergangen: uitnodiging niet omzeilen, heractiveren alleen met wachtwoord
package nl.voorraad.users

import nl.voorraad.support.MutableClock
import nl.voorraad.support.Pg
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
import org.springframework.http.HttpMethod.PATCH
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status

@AutoConfigureMockMvc
@Import(TestClockConfig::class)
class UserTransitionsTest : SpringIT() {
    @Autowired lateinit var mvc: MockMvc
    @Autowired lateinit var encoder: PasswordEncoder
    @Autowired lateinit var clock: MutableClock

    @Test
    @DisplayName("A20: uitgenodigde gebruiker direct op active zetten -> 422 (uitnodiging niet omzeilen); intrekken (deactivated) mag")
    fun invitedCannotBeActivated() {
        val owner = Users.create(encoder, role = "R1")
        val invited = Users.create(encoder, role = "R2", status = "invited", practiceId = owner.practiceId)
        val so = Sessions.of(owner, "R1", clock)
        Sessions.send(mvc, PATCH, "/api/users/${invited.id}", so, """{"status":"active"}""").andExpect(status().isUnprocessableContent)
        Sessions.send(mvc, PATCH, "/api/users/${invited.id}", so, """{"status":"deactivated"}""").andExpect(status().isOk)
    }

    @Test
    @DisplayName("AC20: gedeactiveerde gebruiker met wachtwoord heractiveren -> 200; zonder wachtwoord -> 422; status 'invited' zetten -> 400")
    fun reactivate() {
        val owner = Users.create(encoder, role = "R1")
        val gone = Users.create(encoder, role = "R2", status = "deactivated", practiceId = owner.practiceId)
        val so = Sessions.of(owner, "R1", clock)
        Sessions.send(mvc, PATCH, "/api/users/${gone.id}", so, """{"status":"active"}""").andExpect(status().isOk).andExpect(jsonPath("$.status").value("active"))
        val noPassword = Users.create(encoder, role = "R2", status = "deactivated", practiceId = owner.practiceId)
        Pg.owner().use { c -> c.prepareStatement("UPDATE app_user SET password_hash = NULL WHERE id = ?").use { it.setObject(1, noPassword.id); it.executeUpdate() } }
        Sessions.send(mvc, PATCH, "/api/users/${noPassword.id}", so, """{"status":"active"}""").andExpect(status().isUnprocessableContent)
        Sessions.send(mvc, PATCH, "/api/users/${gone.id}", so, """{"status":"invited"}""").andExpect(status().isBadRequest).andExpect(jsonPath("$.field").value("status"))
    }

    @Test
    @DisplayName("T9: onbekende route -> 404 JSON (niet 500)")
    fun unknownRoute() {
        val owner = Users.create(encoder, role = "R1")
        Sessions.send(mvc, GET, "/api/bestaat-niet", Sessions.of(owner, "R1", clock)).andExpect(status().isNotFound).andExpect(jsonPath("$.code").value("niet_gevonden"))
    }
}
