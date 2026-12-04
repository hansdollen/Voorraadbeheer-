// implements: [T32, A15, A16, E12, W5, AC101, AC102, AC103, AC104]
package nl.voorraad.alert

import nl.voorraad.support.MutableClock
import nl.voorraad.support.Pg
import nl.voorraad.support.Sessions
import nl.voorraad.support.SpringIT
import nl.voorraad.support.TestClockConfig
import nl.voorraad.support.Users
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import
import org.springframework.http.HttpMethod.GET
import org.springframework.http.HttpMethod.POST
import org.springframework.mock.web.MockHttpSession
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.ResultActions
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import java.sql.Date
import java.sql.Timestamp
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

@AutoConfigureMockMvc
@Import(TestClockConfig::class)
class AlertTest : SpringIT() {
    @Autowired lateinit var mvc: MockMvc
    @Autowired lateinit var encoder: PasswordEncoder
    @Autowired lateinit var clock: MutableClock

    @AfterEach fun restoreClock() = clock.set(Instant.parse("2026-12-04T09:00:00Z"))

    private val glove = UUID.fromString("0193a000-0000-7000-8000-000000000001")
    private fun today(): LocalDate = LocalDate.ofInstant(clock.instant(), ZoneId.of("Europe/Amsterdam"))

    private fun sql(q: String, vararg args: Any?) = Pg.owner().use { c ->
        c.prepareStatement(q).use { st -> args.forEachIndexed { i, a -> st.setObject(i + 1, a) }; st.executeUpdate() }
    }

    private fun rows(q: String, vararg args: Any?): List<Map<String, Any?>> = Pg.owner().use { c ->
        c.prepareStatement(q).use { st ->
            args.forEachIndexed { i, a -> st.setObject(i + 1, a) }
            st.executeQuery().use { rs ->
                val out = mutableListOf<Map<String, Any?>>()
                while (rs.next()) out += (1..rs.metaData.columnCount).associate { rs.metaData.getColumnLabel(it) to rs.getObject(it) }
                out
            }
        }
    }

    private fun one(q: String, vararg args: Any?): Any? = rows(q, *args).firstOrNull()?.values?.first()

    private class Ctx(val practice: UUID, val user: UUID, val session: MockHttpSession)
    private fun ctx(role: String = "R2"): Ctx = Users.create(encoder, role = role).let { Ctx(it.practiceId, it.id, Sessions.of(it, role, clock)) }

    private fun product(c: Ctx, name: String): UUID = UUID.randomUUID().also {
        sql("INSERT INTO product(id, practice_id, name, category_id, stock_unit, lead_time_days, safety_days, usage_override_per_day) VALUES (?, ?, ?, ?, 'doos', 3, 7, 1)", it, c.practice, name, glove)
    }

    private fun alert(c: Ctx, product: UUID, kind: String = "reorder_now", status: String = "open", snoozedUntil: LocalDate? = null): UUID = UUID.randomUUID().also {
        sql(
            "INSERT INTO alert(id, practice_id, product_id, kind, status, snoozed_until, acknowledged_at, resolved_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
            it, c.practice, product, kind, status, snoozedUntil?.let(Date::valueOf), if (status == "acknowledged") Timestamp.from(clock.instant()) else null,
            if (status == "resolved") Timestamp.from(clock.instant()) else null,
        )
    }

    private fun countApi(c: Ctx, product: UUID, qty: String): ResultActions =
        Sessions.send(mvc, POST, "/api/stock-counts", c.session, """[{"productId":"$product","countedQty":$qty}]""").andExpect(status().isCreated)

    private fun list(c: Ctx, query: String = ""): ResultActions = Sessions.send(mvc, GET, "/api/alerts$query", c.session, null)
    private fun ack(c: Ctx, id: UUID): ResultActions = Sessions.send(mvc, POST, "/api/alerts/$id/ack", c.session, "{}")
    private fun snooze(c: Ctx, id: UUID, body: String): ResultActions = Sessions.send(mvc, POST, "/api/alerts/$id/snooze", c.session, body)
    private fun st(id: UUID) = one("SELECT status FROM alert WHERE id = ?", id) as String

