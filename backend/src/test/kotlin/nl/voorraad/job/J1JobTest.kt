// implements: [T31, J1, AS25, W4, TH6, TH13, N4, AC96, AC97, AC98, AC99, AC100]
package nl.voorraad.job

import nl.voorraad.mail.Mail
import nl.voorraad.mail.StubMail
import nl.voorraad.support.MutableClock
import nl.voorraad.support.Pg
import nl.voorraad.support.SpringIT
import nl.voorraad.support.TestClockConfig
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.mockito.Mockito.doAnswer
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.annotation.Import
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean
import java.sql.Date
import java.sql.Timestamp
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

/** Mockito-matcher voor een niet-null Kotlin-parameter (de spy onderschept de aanroep vóór de null-check). */
@Suppress("UNCHECKED_CAST")
private fun <T> nullAs(): T = null as T

private fun anyMail(): Mail { org.mockito.ArgumentMatchers.any(Mail::class.java); return nullAs() }

@Import(TestClockConfig::class)
class J1JobTest : SpringIT() {
    @Autowired lateinit var clock: MutableClock
    @Autowired lateinit var job: J1Job
    @MockitoSpyBean lateinit var mail: StubMail

    private val glove = UUID.fromString("0193a000-0000-7000-8000-000000000001")
    private val original = Instant.parse("2026-12-04T09:00:00Z")
    private val ams = ZoneId.of("Europe/Amsterdam")

    @BeforeEach fun fix() { clock.set(original); mail.sent.clear() }
    @AfterEach fun restore() = clock.set(original)

    private fun at(iso: String) = clock.set(Instant.parse(iso))
    private fun today(zone: ZoneId = ams): LocalDate = LocalDate.ofInstant(clock.instant(), zone)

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

    private class P(val id: UUID, val user: UUID)
    private fun practice(zone: String = "Europe/Amsterdam", notify: String = "07:00"): P = Pg.newPractice().let { (pid, uid) ->
        sql("UPDATE practice SET timezone = ?, notify_time = ?::time WHERE id = ?", zone, notify, pid)
        sql("UPDATE app_user SET notify_email = false WHERE practice_id = ?", pid) // de eigenaar uit newPractice krijgt geen mail; tests voegen eigen ontvangers toe
        P(pid, uid)
    }

    private fun user(p: P, status: String = "active", notify: Boolean = true): String = "u-${UUID.randomUUID()}@praktijk.test".also {
        sql("INSERT INTO app_user(id, practice_id, email, name, role, status, notify_email) VALUES (?, ?, ?, 'Medewerker', 'R2', ?, ?)", UUID.randomUUID(), p.id, it, status, notify)
    }

    private fun product(p: P, name: String, lead: Int? = 3): UUID = UUID.randomUUID().also {
        sql(
            "INSERT INTO product(id, practice_id, name, category_id, stock_unit, lead_time_days, safety_days, usage_override_per_day) VALUES (?, ?, ?, ?, 'doos', ?, 7, 1)",
            it, p.id, name, glove, lead,
        )
    }

    private fun count(p: P, product: UUID, qty: String, on: LocalDate) = sql(
        "INSERT INTO stock_count(id, practice_id, product_id, kind, counted_qty, counted_on, user_id, expected_qty_at_count) VALUES (?, ?, ?, 'physical', ?::numeric, ?, ?, 0)",
        UUID.randomUUID(), p.id, product, qty, Date.valueOf(on), p.user,
    )

    private fun alert(p: P, product: UUID, kind: String, status: String, snoozedUntil: LocalDate? = null, ackAt: Instant? = null, overdue: Boolean = false): UUID = UUID.randomUUID().also {
        sql(
            "INSERT INTO alert(id, practice_id, product_id, kind, status, snoozed_until, acknowledged_at, overdue, resolved_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
            it, p.id, product, kind, status, snoozedUntil?.let(Date::valueOf), ackAt?.let(Timestamp::from), overdue, if (status == "resolved") Timestamp.from(clock.instant()) else null,
        )
    }

    private fun status(a: UUID) = one("SELECT status FROM alert WHERE id = ?", a) as String

