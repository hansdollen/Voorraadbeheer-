// implements: [T6, AC11, AC13, AC14, AC20, A22, TH8, TH12]
package nl.voorraad.auth

import jakarta.servlet.http.Cookie
import nl.voorraad.support.MutableClock
import nl.voorraad.support.Pg
import nl.voorraad.support.SpringIT
import nl.voorraad.support.TestClockConfig
import nl.voorraad.support.Users
import org.junit.jupiter.api.Assertions.assertEquals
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
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.header
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import java.time.Duration

@AutoConfigureMockMvc
@Import(TestClockConfig::class)
class LoginTest : SpringIT() {
    @Autowired lateinit var mvc: MockMvc
    @Autowired lateinit var encoder: PasswordEncoder
    @Autowired lateinit var clock: MutableClock
    @Autowired lateinit var limiter: LoginRateLimiter

    @BeforeEach
    fun reset() {
        clock.advance(Duration.ofDays(1))
        limiter.clear()
    }

    /** Haalt een CSRF-token op zoals de SPA dat doet (cookie XSRF-TOKEN, header X-XSRF-TOKEN). */
    private fun csrf(session: MockHttpSession): String {
        val res = mvc.perform(get("/api/auth/csrf").session(session)).andExpect(status().isOk).andReturn().response
        return res.getCookie("XSRF-TOKEN")!!.value
    }

