// implements: [T37, A29, W13, TH16, AS32, N10, AC129, AC130, AC131, AC132, AC155]
package nl.voorraad.export

import nl.voorraad.support.MutableClock
import nl.voorraad.support.Pg
import nl.voorraad.support.Sessions
import nl.voorraad.support.SpringIT
import nl.voorraad.support.TestClockConfig
import nl.voorraad.support.Users
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import
import org.springframework.http.HttpMethod.GET
import org.springframework.http.HttpMethod.POST
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.mock.web.MockHttpSession
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import java.sql.Date
import java.time.LocalDate
import java.util.UUID

@AutoConfigureMockMvc
@Import(TestClockConfig::class)
class ExportCsvTest : SpringIT() {
    @Autowired lateinit var mvc: MockMvc
    @Autowired lateinit var encoder: PasswordEncoder
    @Autowired lateinit var clock: MutableClock

    // andere testklassen kunnen de gedeelde klok verzet hebben
    @BeforeEach fun fixClock() = clock.set(java.time.Instant.parse("2026-12-04T09:00:00Z"))

    private val glove = UUID.fromString("0193a000-0000-7000-8000-000000000001")

    private fun sql(q: String, vararg args: Any?) = Pg.owner().use { c ->
        c.prepareStatement(q).use { st -> args.forEachIndexed { i, a -> st.setObject(i + 1, a) }; st.executeUpdate() }
    }

    private class Ctx(val practice: UUID, val user: UUID, val session: MockHttpSession)
    private fun ctx(role: String = "R2", practice: UUID? = null): Ctx =
        Users.create(encoder, role = role, practiceId = practice).let { Ctx(it.practiceId, it.id, Sessions.of(it, role, clock)) }

    private fun product(c: Ctx, name: String, usage: String? = "0.5"): UUID = UUID.randomUUID().also {
        sql(
            "INSERT INTO product(id, practice_id, name, category_id, stock_unit, lead_time_days, safety_days, usage_override_per_day) VALUES (?, ?, ?, ?, 'stuk', 3, 7, ?::numeric)",
            it, c.practice, name, glove, usage,
        )
    }

    private fun supplier(c: Ctx, name: String): UUID = UUID.randomUUID().also { sql("INSERT INTO supplier(id, practice_id, name) VALUES (?, ?, ?)", it, c.practice, name) }

    private fun invoice(c: Ctx, supplier: UUID, number: String, date: LocalDate, status: String = "booked"): UUID = UUID.randomUUID().also {
        sql(
            "INSERT INTO invoice(id, practice_id, supplier_id, invoice_number, invoice_date, file_key, file_sha256, mime, status, uploaded_by, extraction_model) VALUES (?, ?, ?, ?, ?, ?, ?, 'application/pdf', ?, ?, 'x')",
            it, c.practice, supplier, number, Date.valueOf(date), UUID.randomUUID().toString(), (UUID.randomUUID().toString() + UUID.randomUUID()).replace("-", ""), status, c.user,
        )
    }

    private fun line(c: Ctx, invoice: UUID, no: Int, desc: String, sku: String?, qty: String, price: Long?, discount: Long, total: Long?, vat: String?, product: UUID?): UUID = UUID.randomUUID().also {
        sql(
            "INSERT INTO invoice_line(id, practice_id, invoice_id, line_no, raw_description, supplier_sku, quantity, unit_price_cents, discount_cents, line_total_cents, vat_rate, line_type, product_id, match_status, units_per_pack) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?::numeric, ?, ?, ?, ?::numeric, 'product', ?, 'confirmed', 1)",
            it, c.practice, invoice, no, desc, sku, qty, price, discount, total, vat, product,
        )
    }

    private fun adjust(c: Ctx, product: UUID, qty: String, on: LocalDate, reason: String) = sql(
        "INSERT INTO stock_movement(id, practice_id, product_id, type, qty_delta, occurred_on, user_id, reason) VALUES (?, ?, ?, 'manual_adjustment', ?::numeric, ?, ?, ?)",
        UUID.randomUUID(), c.practice, product, qty, Date.valueOf(on), c.user, reason,
    )