    @Test
    @DisplayName("AC96: J1 draait per praktijk vanaf 06:30 lokale tijd, één keer per dag, herberekent E11 voor alle gevolgde producten en opent meldingen")
    fun dailyRun() {
        val p = practice()
        val low = product(p, "Handschoen S"); count(p, low, "30", LocalDate.parse("2026-11-14")) // 21 dagen later: 9 <= 10 -> reorder_now
        val ok = product(p, "Handschoen M"); count(p, ok, "500", LocalDate.parse("2026-11-14"))

        at("2026-12-05T05:00:00Z") // 06:00 lokaal: te vroeg
        assertFalse(job.tick(listOf(p.id)).getValue(p.id).ran)
        assertNull(one("SELECT j1_last_on FROM practice WHERE id = ?", p.id))
        assertEquals(0L, one("SELECT count(*) FROM consumption_estimate WHERE practice_id = ?", p.id))

        at("2026-12-05T05:30:00Z") // 06:30 lokaal
        assertTrue(job.tick(listOf(p.id)).getValue(p.id).ran)
        assertEquals(LocalDate.parse("2026-12-05"), (one("SELECT j1_last_on FROM practice WHERE id = ?", p.id) as Date).toLocalDate())
        assertEquals(2L, one("SELECT count(*) FROM consumption_estimate WHERE practice_id = ?", p.id))
        assertEquals("reorder_now", one("SELECT stock_status FROM consumption_estimate WHERE product_id = ?", low))
        assertEquals(1L, one("SELECT count(*) FROM alert WHERE product_id = ? AND status = 'open'", low))
        assertEquals(0L, one("SELECT count(*) FROM alert WHERE product_id = ?", ok))

        // tweede tick dezelfde dag doet niets
        sql("DELETE FROM consumption_estimate WHERE product_id = ?", ok)
        at("2026-12-05T10:00:00Z")
        assertFalse(job.tick(listOf(p.id)).getValue(p.id).ran)
        assertEquals(0L, one("SELECT count(*) FROM consumption_estimate WHERE product_id = ?", ok))

        // volgende dag weer
        at("2026-12-06T05:30:00Z")
        assertTrue(job.tick(listOf(p.id)).getValue(p.id).ran)
        assertEquals(1L, one("SELECT count(*) FROM consumption_estimate WHERE product_id = ?", ok))

        // tijdzone van de praktijk telt: New York 06:30 lokaal = 11:30 UTC
        val ny = practice(zone = "America/New_York"); val np = product(ny, "NY"); count(ny, np, "30", LocalDate.parse("2026-11-14"))
        at("2026-12-07T05:30:00Z") // 00:30 in New York
        assertFalse(job.tick(listOf(ny.id)).getValue(ny.id).ran)
        at("2026-12-07T11:30:00Z")
        assertTrue(job.tick(listOf(ny.id)).getValue(ny.id).ran)
    }

    @Test
    @DisplayName("AC97: snooze verloopt -> open als de voorwaarde nog geldt; AS25: acknowledged gaat na levertijd + 3 dagen terug naar open met 'levering uitgebleven?'")
    fun transitions() {
        val p = practice()
        val day = LocalDate.parse("2026-12-05")
        // alle producten staan in reorder_now (30 geteld op 14 nov, 21 dagen later 9)
        fun low(name: String, lead: Int?) = product(p, name, lead).also { count(p, it, "30", LocalDate.parse("2026-11-14")) }
        val s1 = low("Snooze verlopen", 3); val aSnooze1 = alert(p, s1, "reorder_now", "snoozed", snoozedUntil = day)
        val s2 = low("Snooze morgen", 3); val aSnooze2 = alert(p, s2, "reorder_now", "snoozed", snoozedUntil = day.plusDays(1))
        val s3 = product(p, "Snooze verlopen maar weer ok", 3); count(p, s3, "900", LocalDate.parse("2026-11-14")); val aSnooze3 = alert(p, s3, "reorder_now", "snoozed", snoozedUntil = day)
        val noon = { d: LocalDate -> d.atTime(12, 0).atZone(ams).toInstant() }
        val k1 = low("Ack lead 3 -> 6 dagen", 3); val aAck1 = alert(p, k1, "reorder_now", "acknowledged", ackAt = noon(day.minusDays(6)))
        val k2 = low("Ack lead 3 -> 5 dagen", 3); val aAck2 = alert(p, k2, "reorder_now", "acknowledged", ackAt = noon(day.minusDays(5)))
        val k3 = low("Ack lead 10 -> 6 dagen", 10); val aAck3 = alert(p, k3, "reorder_now", "acknowledged", ackAt = noon(day.minusDays(6)))
        val k4 = low("Ack lead 10 -> 13 dagen", 10); val aAck4 = alert(p, k4, "reorder_now", "acknowledged", ackAt = noon(day.minusDays(13)))

        at("2026-12-05T05:30:00Z")
        val out = job.tick(listOf(p.id)).getValue(p.id)
        assertEquals("open", status(aSnooze1)); assertNull(one("SELECT snoozed_until FROM alert WHERE id = ?", aSnooze1)); assertEquals(false, one("SELECT overdue FROM alert WHERE id = ?", aSnooze1))
        assertEquals("snoozed", status(aSnooze2))
        assertEquals("resolved", status(aSnooze3))
        assertEquals("open", status(aAck1)); assertEquals(true, one("SELECT overdue FROM alert WHERE id = ?", aAck1)); assertNull(one("SELECT acknowledged_at FROM alert WHERE id = ?", aAck1))
        assertEquals("acknowledged", status(aAck2)); assertEquals(false, one("SELECT overdue FROM alert WHERE id = ?", aAck2))
        assertEquals("acknowledged", status(aAck3))
        assertEquals("open", status(aAck4))
        assertEquals(1, out.wokenFromSnooze); assertEquals(2, out.overdue)
    }