    private fun login(session: MockHttpSession, email: String, password: String, ip: String = "10.0.0.1"): ResultActions {
        val token = csrf(session)
        return mvc.perform(
            post("/api/auth/login").session(session).with { it.remoteAddr = ip; it }
                .cookie(Cookie("XSRF-TOKEN", token)).header("X-XSRF-TOKEN", token)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"email":"$email","password":"$password"}"""),
        )
    }

    @Test
    @DisplayName("A22: R2 logt in met juist wachtwoord; sessie geeft rol en praktijk; geen MFA nodig")
    fun loginOk() {
        val u = Users.create(encoder, role = "R2")
        val s = MockHttpSession()
        login(s, u.email.uppercase(), Users.PASSWORD).andExpect(status().isOk).andExpect(jsonPath("$.mfaRequired").value(false))
        mvc.perform(get("/api/auth/session").session(s)).andExpect(status().isOk)
            .andExpect(jsonPath("$.userId").value(u.id.toString()))
            .andExpect(jsonPath("$.role").value("R2"))
    }

    @Test
    @DisplayName("A22/TH8: onbekend e-mailadres en fout wachtwoord geven exact hetzelfde antwoord (geen enumeratie)")
    fun sameAnswer() {
        val u = Users.create(encoder)
        val a = login(MockHttpSession(), u.email, "fout-wachtwoord-123").andExpect(status().isUnauthorized).andReturn().response.contentAsString
        val b = login(MockHttpSession(), "bestaat-niet@praktijk.test", "fout-wachtwoord-123", ip = "10.0.0.2")
            .andExpect(status().isUnauthorized).andReturn().response.contentAsString
        assertEquals(a.replace(Regex("\"correlationId\":\"[^\"]*\""), ""), b.replace(Regex("\"correlationId\":\"[^\"]*\""), ""))
    }

    @Test
    @DisplayName("AC11: 5 foute pogingen binnen 1 min, 6e met juist wachtwoord -> 429 + Retry-After; na 15 min weer ok; audit auth.login_failed")
    fun rateLimit() {
        val u = Users.create(encoder)
        repeat(5) { login(MockHttpSession(), u.email, "fout-$it-wachtwoord").andExpect(status().isUnauthorized) }
        login(MockHttpSession(), u.email, Users.PASSWORD).andExpect(status().isTooManyRequests).andExpect(header().exists("Retry-After"))
        clock.advance(Duration.ofMinutes(14).plusSeconds(59))
        login(MockHttpSession(), u.email, Users.PASSWORD).andExpect(status().isTooManyRequests)
        clock.advance(Duration.ofSeconds(1))
        login(MockHttpSession(), u.email, Users.PASSWORD).andExpect(status().isOk)
        Pg.owner().use { c ->
            val rs = c.createStatement().executeQuery("SELECT count(*) FROM audit_event WHERE action = 'auth.login_failed' AND user_id = '${u.id}'")
            rs.next()
            assertEquals(5, rs.getInt(1))
        }
    }

    @Test
    @DisplayName("AC11: 4 foute pogingen blokkeren niet; ander IP telt apart (account+IP)")
    fun rateLimitBoundary() {
        val u = Users.create(encoder)
        repeat(4) { login(MockHttpSession(), u.email, "fout-$it-wachtwoord").andExpect(status().isUnauthorized) }
        login(MockHttpSession(), u.email, Users.PASSWORD).andExpect(status().isOk)
        val v = Users.create(encoder)
        repeat(5) { login(MockHttpSession(), v.email, "fout-$it-wachtwoord").andExpect(status().isUnauthorized) }
        login(MockHttpSession(), v.email, Users.PASSWORD, ip = "10.9.9.9").andExpect(status().isOk)
    }

    @Test
    @DisplayName("AC11: pogingen ouder dan 1 minuut tellen niet mee")
    fun rateLimitWindow() {
        val u = Users.create(encoder)
        repeat(4) { login(MockHttpSession(), u.email, "fout-$it-wachtwoord").andExpect(status().isUnauthorized) }
        clock.advance(Duration.ofSeconds(61))
        login(MockHttpSession(), u.email, "fout-5-wachtwoord").andExpect(status().isUnauthorized)
        login(MockHttpSession(), u.email, Users.PASSWORD).andExpect(status().isOk)
    }

    @Test
    @DisplayName("AC13: sessie-idle 2 uur; absolute grens 12 uur: 11:59 ok, 12:00 -> 401")
    fun sessionLifetime() {
        val u = Users.create(encoder)
        val s = MockHttpSession()
        login(s, u.email, Users.PASSWORD).andExpect(status().isOk)
        assertEquals(7200, s.maxInactiveInterval)
        clock.advance(Duration.ofHours(11).plusMinutes(59))
        mvc.perform(get("/api/auth/session").session(s)).andExpect(status().isOk)
        clock.advance(Duration.ofMinutes(1))
        mvc.perform(get("/api/auth/session").session(s)).andExpect(status().isUnauthorized)
    }

    @Test
    @DisplayName("AC14: muterend verzoek zonder CSRF-header -> 403; met header -> ok; na logout -> 401")
    fun csrfFlow() {
        val u = Users.create(encoder)
        val s = MockHttpSession()
        login(s, u.email, Users.PASSWORD).andExpect(status().isOk)
        mvc.perform(post("/api/auth/logout").session(s)).andExpect(status().isForbidden)
        val token = csrf(s)
        mvc.perform(post("/api/auth/logout").session(s).cookie(Cookie("XSRF-TOKEN", token)).header("X-XSRF-TOKEN", token))
            .andExpect(status().isNoContent)
        mvc.perform(get("/api/auth/session").session(s)).andExpect(status().isUnauthorized)
    }

    @Test
    @DisplayName("AC14: login zelf vereist ook een CSRF-token")
    fun loginNeedsCsrf() {
        val u = Users.create(encoder)
        mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON).content("""{"email":"${u.email}","password":"${Users.PASSWORD}"}"""))
            .andExpect(status().isForbidden)
    }

    @Test
    @DisplayName("AC20: gedeactiveerde gebruiker kan niet inloggen; open sessie wordt bij volgend request 401")
    fun deactivated() {
        val u = Users.create(encoder)
        val s = MockHttpSession()
        login(s, u.email, Users.PASSWORD).andExpect(status().isOk)
        Pg.owner().use { it.createStatement().executeUpdate("UPDATE app_user SET status = 'deactivated' WHERE id = '${u.id}'") }
        mvc.perform(get("/api/auth/session").session(s)).andExpect(status().isUnauthorized)
        login(MockHttpSession(), u.email, Users.PASSWORD, ip = "10.0.0.3").andExpect(status().isUnauthorized)
    }

    @Test
    @DisplayName("A22: niet ingelogd -> 401 JSON op beschermde routes (geen redirect)")
    fun anon401() {
        mvc.perform(get("/api/auth/session")).andExpect(status().isUnauthorized).andExpect(jsonPath("$.code").value("niet_ingelogd"))
        mvc.perform(get("/api/invoices")).andExpect(status().isUnauthorized)
    }
}