    @Test
    @DisplayName("AC101: A15 geeft standaard de open meldingen (uitgeraakt, bestel nu, factuur) met productnaam, eenheid, verwachte voorraad en uitverkoopdatum; status-filter en 'all'; onbekende status 400; geen meldingen van een andere praktijk")
    fun list() {
        val c = ctx(); val other = ctx("R1")
        val out = product(c, "Desinfectie"); countApi(c, out, "0")
        val low = product(c, "Handschoen S"); countApi(c, low, "5")
        val fine = product(c, "Handschoen M"); countApi(c, fine, "500")
        val acked = alert(c, product(c, "Spuiten"), status = "acknowledged")
        val snoozed = alert(c, product(c, "Gaasjes"), status = "snoozed", snoozedUntil = today().plusDays(5))
        val resolved = alert(c, product(c, "Oud"), status = "resolved")
        val inv = UUID.randomUUID().also {
            sql("INSERT INTO invoice(id, practice_id, file_key, file_sha256, mime, status, uploaded_by, extraction_model, invoice_number) VALUES (?, ?, ?, ?, 'application/pdf', 'extraction_failed', ?, 'x', 'F-77')", it, c.practice, UUID.randomUUID().toString(), (UUID.randomUUID().toString() + UUID.randomUUID()).replace("-", ""), c.user)
        }
        sql("INSERT INTO alert(id, practice_id, invoice_id, kind, status) VALUES (?, ?, ?, 'extraction_failed', 'open')", UUID.randomUUID(), c.practice, inv)
        val foreign = product(other, "Vreemd"); alert(other, foreign)

        list(c).andExpect(status().isOk).andExpect(jsonPath("$.length()").value(3))
            .andExpect(jsonPath("$[0].kind").value("out_of_stock")).andExpect(jsonPath("$[0].productName").value("Desinfectie")).andExpect(jsonPath("$[0].unit").value("doos"))
            .andExpect(jsonPath("$[0].expectedQty").value("0.000")).andExpect(jsonPath("$[0].status").value("open")).andExpect(jsonPath("$[0].overdue").value(false))
            .andExpect(jsonPath("$[1].kind").value("reorder_now")).andExpect(jsonPath("$[1].productName").value("Handschoen S")).andExpect(jsonPath("$[1].stockStatus").value("reorder_now"))
            .andExpect(jsonPath("$[1].predictedStockoutOn").value(today().plusDays(5).toString())).andExpect(jsonPath("$[1].productId").value(low.toString()))
            .andExpect(jsonPath("$[2].kind").value("extraction_failed")).andExpect(jsonPath("$[2].invoiceNumber").value("F-77")).andExpect(jsonPath("$[2].productId").doesNotExist())
        list(c, "?status=open").andExpect(jsonPath("$.length()").value(3))
        list(c, "?status=acknowledged").andExpect(jsonPath("$.length()").value(1)).andExpect(jsonPath("$[0].id").value(acked.toString())).andExpect(jsonPath("$[0].acknowledgedAt").exists())
        list(c, "?status=snoozed").andExpect(jsonPath("$.length()").value(1)).andExpect(jsonPath("$[0].id").value(snoozed.toString())).andExpect(jsonPath("$[0].snoozedUntil").value(today().plusDays(5).toString()))
        list(c, "?status=resolved").andExpect(jsonPath("$.length()").value(1)).andExpect(jsonPath("$[0].id").value(resolved.toString())).andExpect(jsonPath("$[0].resolvedAt").exists())
        list(c, "?status=all").andExpect(jsonPath("$.length()").value(6))
        list(c, "?status=bestaatniet").andExpect(status().isBadRequest)
        val r1 = ctx("R1"); list(r1).andExpect(status().isOk).andExpect(jsonPath("$.length()").value(0))
        assertTrue(rows("SELECT 1 FROM alert WHERE product_id = ?", fine).isEmpty())
    }

    @Test
    @DisplayName("AC102: A16 ack: open -> acknowledged (acknowledged_at nu, audit alert.ack met voor/na), opnieuw bevestigen 422 zonder extra audit; snoozed/resolved -> 422; onbekend of vreemd id 404; voor P1 en P2")
    fun ack() {
        for (role in listOf("R1", "R2")) {
            val c = ctx(role); val other = ctx()
            val a = alert(c, product(c, "Product $role"))
            ack(c, a).andExpect(status().isOk).andExpect(jsonPath("$.status").value("acknowledged")).andExpect(jsonPath("$.acknowledgedAt").exists())
            assertEquals("acknowledged", st(a)); assertEquals(clock.instant().epochSecond, (one("SELECT acknowledged_at FROM alert WHERE id = ?", a) as Timestamp).toInstant().epochSecond)
            val ev = rows("SELECT entity, entity_id, before::text b, after::text a FROM audit_event WHERE user_id = ? AND action = 'alert.ack'", c.user).single()
            assertEquals("alert", ev["entity"]); assertEquals(a, ev["entity_id"]); assertTrue((ev["b"] as String).contains("open")); assertTrue((ev["a"] as String).contains("acknowledged"))
            ack(c, a).andExpect(status().isUnprocessableContent).andExpect(jsonPath("$.message").value("Deze melding is al bevestigd"))
            assertEquals(1L, one("SELECT count(*) FROM audit_event WHERE user_id = ? AND action = 'alert.ack'", c.user))
            val s = alert(c, product(c, "Snooze $role"), status = "snoozed", snoozedUntil = today().plusDays(3))
            ack(c, s).andExpect(status().isUnprocessableContent).andExpect(jsonPath("$.message").value("Deze melding kan niet meer bevestigd worden (status snoozed)")); assertEquals("snoozed", st(s))
            val r = alert(c, product(c, "Klaar $role"), status = "resolved")
            ack(c, r).andExpect(status().isUnprocessableContent).andExpect(jsonPath("$.message").value("Deze melding kan niet meer bevestigd worden (status resolved)")); assertEquals("resolved", st(r))
            val foreign = alert(other, product(other, "Vreemd"))
            ack(c, foreign).andExpect(status().isNotFound); ack(c, UUID.randomUUID()).andExpect(status().isNotFound); assertEquals("open", st(foreign))
        }
    }