    @Test
    @DisplayName("AC98: digest op notify_time: één mail per actieve gebruiker met notify_email, alleen open meldingen (niet acknowledged/snoozed), uitgeraakt eerst, niets bij 0 meldingen, één keer per dag")
    fun digest() {
        val p = practice()
        val u1 = user(p); val u2 = user(p); user(p, notify = false); user(p, status = "deactivated"); user(p, status = "invited")
        val out = product(p, "Desinfectie 1L"); count(p, out, "0", LocalDate.parse("2026-12-05"))
        val low = product(p, "Handschoen S"); count(p, low, "30", LocalDate.parse("2026-11-14")) // reorder_now
        val late = product(p, "Mondmasker"); count(p, late, "30", LocalDate.parse("2026-11-14")); alert(p, late, "reorder_now", "open", overdue = true)
        val snoozed = product(p, "Gaasjes Snooze"); count(p, snoozed, "30", LocalDate.parse("2026-11-14")); alert(p, snoozed, "reorder_now", "snoozed", snoozedUntil = LocalDate.parse("2026-12-20"))
        val acked = product(p, "Spuiten Ack"); count(p, acked, "30", LocalDate.parse("2026-11-14")); alert(p, acked, "reorder_now", "acknowledged", ackAt = Instant.parse("2026-12-05T04:00:00Z"))
        val inv = UUID.randomUUID().also {
            sql("INSERT INTO invoice(id, practice_id, file_key, file_sha256, mime, status, uploaded_by, extraction_model, invoice_number) VALUES (?, ?, ?, ?, 'application/pdf', 'extraction_failed', ?, 'x', 'F-2026-77')", it, p.id, UUID.randomUUID().toString(), (UUID.randomUUID().toString() + UUID.randomUUID()).replace("-", ""), p.user)
        }
        sql("INSERT INTO alert(id, practice_id, invoice_id, kind, status) VALUES (?, ?, ?, 'extraction_failed', 'open')", UUID.randomUUID(), p.id, inv)

        at("2026-12-05T05:45:00Z") // 06:45 lokaal: J1 gedraaid, digest nog niet
        val early = job.tick(listOf(p.id)).getValue(p.id)
        assertTrue(early.ran); assertEquals(0, early.digestSent); assertEquals(0, mail.sent.size)

        at("2026-12-05T06:00:00Z") // 07:00 lokaal
        val r = job.tick(listOf(p.id)).getValue(p.id)
        assertEquals(2, r.digestSent); assertEquals(0, r.digestFailed)
        assertEquals(2, mail.sent.size)
        assertEquals(setOf(u1, u2), mail.sent.map { it.to }.toSet())
        val body = mail.sent.first().body
        listOf("Desinfectie 1L", "Handschoen S", "Mondmasker", "F-2026-77").forEach { assertTrue(it in body, "mist $it in $body") }
        listOf("Gaasjes Snooze", "Spuiten Ack").forEach { assertFalse(it in body, "mag $it niet bevatten") }
        assertTrue(body.indexOf("Desinfectie 1L") < body.indexOf("Handschoen S"), "uitgeraakt eerst")
        assertTrue("levering uitgebleven?" in body.substring(body.indexOf("Mondmasker")).lineSequence().first())
        assertFalse("levering uitgebleven?" in body.substring(body.indexOf("Handschoen S")).lineSequence().first())
        assertTrue(mail.sent.first().subject.contains("4") || mail.sent.first().subject.contains("melding"))

        // één keer per dag
        mail.sent.clear(); at("2026-12-05T08:00:00Z")
        assertEquals(0, job.tick(listOf(p.id)).getValue(p.id).digestSent); assertEquals(0, mail.sent.size)

        // geen open meldingen -> geen mail
        sql("UPDATE alert SET status = 'resolved', resolved_at = now() WHERE practice_id = ? AND status = 'open'", p.id)
        // tellingen zijn onveranderlijk sinds V12 (PA4): een nieuwere telling van 9000 per product wordt het anker
        sql("INSERT INTO stock_count(id, practice_id, product_id, kind, counted_qty, counted_on, user_id, expected_qty_at_count) SELECT gen_random_uuid(), practice_id, product_id, 'physical', 9000, counted_on, user_id, 0 FROM stock_count WHERE practice_id = ?", p.id)
        at("2026-12-06T06:00:00Z")
        val none = job.tick(listOf(p.id)).getValue(p.id)
        assertEquals(0, none.digestSent); assertEquals(0, mail.sent.size)
    }

