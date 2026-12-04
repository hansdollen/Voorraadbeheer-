// implements: [T10, AC67, A26, PA3]
package nl.voorraad.audit

import nl.voorraad.support.MutableClock
import nl.voorraad.support.Pg
import nl.voorraad.support.Sessions
import nl.voorraad.support.SpringIT
import nl.voorraad.support.TestClockConfig
import nl.voorraad.support.Users
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import
import org.springframework.http.HttpMethod.GET
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import java.sql.Timestamp
import java.time.Instant
import java.util.UUID

@AutoConfigureMockMvc
@Import(TestClockConfig::class)
class AuditReadTest : SpringIT() {
    @Autowired lateinit var mvc: MockMvc
    @Autowired lateinit var encoder: PasswordEncoder
    @Autowired lateinit var clock: MutableClock

    /** 60 events: 2026-03-01T10:00Z + i uur; elke derde is stock.adjust (20), de rest settings.update (40). */
    private fun seed(practice: UUID, user: UUID) = Pg.owner().use { c ->
        c.prepareStatement("INSERT INTO audit_event(id, practice_id, user_id, action, entity, entity_id, before, after, at) VALUES (?, ?, ?, ?, 'practice', ?, ?::jsonb, ?::jsonb, ?)").use { st ->
            repeat(60) { i ->
                st.setObject(1, UUID.randomUUID()); st.setObject(2, practice); st.setObject(3, user)
                st.setString(4, if (i % 3 == 0) "stock.adjust" else "settings.update"); st.setObject(5, practice)
                st.setString(6, """{"n":$i}"""); st.setString(7, """{"n":${i + 1}}""")
                st.setTimestamp(8, Timestamp.from(Instant.parse("2026-03-01T10:00:00Z").plusSeconds(3600L * i)))
                st.addBatch()
            }
            st.executeBatch()
        }
    }

    @Test
    @DisplayName("AC67: P1 ziet 60 events als 50 + 10, at aflopend, met before/after als JSON en naam van de gebruiker")
    fun pages() {
        val owner = Users.create(encoder, role = "R1")
        seed(owner.practiceId, owner.id)
        val s = Sessions.of(owner, "R1", clock)
        Sessions.send(mvc, GET, "/api/audit?page=0", s).andExpect(status().isOk)
            .andExpect(jsonPath("$.items.length()").value(50)).andExpect(jsonPath("$.total").value(60)).andExpect(jsonPath("$.size").value(50))
            .andExpect(jsonPath("$.items[0].at").value("2026-03-03T21:00:00Z")).andExpect(jsonPath("$.items[0].after.n").value(60))
            .andExpect(jsonPath("$.items[0].userName").value("Test Gebruiker"))
            .andExpect(jsonPath("$.items[49].at").value("2026-03-01T20:00:00Z"))
        Sessions.send(mvc, GET, "/api/audit?page=1", s).andExpect(status().isOk)
            .andExpect(jsonPath("$.items.length()").value(10)).andExpect(jsonPath("$.items[9].at").value("2026-03-01T10:00:00Z"))
        Sessions.send(mvc, GET, "/api/audit?page=2", s).andExpect(status().isOk).andExpect(jsonPath("$.items.length()").value(0))
    }

    @Test
    @DisplayName("AC67: filter op actie en datum (praktijkdag Europe/Amsterdam, tot en met)")
    fun filters() {
        val owner = Users.create(encoder, role = "R1")
        seed(owner.practiceId, owner.id)
        val s = Sessions.of(owner, "R1", clock)
        Sessions.send(mvc, GET, "/api/audit?action=stock.adjust", s).andExpect(status().isOk)
            .andExpect(jsonPath("$.total").value(20)).andExpect(jsonPath("$.items[0].action").value("stock.adjust"))
        // 2026-03-02 Amsterdam = 2026-03-01T23:00Z .. 2026-03-02T23:00Z -> i = 13..36 = 24 events
        Sessions.send(mvc, GET, "/api/audit?from=2026-03-02&to=2026-03-02", s).andExpect(status().isOk).andExpect(jsonPath("$.total").value(24))
            .andExpect(jsonPath("$.items[0].at").value("2026-03-02T22:00:00Z")).andExpect(jsonPath("$.items[23].at").value("2026-03-01T23:00:00Z"))
        Sessions.send(mvc, GET, "/api/audit?from=2026-03-03&to=2026-03-02", s).andExpect(status().isBadRequest)
        Sessions.send(mvc, GET, "/api/audit?page=-1", s).andExpect(status().isBadRequest)
    }

    @Test
    @DisplayName("AC67: P2 -> 403; R1 van een andere praktijk ziet 0 items")
    fun access() {
        val owner = Users.create(encoder, role = "R1")
        seed(owner.practiceId, owner.id)
        val assistant = Users.create(encoder, role = "R2", practiceId = owner.practiceId)
        Sessions.send(mvc, GET, "/api/audit", Sessions.of(assistant, "R2", clock)).andExpect(status().isForbidden)
            .andExpect(jsonPath("$.message").value("Alleen de praktijkhouder kan dit"))
        val other = Users.create(encoder, role = "R1")
        Sessions.send(mvc, GET, "/api/audit", Sessions.of(other, "R1", clock)).andExpect(status().isOk)
            .andExpect(jsonPath("$.total").value(0)).andExpect(jsonPath("$.items.length()").value(0))
    }
}