    private fun export(c: Ctx?, path: String): MockHttpServletResponse =
        (if (c == null) mvc.perform(get(path)) else Sessions.send(mvc, GET, path, c.session, null)).andReturn().response

    private fun lines(res: MockHttpServletResponse): List<String> {
        val bytes = res.contentAsByteArray
        assertEquals(listOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()), bytes.take(3), "UTF-8 met BOM")
        return String(bytes, Charsets.UTF_8).removePrefix("﻿").removeSuffix("\r\n").split("\r\n")
    }

    private fun audits(practice: UUID): List<String> = Pg.owner().use { cn ->
        cn.prepareStatement("SELECT action || ' ' || after::text FROM audit_event WHERE practice_id = ? AND action LIKE 'export.%' ORDER BY at, id").use { st ->
            st.setObject(1, practice)
            st.executeQuery().use { rs -> generateSequence { if (rs.next()) rs.getString(1) else null }.toList() }
        }
    }

    @Test
    @DisplayName("AC129: periode max 7 jaar, beide grenzen inclusief: 2020-01-01..2026-12-31 ok, ..2027-01-01 400, from = to ok, from na to 400, ontbrekend of ongeldig 400")
    fun period() {
        val c = ctx()
        val ok = export(c, "/api/exports/movements.csv?from=2020-01-01&to=2026-12-31")
        assertEquals(200, ok.status)
        val tooLong = export(c, "/api/exports/movements.csv?from=2020-01-01&to=2027-01-01")
        assertEquals(400, tooLong.status)
        assertTrue(tooLong.contentAsString.contains("Kies een periode van maximaal 7 jaar"), tooLong.contentAsString)
        assertEquals(200, export(c, "/api/exports/movements.csv?from=2026-03-15&to=2026-03-15").status)
        val reversed = export(c, "/api/exports/invoice-lines.csv?from=2026-03-16&to=2026-03-15")
        assertEquals(400, reversed.status)
        assertTrue(reversed.contentAsString.contains("Begindatum ligt na de einddatum"), reversed.contentAsString)
        assertEquals(400, export(c, "/api/exports/invoice-lines.csv?from=2026-01-01").status)
        val noFrom = export(c, "/api/exports/movements.csv?to=2026-03-15")
        assertEquals(400, noFrom.status)
        assertTrue(noFrom.contentAsString.contains("Kies een begin- en einddatum"), noFrom.contentAsString)
        assertEquals(400, export(c, "/api/exports/movements.csv?from=15-03-2026&to=2026-03-16").status)
        assertEquals(200, export(c, "/api/exports/invoice-lines.csv?from=2020-01-01&to=2026-12-31").status)
        assertEquals(400, export(c, "/api/exports/invoice-lines.csv?from=2020-01-01&to=2027-01-01").status)
        assertEquals(404, export(c, "/api/exports/products.csv").status)
    }

    @Test
    @DisplayName("AC130: factuurregels-CSV in Excel-NL: ; gescheiden, UTF-8 met BOM, bedrag 6,95, datum 15-03-2026, aantal 2,5, Nederlandse kopregel; alleen geboekte facturen binnen de periode")
    fun invoiceLines() {
        val c = ctx()
        val henry = supplier(c, "Henry Schein")
        val p = product(c, "Handschoen M")
        val inv = invoice(c, henry, "F-2026-001", LocalDate.of(2026, 3, 15))
        line(c, inv, 1, "Handschoen nitril M", "HS-1", "2.5", 695, 50, 1688, "21", p)
        line(c, inv, 2, "Verzendkosten", null, "1", null, 0, null, null, null)
        line(c, invoice(c, henry, "F-OUD", LocalDate.of(2026, 3, 14)), 1, "buiten periode", null, "1", 1, 0, 1, "21", p)
        line(c, invoice(c, henry, "F-OPEN", LocalDate.of(2026, 3, 15), status = "needs_review"), 1, "niet geboekt", null, "1", 1, 0, 1, "21", p)
        val res = export(c, "/api/exports/invoice-lines.csv?from=2026-03-15&to=2026-03-31")
        assertEquals(200, res.status)
        assertTrue(res.contentType!!.startsWith("text/csv"), res.contentType)
        assertEquals("attachment; filename=\"factuurregels-2026-03-15-2026-03-31.csv\"", res.getHeader("Content-Disposition"))
        val l = lines(res)
        assertEquals("Leverancier;Factuurnummer;Factuurdatum;Regel;Omschrijving;SKU;Aantal;Stukprijs (EUR);Korting (EUR);Regeltotaal (EUR);Btw (%);Product", l[0])
        assertEquals("Henry Schein;F-2026-001;15-03-2026;1;Handschoen nitril M;HS-1;2,5;6,95;0,50;16,88;21;Handschoen M", l[1])
        assertEquals("Henry Schein;F-2026-001;15-03-2026;2;Verzendkosten;;1;;0,00;;;", l[2])
        assertEquals(3, l.size)
    }

    @Test
    @DisplayName("AC131 (TH16): tekstcellen die met = + - @ tab of CR beginnen krijgen een '; getalkolom -3,6 blijft het getal -3,6; ; en \" worden aangehaald")
    fun injection() {
        val c = ctx()
        val today = LocalDate.of(2026, 12, 4)
        val names = listOf("=HYPERLINK(\"x\")", "+cmd|calc", "-2+3", "@SUM(1)", "\tTab", "\rCR", "Normaal; met puntkomma")
        names.forEach { adjust(c, product(c, it), "-3.6", today, "breuk") }
        adjust(c, product(c, "Reden-test"), "1", today, "=1+1")
        val l = lines(export(c, "/api/exports/movements.csv?from=2026-12-04&to=2026-12-04"))
        assertEquals("Datum;Product;Type;Aantal;Eenheid;Bron;Reden;Gebruiker", l[0])
        val body = l.drop(1).sorted()
        assertEquals(8, body.size, body.joinToString("\n"))
        val expected = listOf(
            "04-12-2026;\"'=HYPERLINK(\"\"x\"\")\";Correctie;-3,6;stuk;Handmatig;breuk;Test Gebruiker",
            "04-12-2026;\"'\rCR\";Correctie;-3,6;stuk;Handmatig;breuk;Test Gebruiker",
            "04-12-2026;'\tTab;Correctie;-3,6;stuk;Handmatig;breuk;Test Gebruiker",
            "04-12-2026;'+cmd|calc;Correctie;-3,6;stuk;Handmatig;breuk;Test Gebruiker",
            "04-12-2026;'-2+3;Correctie;-3,6;stuk;Handmatig;breuk;Test Gebruiker",
            "04-12-2026;'@SUM(1);Correctie;-3,6;stuk;Handmatig;breuk;Test Gebruiker",
            "04-12-2026;\"Normaal; met puntkomma\";Correctie;-3,6;stuk;Handmatig;breuk;Test Gebruiker",
            "04-12-2026;Reden-test;Correctie;1;stuk;Handmatig;'=1+1;Test Gebruiker",
        ).sorted()
        assertEquals(expected, body)
    }

    @Test
    @DisplayName("AC132: anon 401; P1 en P2 200 op alle drie; export van A bevat 0 rijen van B; elke export schrijft audit export.csv met type en periode")
    fun accessAndAudit() {
        val a1 = ctx("R1"); val a2 = ctx("R2", a1.practice); val b = ctx("R1")
        val day = LocalDate.of(2026, 12, 4)
        adjust(a1, product(a1, "Alleen A"), "2", day, "start")
        adjust(b, product(b, "Alleen B"), "2", day, "start")
        val hb = supplier(b, "Leverancier B"); line(b, invoice(b, hb, "B-1", day), 1, "regel B", null, "1", 100, 0, 100, "21", null)
        val ha = supplier(a1, "Leverancier A"); line(a1, invoice(a1, ha, "A-1", day), 1, "regel A", null, "1", 100, 0, 100, "21", null)
        val paths = listOf("/api/exports/stock.csv", "/api/exports/movements.csv?from=2026-12-01&to=2026-12-04", "/api/exports/invoice-lines.csv?from=2026-12-01&to=2026-12-04")
        for (p in paths) {
            assertEquals(401, export(null, p).status, p)
            for (who in listOf(a1, a2)) {
                val r = export(who, p)
                assertEquals(200, r.status, p)
                val text = r.contentAsString
                assertTrue(!text.contains("Alleen B") && !text.contains("regel B") && !text.contains("Leverancier B"), "lek van B in $p")
            }
        }
        assertTrue(export(a1, paths[0]).contentAsString.contains("Alleen A"))
        assertTrue(export(a1, paths[1]).contentAsString.contains("Alleen A"))
        assertTrue(export(a1, paths[2]).contentAsString.contains("regel A"))
        val log = audits(a1.practice)
        assertEquals(9, log.size, log.joinToString("\n"))
        assertTrue(log.all { it.startsWith("export.csv ") }, log.joinToString("\n"))
        assertTrue(log.count { it.contains("\"type\": \"stock\"") } == 3, log.joinToString("\n"))
        assertTrue(log.count { it.contains("\"type\": \"movements\"") && it.contains("\"from\": \"2026-12-01\"") && it.contains("\"to\": \"2026-12-04\"") } == 3, log.joinToString("\n"))
        assertTrue(log.count { it.contains("\"type\": \"invoice-lines\"") } == 3, log.joinToString("\n"))
        assertEquals(0, audits(b.practice).size)
        assertEquals(400, export(a1, "/api/exports/movements.csv?from=2026-12-04&to=2026-12-01").status)
        assertEquals(9, audits(a1.practice).size, "mislukte export schrijft geen audit")
    }

    @Test
    @DisplayName("AC132: voorraad-CSV = A11-kolommen (stand nu) met verwacht, verbruik, bestelpunt en status in Nederlands formaat")
    fun stock() {
        val c = ctx()
        val p = product(c, "Alcohol 70%")
        Sessions.send(mvc, POST, "/api/stock-counts", c.session, """[{"productId":"$p","countedQty":4.25}]""").andExpect(status().isCreated)
        val res = export(c, "/api/exports/stock.csv")
        assertEquals("attachment; filename=\"voorraad-2026-12-04.csv\"", res.getHeader("Content-Disposition"))
        val l = lines(res)
        assertEquals("Product;Categorie;Eenheid;Verwacht;Verbruik per dag;Methode;Bestelpunt;Status;Op naar verwachting;Laatste ontvangst;Laatste prijs (EUR)", l[0])
        assertEquals("Alcohol 70%;Handschoenen;stuk;4,25;0,5;Handmatig;5;Nu bestellen;12-12-2026;;", l[1])
        assertEquals(2, l.size)
        Sessions.send(mvc, GET, "/api/dashboard/stock", c.session, null).andExpect(jsonPath("$.items[0].status").value("reorder_now"))
    }

    @Test
    @DisplayName("AC155 (N10): bewegingen-export van 20.000 regels (1 jaar) binnen 5 s")
    fun performance() {
        val c = ctx()
        val p = product(c, "Veel")
        Pg.owner().use { cn ->
            cn.prepareStatement(
                "INSERT INTO stock_movement(id, practice_id, product_id, type, qty_delta, occurred_on, user_id, reason) " +
                    "SELECT gen_random_uuid(), ?, ?, 'manual_adjustment', 1, DATE '2026-01-01' + (g % 365), ?, 'bulk' FROM generate_series(1, 20000) g",
            ).use { st -> st.setObject(1, c.practice); st.setObject(2, p); st.setObject(3, c.user); st.executeUpdate() }
        }
        export(c, "/api/exports/movements.csv?from=2026-01-01&to=2026-12-31") // opwarmen
        val start = System.nanoTime()
        val res = export(c, "/api/exports/movements.csv?from=2026-01-01&to=2026-12-31")
        val ms = (System.nanoTime() - start) / 1_000_000
        assertEquals(200, res.status)
        assertEquals(20_001, lines(res).size)
        assertTrue(ms < 5_000, "duurde $ms ms")
    }
}