    @Test
    @DisplayName("AC98: mislukt versturen aan één ontvanger stopt de anderen niet; wordt geteld en niet dezelfde dag herhaald")
    fun digestFailure() {
        val p = practice()
        val bad = user(p); val good = user(p)
        val low = product(p, "Handschoen S"); count(p, low, "30", LocalDate.parse("2026-11-14"))
        doAnswer { inv ->
            val m = inv.getArgument<Mail>(0)
            if (m.to == bad) throw RuntimeException("smtp stuk") else mail.sent += m
        }.`when`(mail).send(anyMail())
        at("2026-12-05T06:00:00Z")
        val r = job.tick(listOf(p.id)).getValue(p.id)
        assertEquals(1, r.digestSent); assertEquals(1, r.digestFailed)
        assertEquals(listOf(good), mail.sent.map { it.to })
        mail.sent.clear(); at("2026-12-05T09:00:00Z")
        assertEquals(0, job.tick(listOf(p.id)).getValue(p.id).digestSent)
    }

    @Test
    @DisplayName("AC99 (TH6/TH13): twee praktijken: de digest van A bevat 0 items van B en gaat alleen naar gebruikers van A; J1 van A raakt B niet aan")
    fun tenantIsolation() {
        val a = practice(); val b = practice()
        val ua = user(a); val ub = user(b)
        val pa = product(a, "Alleen-A-product"); count(a, pa, "30", LocalDate.parse("2026-11-14"))
        val pb = product(b, "Alleen-B-product"); count(b, pb, "30", LocalDate.parse("2026-11-14"))
        at("2026-12-05T06:00:00Z")
        job.tick(listOf(a.id))
        assertNull(one("SELECT j1_last_on FROM practice WHERE id = ?", b.id))
        assertEquals(0L, one("SELECT count(*) FROM consumption_estimate WHERE practice_id = ?", b.id))
        assertEquals(0L, one("SELECT count(*) FROM alert WHERE practice_id = ?", b.id))
        assertTrue(mail.sent.isNotEmpty())
        val mailsA = mail.sent.toList(); mail.sent.clear()
        job.tick(listOf(b.id))
        val mailsB = mail.sent.toList()
        assertTrue(mailsA.all { "Alleen-A-product" in it.body && "Alleen-B-product" !in it.body })
        assertTrue(mailsB.all { "Alleen-B-product" in it.body && "Alleen-A-product" !in it.body })
        assertTrue(ua in mailsA.map { it.to } && ub !in mailsA.map { it.to })
        assertTrue(ub in mailsB.map { it.to } && ua !in mailsB.map { it.to })
    }

    @Test
    @DisplayName("AC100 (N4): J1 voor 2.000 producten in minder dan 60 seconden")
    fun performance() {
        val p = practice()
        sql("INSERT INTO product(id, practice_id, name, category_id, stock_unit, lead_time_days, safety_days, usage_override_per_day) SELECT gen_random_uuid(), ?, 'P' || lpad(g::text, 4, '0'), ?, 'doos', 3, 7, 1 FROM generate_series(1, 2000) g", p.id, glove)
        sql(
            "INSERT INTO stock_count(id, practice_id, product_id, kind, counted_qty, counted_on, user_id, expected_qty_at_count) " +
                "SELECT gen_random_uuid(), practice_id, id, 'physical', (right(name, 2)::int % 40), ?, ?, 0 FROM product WHERE practice_id = ?",
            Date.valueOf(LocalDate.parse("2026-12-05")), p.user, p.id,
        )
        at("2026-12-05T05:30:00Z")
        val t0 = System.nanoTime()
        assertTrue(job.tick(listOf(p.id)).getValue(p.id).ran)
        val secs = (System.nanoTime() - t0) / 1e9
        assertTrue(secs < 60, "J1 duurde $secs s")
        assertEquals(2000L, one("SELECT count(*) FROM consumption_estimate WHERE practice_id = ?", p.id))
    }
}
