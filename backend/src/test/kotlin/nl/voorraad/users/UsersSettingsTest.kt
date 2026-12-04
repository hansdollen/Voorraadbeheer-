// implements: [T9, AC10, AC19, AC20, A17, A20, A21]
package nl.voorraad.users

import nl.voorraad.mail.StubMail
import nl.voorraad.support.MutableClock
import nl.voorraad.support.Pg
import nl.voorraad.support.Sessions
import nl.voorraad.support.SpringIT
import nl.voorraad.support.TestClockConfig
import nl.voorraad.support.Users
import nl.voorraad.tenant.TenantContext
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import
import org.springframework.http.HttpMethod.GET
import org.springframework.http.HttpMethod.PATCH
import org.springframework.http.HttpMethod.POST
import org.springframework.http.HttpMethod.PUT
import org.springframework.mock.web.MockHttpSession
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.ResultActions
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import java.time.Duration
import java.util.UUID
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors

@AutoConfigureMockMvc
@Import(TestClockConfig::class)
class UsersSettingsTest : SpringIT() {
    @Autowired lateinit var mvc: MockMvc
    @Autowired lateinit var encoder: PasswordEncoder
    @Autowired lateinit var clock: MutableClock
    @Autowired lateinit var mail: StubMail
    @Autowired lateinit var admin: UserAdmin

    private val lastOwner = "Er moet minstens één actieve praktijkhouder blijven"

    @BeforeEach
    fun reset() {
        clock.advance(Duration.ofMinutes(1))
        mail.sent.clear()
    }

    /** Praktijk met precies deze ene R1: de seed-eigenaar uit Pg.newPractice wordt verwijderd (AC19-premisse). */
    private fun r1(): Users.TestUser {
        val u = Users.create(encoder, role = "R1")
        Pg.owner().use { c ->
            c.prepareStatement("DELETE FROM app_user WHERE practice_id = ? AND id <> ? AND email LIKE 'r1-%@example.test'").use {
                it.setObject(1, u.practiceId); it.setObject(2, u.id); it.executeUpdate()
            }
        }
        return u
    }

    private fun s(u: Users.TestUser, role: String) = Sessions.of(u, role, clock)
    private fun call(m: org.springframework.http.HttpMethod, path: String, s: MockHttpSession, body: String? = null): ResultActions = Sessions.send(mvc, m, path, s, body)

    private fun audits(practice: UUID, action: String): List<Pair<String?, String?>> = Pg.owner().use { c ->
        c.prepareStatement("SELECT before::text, after::text FROM audit_event WHERE practice_id = ? AND action = ? ORDER BY at").use {
            it.setObject(1, practice); it.setString(2, action)
            it.executeQuery().use { rs -> generateSequence { if (rs.next()) rs.getString(1) to rs.getString(2) else null }.toList() }
        }
    }

    private fun dbUser(id: UUID): Pair<String, String> = Pg.owner().use { c ->
        c.prepareStatement("SELECT role, status FROM app_user WHERE id = ?").use {
            it.setObject(1, id)
            it.executeQuery().use { rs -> rs.next(); rs.getString(1) to rs.getString(2) }
        }
    }

    private fun settings(lead: Int, safety: Int = 7, time: String = "07:00") =
        """{"notifyTime":"$time","defaultLeadTimeDays":$lead,"defaultSafetyDays":$safety}"""

    // ---- A17 / AC10 ----

    @Test
    @DisplayName("AC10: default_lead_time_days 0 en 60 ok, 61 en -1 -> 400 (grenswaarden)")
    fun leadTimeBoundaries() {
        val owner = r1()
        val so = s(owner, "R1")
        call(PUT, "/api/settings", so, settings(0)).andExpect(status().isOk).andExpect(jsonPath("$.defaultLeadTimeDays").value(0))
        call(PUT, "/api/settings", so, settings(60, 90, "06:30")).andExpect(status().isOk)
            .andExpect(jsonPath("$.defaultLeadTimeDays").value(60)).andExpect(jsonPath("$.defaultSafetyDays").value(90)).andExpect(jsonPath("$.notifyTime").value("06:30"))
        call(PUT, "/api/settings", so, settings(61)).andExpect(status().isBadRequest).andExpect(jsonPath("$.field").value("defaultLeadTimeDays"))
        call(PUT, "/api/settings", so, settings(-1)).andExpect(status().isBadRequest)
        call(PUT, "/api/settings", so, settings(3, 91)).andExpect(status().isBadRequest).andExpect(jsonPath("$.field").value("defaultSafetyDays"))
        call(PUT, "/api/settings", so, settings(3, -1)).andExpect(status().isBadRequest)
        call(PUT, "/api/settings", so, settings(3, 7, "25:00")).andExpect(status().isBadRequest)
        call(GET, "/api/settings", so).andExpect(status().isOk).andExpect(jsonPath("$.defaultLeadTimeDays").value(60)).andExpect(jsonPath("$.notifyTime").value("06:30"))
        assertEquals(2, audits(owner.practiceId, "settings.update").size)
    }

