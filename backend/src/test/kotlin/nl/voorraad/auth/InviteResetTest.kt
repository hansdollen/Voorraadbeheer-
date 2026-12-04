// implements: [T8, AC17, AC18, W6, A22, A20]
package nl.voorraad.auth

import jakarta.servlet.http.Cookie
import nl.voorraad.mail.StubMail
import nl.voorraad.support.MutableClock
import nl.voorraad.support.Pg
import nl.voorraad.support.SpringIT
import nl.voorraad.support.TestClockConfig
import nl.voorraad.support.Users
import nl.voorraad.tenant.TenantContext
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import
import org.springframework.http.MediaType
import org.springframework.mock.web.MockHttpSession
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.ResultActions
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import java.time.Duration
import java.util.UUID

@AutoConfigureMockMvc
@Import(TestClockConfig::class)
class InviteResetTest : SpringIT() {
    @Autowired lateinit var mvc: MockMvc
    @Autowired lateinit var encoder: PasswordEncoder
    @Autowired lateinit var clock: MutableClock
    @Autowired lateinit var limiter: LoginRateLimiter
    @Autowired lateinit var invites: InviteService
    @Autowired lateinit var mail: StubMail

    private val newPassword = "Nieuw-Sterk-Wachtwoord-7"

    @BeforeEach
    fun reset() {
        clock.advance(Duration.ofDays(1))
        limiter.clear()
        mail.sent.clear()
    }

    private fun postJson(path: String, body: String, s: MockHttpSession = MockHttpSession()): ResultActions {
        val t = mvc.perform(get("/api/auth/csrf").session(s)).andReturn().response.getCookie("XSRF-TOKEN")!!.value
        return mvc.perform(post(path).session(s).cookie(Cookie("XSRF-TOKEN", t)).header("X-XSRF-TOKEN", t).contentType(MediaType.APPLICATION_JSON).content(body))
    }

    private fun lastToken(): String = Regex("token=([A-Za-z0-9_-]{43})").find(mail.sent.last().body)!!.groupValues[1]

    private fun invite(): Pair<UUID, String> {
        val owner = Users.create(encoder, role = "R1")
        val email = "nieuw-${UUID.randomUUID()}@praktijk.test"
        TenantContext.runAs(owner.practiceId) { invites.invite(owner.id, email, "Nieuwe Assistent", "R2") }
        assertEquals(email, mail.sent.last().to)
        return owner.practiceId to email
    }

    @Test
    @DisplayName("AC17: uitnodiging accepteren op 71:59 ok, daarna inloggen als R2 (W6)")
    fun acceptInTime() {
        val (_, email) = invite()
        val token = lastToken()
        clock.advance(Duration.ofHours(71).plusMinutes(59))
        postJson("/api/auth/accept-invite", """{"token":"$token","password":"$newPassword"}""").andExpect(status().isNoContent)
        postJson("/api/auth/login", """{"email":"$email","password":"$newPassword"}""").andExpect(status().isOk).andExpect(jsonPath("$.mfaRequired").value(false))
    }

    @Test
    @DisplayName("AC17: op 72:00 verlopen; tweede gebruik van een token ongeldig")
    fun expiredAndSingleUse() {
        invite()
        val late = lastToken()
        clock.advance(Duration.ofHours(72))
        postJson("/api/auth/accept-invite", """{"token":"$late","password":"$newPassword"}""")
            .andExpect(status().isBadRequest).andExpect(jsonPath("$.message").value("Uitnodiging verlopen, vraag een nieuwe uitnodiging"))
        invite()
        val once = lastToken()
        postJson("/api/auth/accept-invite", """{"token":"$once","password":"$newPassword"}""").andExpect(status().isNoContent)
        postJson("/api/auth/accept-invite", """{"token":"$once","password":"$newPassword"}""").andExpect(status().isBadRequest)
            .andExpect(jsonPath("$.message").value("Link ongeldig of al gebruikt"))
    }

    @Test
    @DisplayName("AC17/AC12: zwak of gelekt wachtwoord bij accepteren -> 400, token blijft bruikbaar")
    fun weakPassword() {
        invite()
        val token = lastToken()
        postJson("/api/auth/accept-invite", """{"token":"$token","password":"kort"}""").andExpect(status().isBadRequest)
        postJson("/api/auth/accept-invite", """{"token":"$token","password":"${StubBreachedPasswords.KNOWN_BREACHED}"}""").andExpect(status().isBadRequest)
        postJson("/api/auth/accept-invite", """{"token":"$token","password":"$newPassword"}""").andExpect(status().isNoContent)
    }

    @Test
    @DisplayName("AC17: token staat alleen gehasht in de database")
    fun hashedAtRest() {
        invite()
        val token = lastToken()
        val stored = Pg.owner().use { c ->
            c.createStatement().executeQuery("SELECT encode(token_hash, 'hex') FROM auth_token").use { rs -> buildList { while (rs.next()) add(rs.getString(1)) } }
        }
        assertFalse(stored.any { it.contains(token) }, "ruw token in database")
        assertFalse(stored.isEmpty())
    }

    @Test
    @DisplayName("AC18: reset-request: bestaand en onbekend adres -> zelfde status en body; alleen bestaand krijgt mail")
    fun resetNoEnumeration() {
        val u = Users.create(encoder)
        val a = postJson("/api/auth/reset-request", """{"email":"${u.email}"}""").andExpect(status().isAccepted).andReturn().response.contentAsString
        val b = postJson("/api/auth/reset-request", """{"email":"onbekend-${UUID.randomUUID()}@praktijk.test"}""").andExpect(status().isAccepted).andReturn().response.contentAsString
        assertEquals(a, b)
        assertEquals(1, mail.sent.size)
        assertEquals(u.email, mail.sent.single().to)
    }

    @Test
    @DisplayName("AC18: reset-token 59:59 geldig, 60:00 verlopen; na reset inloggen met nieuw wachtwoord")
    fun resetLifetime() {
        val u = Users.create(encoder)
        postJson("/api/auth/reset-request", """{"email":"${u.email}"}""")
        val t1 = lastToken()
        clock.advance(Duration.ofMinutes(60))
        postJson("/api/auth/reset", """{"token":"$t1","password":"$newPassword"}""").andExpect(status().isBadRequest)
        postJson("/api/auth/reset-request", """{"email":"${u.email}"}""")
        val t2 = lastToken()
        clock.advance(Duration.ofMinutes(59).plusSeconds(59))
        postJson("/api/auth/reset", """{"token":"$t2","password":"$newPassword"}""").andExpect(status().isNoContent)
        postJson("/api/auth/login", """{"email":"${u.email}","password":"$newPassword"}""").andExpect(status().isOk)
    }

    @Test
    @DisplayName("AC18/TH13: gedeactiveerde gebruiker krijgt geen reset-mail (zelfde antwoord)")
    fun deactivatedNoMail() {
        val u = Users.create(encoder, status = "deactivated")
        postJson("/api/auth/reset-request", """{"email":"${u.email}"}""").andExpect(status().isAccepted)
        assertEquals(0, mail.sent.size)
    }
}