    @Test
    @DisplayName("AC103: A16 snooze: tot vandaag+1..+30 (praktijk-tijdzone); vandaag, verleden en vandaag+31 -> 400 'Snooze maximaal 30 dagen'; ontbrekende datum 400; open en acknowledged -> snoozed (acknowledged_at leeg); al snoozed of resolved -> 422; audit alert.snooze")
    fun snooze() {
        val c = ctx()
        val min = alert(c, product(c, "Min")); snooze(c, min, """{"until":"${today().plusDays(1)}"}""").andExpect(status().isOk).andExpect(jsonPath("$.status").value("snoozed")).andExpect(jsonPath("$.snoozedUntil").value(today().plusDays(1).toString()))
        val max = alert(c, product(c, "Max")); snooze(c, max, """{"until":"${today().plusDays(30)}"}""").andExpect(status().isOk)
        assertEquals(today().plusDays(30), (one("SELECT snoozed_until FROM alert WHERE id = ?", max) as Date).toLocalDate())
        val bad = alert(c, product(c, "Bad"))
        snooze(c, bad, """{"until":"${today()}"}""").andExpect(status().isBadRequest)
        snooze(c, bad, """{"until":"${today().minusDays(1)}"}""").andExpect(status().isBadRequest)
        snooze(c, bad, """{"until":"${today().plusDays(31)}"}""").andExpect(status().isBadRequest).andExpect(jsonPath("$.message").value("Snooze maximaal 30 dagen"))
        snooze(c, bad, "{}").andExpect(status().isBadRequest)
        snooze(c, bad, """{"until":"morgen"}""").andExpect(status().isBadRequest)
        assertEquals("open", st(bad)); assertNull(one("SELECT snoozed_until FROM alert WHERE id = ?", bad))
        val acked = alert(c, product(c, "Ack"), status = "acknowledged")
        snooze(c, acked, """{"until":"${today().plusDays(7)}"}""").andExpect(status().isOk)
        assertEquals("snoozed", st(acked)); assertNull(one("SELECT acknowledged_at FROM alert WHERE id = ?", acked))
        snooze(c, acked, """{"until":"${today().plusDays(9)}"}""").andExpect(status().isUnprocessableContent)
        val done = alert(c, product(c, "Klaar"), status = "resolved"); snooze(c, done, """{"until":"${today().plusDays(2)}"}""").andExpect(status().isUnprocessableContent)
        assertEquals(3L, one("SELECT count(*) FROM audit_event WHERE user_id = ? AND action = 'alert.snooze'", c.user))
        val ev = rows("SELECT after::text a FROM audit_event WHERE user_id = ? AND action = 'alert.snooze' AND entity_id = ?", c.user, acked).single()
        assertTrue((ev["a"] as String).contains(today().plusDays(7).toString()))
        // tijdzone: 23:30 UTC op 4 dec is 00:30 lokaal op 5 dec -> vandaag is 5 dec
        clock.set(Instant.parse("2026-12-04T23:30:00Z"))
        val c2 = ctx(); val tz = alert(c2, product(c2, "Tijdzone"))
        snooze(c2, tz, """{"until":"2026-12-05"}""").andExpect(status().isBadRequest)
        snooze(c2, tz, """{"until":"2026-12-06"}""").andExpect(status().isOk)
    }

    @Test
    @DisplayName("AC104 (W5): melding -> bevestigd blijft bevestigd bij een nieuwe herberekening met dezelfde status; telling die de voorraad weer ok maakt sluit de melding (ook acknowledged en snoozed)")
    fun w5() {
        val c = ctx()
        val p = product(c, "Desinfectie"); countApi(c, p, "5")
        val a = one("SELECT id FROM alert WHERE product_id = ? AND status = 'open'", p) as UUID
        list(c).andExpect(jsonPath("$.length()").value(1))
        ack(c, a).andExpect(status().isOk)
        list(c).andExpect(jsonPath("$.length()").value(0))
        countApi(c, p, "4") // nog steeds reorder_now: blijft acknowledged, geen tweede melding
        assertEquals("acknowledged", st(a)); assertEquals(1L, one("SELECT count(*) FROM alert WHERE product_id = ?", p))
        countApi(c, p, "500")
        assertEquals("resolved", st(a))
        list(c, "?status=resolved").andExpect(jsonPath("$.length()").value(1))
        val q = product(c, "Gaasjes"); countApi(c, q, "3")
        val b = one("SELECT id FROM alert WHERE product_id = ? AND status = 'open'", q) as UUID
        snooze(c, b, """{"until":"${today().plusDays(10)}"}""").andExpect(status().isOk)
        countApi(c, q, "500"); assertEquals("resolved", st(b))
    }
}