    @Test
    @DisplayName("AC10: P2 (R2) PUT /api/settings -> 403, GET -> 200; niets gewijzigd")
    fun assistantReadsOnly() {
        val owner = r1()
        val assistant = Users.create(encoder, role = "R2", practiceId = owner.practiceId)
        val sa = s(assistant, "R2")
        call(PUT, "/api/settings", sa, settings(10)).andExpect(status().isForbidden)
        call(GET, "/api/settings", sa).andExpect(status().isOk).andExpect(jsonPath("$.defaultLeadTimeDays").value(3))
    }

    @Test
    @DisplayName("AC10: instellingen zijn per praktijk; een andere praktijk ziet ze niet")
    fun settingsPerPractice() {
        val a = r1()
        val b = r1()
        call(PUT, "/api/settings", s(a, "R1"), settings(42)).andExpect(status().isOk)
        call(GET, "/api/settings", s(b, "R1")).andExpect(status().isOk).andExpect(jsonPath("$.defaultLeadTimeDays").value(3))
    }

    // ---- A20 / AC19 ----

    @Test
    @DisplayName("AC19: enige actieve R1 deactiveert zichzelf of degradeert naar R2 -> 422, niets gewijzigd")
    fun lastOwnerProtected() {
        val owner = r1()
        Users.create(encoder, role = "R2", practiceId = owner.practiceId)
        val so = s(owner, "R1")
        call(PATCH, "/api/users/${owner.id}", so, """{"status":"deactivated"}""").andExpect(status().isUnprocessableContent).andExpect(jsonPath("$.message").value(lastOwner))
        call(PATCH, "/api/users/${owner.id}", so, """{"role":"R2"}""").andExpect(status().isUnprocessableContent).andExpect(jsonPath("$.message").value(lastOwner))
        assertEquals("R1" to "active", dbUser(owner.id))
        assertTrue(audits(owner.practiceId, "user.role_change").isEmpty() && audits(owner.practiceId, "user.deactivate").isEmpty())
    }

    @Test
    @DisplayName("AC19: met 2 actieve R1 is degraderen/deactiveren toegestaan + audit; daarna is de laatste weer beschermd")
    fun twoOwnersAllowed() {
        val a = r1()
        val b = Users.create(encoder, role = "R1", practiceId = a.practiceId)
        val sa = s(a, "R1")
        call(PATCH, "/api/users/${b.id}", sa, """{"role":"R2"}""").andExpect(status().isOk).andExpect(jsonPath("$.role").value("R2"))
        val audit = audits(a.practiceId, "user.role_change").single()
        assertTrue(audit.first!!.contains("R1") && audit.second!!.contains("R2"), "audit before/after: $audit")
        call(PATCH, "/api/users/${a.id}", sa, """{"status":"deactivated"}""").andExpect(status().isUnprocessableContent).andExpect(jsonPath("$.message").value(lastOwner))
        call(PATCH, "/api/users/${b.id}", sa, """{"status":"deactivated"}""").andExpect(status().isOk).andExpect(jsonPath("$.status").value("deactivated"))
    }

