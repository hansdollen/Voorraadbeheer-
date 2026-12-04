// implements: [T7, AC15, AC16, A22, AS18]
package nl.voorraad.auth

import jakarta.servlet.http.Cookie
import nl.voorraad.support.MutableClock
import nl.voorraad.support.Pg
import nl.voorraad.support.SpringIT
import nl.voorraad.support.TestClockConfig
import nl.voorraad.support.Users
import org.junit.jupiter.api.Assertions.assertArrayEquals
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
import tools.jackson.databind.json.JsonMapper
import java.time.Duration

@AutoConfigureMockMvc
@Import(TestClockConfig::class)
class MfaTest : SpringIT() {
    @Autowired lateinit var mvc: MockMvc
    @Autowired lateinit var encoder: PasswordEncoder
    @Autowired lateinit var clock: MutableClock
    @Autowired lateinit var limiter: LoginRateLimiter
    @Autowired lateinit var crypto: SecretCrypto
    @Autowired lateinit var json: JsonMapper

    @BeforeEach
    fun reset() {
        clock.advance(Duration.ofDays(1))
        limiter.clear()
    }

    private fun token(s: MockHttpSession) =
        mvc.perform(get("/api/auth/csrf").session(s)).andReturn().response.getCookie("XSRF-TOKEN")!!.value

    private fun postJson(s: MockHttpSession, path: String, body: String): ResultActions {
        val t = token(s)
        return mvc.perform(post(path).session(s).cookie(Cookie("XSRF-TOKEN", t)).header("X-XSRF-TOKEN", t).contentType(MediaType.APPLICATION_JSON).content(body))
    }

    private fun login(s: MockHttpSession, email: String) =
        postJson(s, "/api/auth/login", """{"email":"$email","password":"${Users.PASSWORD}"}""")

    @Test
    @DisplayName("AC15: R1 zonder TOTP: na wachtwoord alleen mfa/setup + verify; andere routes 401 tot verify slaagt")
    fun r1MustSetUp() {
        val u = Users.create(encoder, role = "R1")
        val s = MockHttpSession()
        login(s, u.email).andExpect(status().isOk).andExpect(jsonPath("$.mfaRequired").value(true)).andExpect(jsonPath("$.mfaSetupRequired").value(true))
        mvc.perform(get("/api/settings").session(s)).andExpect(status().isUnauthorized).andExpect(jsonPath("$.code").value("mfa_vereist"))
        val setup = postJson(s, "/api/auth/mfa/setup", "{}").andExpect(status().isOk).andReturn().response.contentAsString
        val secret = json.readTree(setup).get("secret").asString()
        val uri = json.readTree(setup).get("otpauthUri").asString()
        assert(uri.startsWith("otpauth://totp/") && uri.contains("secret=$secret")) { uri }
        postJson(s, "/api/auth/mfa/verify", """{"code":"${Totp.code(secret, clock.instant())}"}""").andExpect(status().isOk)
        mvc.perform(get("/api/auth/session").session(s)).andExpect(jsonPath("$.mfaPending").value(false))
        mvc.perform(get("/api/settings").session(s)).andExpect { assert(it.response.status != 401) { "nog 401 na verify" } }
    }

    @Test
    @DisplayName("AC15: R2 zonder TOTP heeft na wachtwoord volledige toegang")
    fun r2NoMfa() {
        val u = Users.create(encoder, role = "R2")
        val s = MockHttpSession()
        login(s, u.email).andExpect(jsonPath("$.mfaRequired").value(false))
        mvc.perform(get("/api/auth/session").session(s)).andExpect(jsonPath("$.mfaPending").value(false))
    }

    @Test
    @DisplayName("AC15: R1 met TOTP: setup opnieuw geweigerd (422), verify met fout code 401, met juiste code ok")
    fun r1Existing() {
        val secret = Totp.newSecret()
        val u = Users.create(encoder, role = "R1", totpSecretEnc = crypto.encrypt(secret.toByteArray()))
        val s = MockHttpSession()
        login(s, u.email).andExpect(jsonPath("$.mfaRequired").value(true)).andExpect(jsonPath("$.mfaSetupRequired").value(false))
        postJson(s, "/api/auth/mfa/setup", "{}").andExpect(status().isUnprocessableContent)
        postJson(s, "/api/auth/mfa/verify", """{"code":"000000"}""").andExpect(status().isUnauthorized)
        postJson(s, "/api/auth/mfa/verify", """{"code":"${Totp.code(secret, clock.instant())}"}""").andExpect(status().isOk)
    }

    @Test
    @DisplayName("AC16: code van vorige, huidige en volgende 30s-stap geaccepteerd; 2 stappen terug of vooruit geweigerd")
    fun window() {
        val secret = Totp.newSecret()
        val now = clock.instant()
        for (step in listOf(-1L, 0L, 1L)) assert(Totp.verify(secret, Totp.code(secret, now.plusSeconds(30 * step)), now)) { "stap $step" }
        assertFalse(Totp.verify(secret, Totp.code(secret, now.minusSeconds(60)), now))
        assertFalse(Totp.verify(secret, Totp.code(secret, now.plusSeconds(60)), now))
    }

    @Test
    @DisplayName("AC16: RFC 6238-testvector (SHA-1, T=59 s -> 287082)")
    fun rfcVector() {
        // RFC 6238 appendix B: sleutel "12345678901234567890", 8 cijfers 94287082 -> laatste 6 = 287082
        val base32 = Totp.base32("12345678901234567890".toByteArray())
        assertEquals("287082", Totp.code(base32, java.time.Instant.ofEpochSecond(59)))
    }

    @Test
    @DisplayName("AC16: secret staat als AES-GCM-ciphertext in de database en is terug te ontsleutelen")
    fun encryptedAtRest() {
        val u = Users.create(encoder, role = "R1")
        val s = MockHttpSession()
        login(s, u.email)
        val secret = json.readTree(postJson(s, "/api/auth/mfa/setup", "{}").andReturn().response.contentAsString).get("secret").asString()
        val stored = Pg.owner().use { c ->
            c.createStatement().executeQuery("SELECT totp_secret_enc FROM app_user WHERE id = '${u.id}'").use { it.next(); it.getBytes(1) }
        }
        assertFalse(String(stored, Charsets.ISO_8859_1).contains(secret), "secret staat leesbaar in de database")
        assertArrayEquals(secret.toByteArray(), crypto.decrypt(stored))
        // zelfde invoer, andere IV -> andere ciphertext
        assertFalse(crypto.encrypt(secret.toByteArray()).contentEquals(crypto.encrypt(secret.toByteArray())))
    }

    @Test
    @DisplayName("TH8: 5 foute MFA-codes -> 429 (zelfde limiet als wachtwoord)")
    fun mfaRateLimit() {
        val secret = Totp.newSecret()
        val u = Users.create(encoder, role = "R1", totpSecretEnc = crypto.encrypt(secret.toByteArray()))
        val s = MockHttpSession()
        login(s, u.email)
        repeat(5) { postJson(s, "/api/auth/mfa/verify", """{"code":"00000$it"}""").andExpect(status().isUnauthorized) }
        postJson(s, "/api/auth/mfa/verify", """{"code":"${Totp.code(secret, clock.instant())}"}""").andExpect(status().isTooManyRequests)
    }
}