    @Test
    @DisplayName("AC19: twee R1 degraderen elkaar tegelijk -> er blijft altijd minstens één actieve R1 (race)")
    fun concurrentDemotion() {
        val pool = Executors.newFixedThreadPool(2)
        try {
            repeat(8) {
                val a = r1()
                val b = Users.create(encoder, role = "R1", practiceId = a.practiceId)
                val barrier = CyclicBarrier(2)
                val jobs = listOf(a to b, b to a).map { (by, target) ->
                    pool.submit<Boolean> {
                        barrier.await()
                        runCatching { TenantContext.runAs(a.practiceId) { admin.update(by.id, target.id, UserPatch(role = "R2")) } }.isSuccess
                    }
                }
                val ok = jobs.count { it.get() }
                val owners = listOf(a, b).count { dbUser(it.id) == ("R1" to "active") }
                assertEquals(1, ok, "precies één degradatie slaagt")
                assertEquals(1, owners, "precies één actieve R1 over")
            }
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    @DisplayName("AC19: wie zichzelf degradeert of wordt gedegradeerd, heeft bij het volgende request geen R1-sessie meer")
    fun demotedSessionLosesRights() {
        val a = r1()
        val b = Users.create(encoder, role = "R1", practiceId = a.practiceId)
        val sb = s(b, "R1")
        call(GET, "/api/users", sb).andExpect(status().isOk)
        call(PATCH, "/api/users/${b.id}", s(a, "R1"), """{"role":"R2"}""").andExpect(status().isOk)
        call(GET, "/api/users", sb).andExpect(status().isUnauthorized)
    }

    @Test
    @DisplayName("AC20: R1 deactiveert een gebruiker via A20 -> diens open sessie 401 bij volgend request; login geweigerd")
    fun deactivateEndsSession() {
        val owner = r1()
        val assistant = Users.create(encoder, role = "R2", practiceId = owner.practiceId)
        val sa = s(assistant, "R2")
        call(GET, "/api/settings", sa).andExpect(status().isOk)
        call(PATCH, "/api/users/${assistant.id}", s(owner, "R1"), """{"status":"deactivated"}""").andExpect(status().isOk)
        call(GET, "/api/settings", sa).andExpect(status().isUnauthorized)
        call(POST, "/api/auth/login", MockHttpSession(), """{"email":"${assistant.email}","password":"${Users.PASSWORD}"}""").andExpect(status().isUnauthorized)
        assertEquals(1, audits(owner.practiceId, "user.deactivate").size)
    }

    @Test
    @DisplayName("A20: R1 nodigt uit via POST /api/users -> 201, status invited, mail; lijst toont geen hashes")
    fun inviteViaEndpoint() {
        val owner = r1()
        val so = s(owner, "R1")
        val email = "nieuw-${UUID.randomUUID()}@praktijk.test"
        call(POST, "/api/users", so, """{"email":"$email","name":"Nieuwe Assistent","role":"R2"}""")
            .andExpect(status().isCreated).andExpect(jsonPath("$.status").value("invited")).andExpect(jsonPath("$.role").value("R2"))
        assertEquals(email, mail.sent.last().to)
        val list = call(GET, "/api/users", so).andExpect(status().isOk).andExpect(jsonPath("$.length()").value(2)).andReturn().response.contentAsString
        assertFalse(list.contains("passwordHash") || list.contains("totp") || list.contains("\$argon2"), list)
        call(POST, "/api/users", so, """{"email":"${email.uppercase()}","name":"Dubbel","role":"R2"}""").andExpect(status().isConflict)
        call(POST, "/api/users", so, """{"email":"x@praktijk.test","name":"Rol","role":"R3"}""").andExpect(status().isBadRequest).andExpect(jsonPath("$.field").value("role"))
        call(POST, "/api/users", so, """{"email":"geen-mail","name":"Fout","role":"R2"}""").andExpect(status().isBadRequest).andExpect(jsonPath("$.field").value("email"))
    }

    @Test
    @DisplayName("A20: R2 mag gebruikers niet zien of beheren (403); R1 kan geen gebruiker van een andere praktijk wijzigen (404)")
    fun usersAccess() {
        val owner = r1()
        val assistant = Users.create(encoder, role = "R2", practiceId = owner.practiceId)
        val sa = s(assistant, "R2")
        call(GET, "/api/users", sa).andExpect(status().isForbidden)
        call(POST, "/api/users", sa, """{"email":"x@praktijk.test","name":"X","role":"R1"}""").andExpect(status().isForbidden)
        call(PATCH, "/api/users/${assistant.id}", sa, """{"role":"R1"}""").andExpect(status().isForbidden)
        val other = r1()
        call(PATCH, "/api/users/${assistant.id}", s(other, "R1"), """{"status":"deactivated"}""").andExpect(status().isNotFound)
        assertEquals("R2" to "active", dbUser(assistant.id))
    }

    // ---- A21 ----

    @Test
    @DisplayName("A21: PATCH /api/me wijzigt eigen naam en notify_email (R1 en R2); rol/status via /me -> 400")
    fun patchMe() {
        val owner = r1()
        val assistant = Users.create(encoder, role = "R2", practiceId = owner.practiceId)
        val sa = s(assistant, "R2")
        call(PATCH, "/api/me", sa, """{"name":"Sanne de Vries","notifyEmail":false}""").andExpect(status().isOk)
            .andExpect(jsonPath("$.name").value("Sanne de Vries")).andExpect(jsonPath("$.notifyEmail").value(false)).andExpect(jsonPath("$.id").value(assistant.id.toString()))
        call(PATCH, "/api/me", s(owner, "R1"), """{"notifyEmail":false}""").andExpect(status().isOk).andExpect(jsonPath("$.name").value("Test Gebruiker"))
        call(PATCH, "/api/me", sa, """{"role":"R1"}""").andExpect(status().isBadRequest)
        call(PATCH, "/api/me", sa, """{"name":"   "}""").andExpect(status().isBadRequest).andExpect(jsonPath("$.field").value("name"))
        assertEquals("R2" to "active", dbUser(assistant.id))
    }
}
