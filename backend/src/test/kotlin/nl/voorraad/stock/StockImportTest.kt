// implements: [T41, A28, W11, E9, E10, AS31, AS37, PA4, AC143, AC144, AC145, AC146]
package nl.voorraad.stock

import nl.voorraad.support.MutableClock
import nl.voorraad.support.Pg
import nl.voorraad.support.Sessions
import nl.voorraad.support.SpringIT
import nl.voorraad.support.TestClockConfig
import nl.voorraad.support.Users
import jakarta.servlet.http.Cookie
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.mock.web.MockHttpSession
import org.springframework.mock.web.MockMultipartFile
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.math.BigDecimal
import java.sql.Date
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

@AutoConfigureMockMvc
@Import(TestClockConfig::class)
class StockImportTest : SpringIT() {
    @Autowired lateinit var mvc: MockMvc
    @Autowired lateinit var encoder: PasswordEncoder
    @Autowired lateinit var clock: MutableClock

    @AfterEach fun restoreClock() = clock.set(Instant.parse("2026-12-04T09:00:00Z"))

    private val glove = UUID.fromString("0193a000-0000-7000-8000-000000000001")
    private val json = JsonMapper.builder().build()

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

    private fun eq(expected: String, actual: Any?) = assertEquals(0, BigDecimal(expected).compareTo(BigDecimal(actual.toString())), "verwacht $expected, kreeg $actual")

    private class Ctx(val practice: UUID, val user: UUID, val session: MockHttpSession)
    private fun ctx(role: String = "R2", practice: UUID? = null): Ctx =
        Users.create(encoder, role = role, practiceId = practice).let { Ctx(it.practiceId, it.id, Sessions.of(it, role, clock)) }

    private fun product(c: Ctx, name: String, status: String = "active"): UUID = UUID.randomUUID().also {
        sql("INSERT INTO product(id, practice_id, name, category_id, stock_unit, status, usage_override_per_day) VALUES (?, ?, ?, ?, 'stuk', ?, 0.5)", it, c.practice, name, glove, status)
    }

    private fun article(c: Ctx, product: UUID, sku: String, supplierName: String = "Henry Schein") {
        val s = rows("SELECT id FROM supplier WHERE practice_id = ? AND name = ?", c.practice, supplierName).firstOrNull()?.get("id")
            ?: UUID.randomUUID().also { sql("INSERT INTO supplier(id, practice_id, name) VALUES (?, ?, ?)", it, c.practice, supplierName) }
        sql(
            "INSERT INTO supplier_article(id, practice_id, supplier_id, supplier_sku, normalized_description, order_unit, units_per_pack, product_id) VALUES (?, ?, ?, ?, ?, 'doos', 1, ?)",
            UUID.randomUUID(), c.practice, s, sku, "omschrijving $sku", product,
        )
    }

    private fun send(c: Ctx?, csv: ByteArray, dryRun: Boolean, token: String? = null): MockHttpServletResponse {
        val s = c?.session ?: MockHttpSession()
        val csrf = mvc.perform(get("/api/auth/csrf").session(s)).andReturn().response.getCookie("XSRF-TOKEN")!!.value
        val b = multipart("/api/stock-counts/import" + if (dryRun) "?dry_run=true" else "")
            .file(MockMultipartFile("file", "voorraad.csv", "text/csv", csv))
            .session(s).cookie(Cookie("XSRF-TOKEN", csrf)).header("X-XSRF-TOKEN", csrf)
        if (token != null) b.param("import_token", token)
        return mvc.perform(b).andReturn().response
    }

    private fun dry(c: Ctx, csv: String): JsonNode {
        val r = send(c, csv.toByteArray(), true)
        assertEquals(200, r.status, r.contentAsString)
        return json.readTree(r.contentAsString)
    }

    private fun lines(n: JsonNode) = n.get("lines").toList()
    private fun text(n: JsonNode?, field: String): String? = n?.get(field)?.takeUnless { it.isNull }?.asString()

    @Test
    @DisplayName("AC143: 1.000 regels ok, 1.001 -> 400; 1 MB ok, 1 MB + 1 byte -> 400; token op 9:59 min geldig, op 10:00 -> 409; bestand gewijzigd na dry-run -> 409")
    fun limits() {
        val c = ctx()
        fun many(n: Int) = "sku;aantal\n" + (1..n).joinToString("\n") { "ONBEKEND-$it;1" }
        assertEquals(200, send(c, many(1000).toByteArray(), true).status)
        val big = send(c, many(1001).toByteArray(), true)
        assertEquals(400, big.status); assertTrue(big.contentAsString.contains("Bestand te groot of meer dan 1.000 regels"), big.contentAsString)
        val header = "product;aantal\n"
        fun sized(total: Int): ByteArray {
            val line = "x".repeat(1100) + ";1\n"
            val sb = StringBuilder(header)
            while (sb.length + line.length < total) sb.append(line)
            sb.append("y".repeat(total - sb.length - 2)).append(";1")
            return sb.toString().toByteArray().also { assertEquals(total, it.size) }
        }
        assertEquals(200, send(c, sized(1024 * 1024), true).status)
        val tooBig = send(c, sized(1024 * 1024 + 1), true)
        assertEquals(400, tooBig.status); assertTrue(tooBig.contentAsString.contains("Bestand te groot of meer dan 1.000 regels"), tooBig.contentAsString)

        val p = product(c, "Handschoen M"); val q = product(c, "Handschoen L")
        clock.set(Instant.parse("2026-12-04T09:00:00Z"))
        val ok = "product;aantal\nHandschoen M;4"
        val token = text(dry(c, ok), "importToken")!!
        clock.set(Instant.parse("2026-12-04T09:09:59Z"))
        val imported = send(c, ok.toByteArray(), false, token)
        assertEquals(201, imported.status, imported.contentAsString)
        assertEquals(1, rows("SELECT 1 FROM stock_count WHERE product_id = ? AND source = 'import'", p).size)

        clock.set(Instant.parse("2026-12-04T09:10:00Z"))
        val ok2 = "product;aantal\nHandschoen L;5"
        val token2 = text(dry(c, ok2), "importToken")!!
        clock.set(Instant.parse("2026-12-04T09:20:00Z"))
        val expired = send(c, ok2.toByteArray(), false, token2)
        assertEquals(409, expired.status); assertTrue(expired.contentAsString.contains("voorbeeld is verlopen"), expired.contentAsString)
        val token3 = text(dry(c, ok2), "importToken")!!
        assertEquals(409, send(c, "product;aantal\nHandschoen L;50".toByteArray(), false, token3).status, "ander bestand dan in het voorbeeld")
        assertEquals(400, send(c, ok2.toByteArray(), false, null).status, "zonder token")
        assertEquals(409, send(ctx("R2", c.practice), ok2.toByteArray(), false, token3).status, "token van een andere gebruiker")
        assertEquals(0, rows("SELECT 1 FROM stock_count WHERE product_id = ?", q).size)
        assertEquals(201, send(c, ok2.toByteArray(), false, token3).status)
    }

    @Test
    @DisplayName("AC144: sku bij 2 producten -> 'sku dubbelzinnig, gebruik productnaam'; naam in andere hoofdletters gevonden; sku en naam van hetzelfde product -> fout op regel 2; onbekend -> 'product niet gevonden'; samengevoegd/gearchiveerd niet; foutregel -> geen token en niets aangemaakt")
    fun matching() {
        val c = ctx()
        val filtek = product(c, "Filtek Supreme XTE A2"); article(c, filtek, "6033A2")
        val a = product(c, "Gaas 5x5"); article(c, a, "DUP-1", "Henry Schein")
        val b = product(c, "Gaas 10x10"); article(c, b, "dup-1", "Dental Express")
        val wipe = product(c, "Desinfectiedoekjes"); article(c, wipe, "DES-9")
        product(c, "Oud product", status = "archived")
        val res = dry(c, "product;aantal\n6033A2;4\nfiltek supreme xte a2 ;5\nDUP-1;2\n  gaas 10X10 ;3\nXYZ-99;3\nOud product;1\ndes-9;7")
        val l = lines(res)
        assertEquals(7, l.size)
        assertEquals(1, l[0].get("line").asInt()); assertEquals(filtek.toString(), text(l[0], "productId")); assertEquals("sku", text(l[0], "foundVia")); assertNull(text(l[0], "error"))
        assertEquals("Regel 2: product staat al op regel 1", text(l[1], "error"))
        assertEquals("sku dubbelzinnig, gebruik productnaam", text(l[2], "error"))
        assertEquals(b.toString(), text(l[3], "productId")); assertEquals("naam", text(l[3], "foundVia")); assertEquals("Gaas 10x10", text(l[3], "productName"))
        assertEquals("product niet gevonden", text(l[4], "error"))
        assertEquals("product niet gevonden", text(l[5], "error"))
        assertEquals(wipe.toString(), text(l[6], "productId")); assertEquals("sku", text(l[6], "foundVia"))
        assertEquals(false, res.get("valid").asBoolean())
        assertNull(text(res, "importToken"))
        assertEquals(0, rows("SELECT 1 FROM stock_count WHERE practice_id = ?", c.practice).size)

        // alles of niets bij het importeren: na een geldig voorbeeld wordt een product gearchiveerd -> 422 en geen enkele telling
        val good = "sku;aantal\n6033A2;4\nDES-9;7"
        val token = text(dry(c, good), "importToken")!!
        sql("UPDATE product SET status = 'archived' WHERE id = ?", wipe)
        val r = send(c, good.toByteArray(), false, token)
        assertEquals(422, r.status); assertTrue(r.contentAsString.contains("Regel 2: product niet gevonden"), r.contentAsString)
        assertEquals(0, rows("SELECT 1 FROM stock_count WHERE practice_id = ?", c.practice).size)
        assertEquals(0, rows("SELECT 1 FROM stock_movement WHERE practice_id = ?", c.practice).size)
        val other = ctx()
        val r2 = dry(other, "sku;aantal\n6033A2;4")
        assertEquals("product niet gevonden", text(lines(r2)[0], "error"), "andere praktijk ziet de sku niet")
    }

    @Test
    @DisplayName("AC145: '0,5' en '0.5' -> 0,5; '-1' fout; '1,0005' fout (max 3 decimalen); datums 15-03-2026 en 2026-03-15, leeg = vandaag, morgen fout, vóór de laatste telling fout, gelijk ok met waarschuwing 'heeft al telling van <datum>'")
    fun values() {
        val c = ctx()
        val names = (1..10).map { "P$it" }
        val ids = names.associateWith { product(c, it) }
        // P9 en P10 hebben een telling op 15-03-2026
        sql("INSERT INTO stock_count(id, practice_id, product_id, kind, counted_qty, counted_on, user_id, expected_qty_at_count) VALUES (?, ?, ?, 'physical', 2, DATE '2026-03-15', ?, 0)", UUID.randomUUID(), c.practice, ids["P9"], c.user)
        sql("INSERT INTO stock_count(id, practice_id, product_id, kind, counted_qty, counted_on, user_id, expected_qty_at_count) VALUES (?, ?, ?, 'physical', 2, DATE '2026-03-15', ?, 0)", UUID.randomUUID(), c.practice, ids["P10"], c.user)
        // een latere, ingetrokken telling telt niet als 'laatste telling'
        sql("INSERT INTO stock_count(id, practice_id, product_id, kind, counted_qty, counted_on, user_id, expected_qty_at_count, voided_at, voided_by, void_reason) VALUES (?, ?, ?, 'physical', 2, DATE '2026-06-01', ?, 0, now(), ?, 'typfout')", UUID.randomUUID(), c.practice, ids["P10"], c.user, c.user)
        val res = dry(
            c,
            "product;aantal;datum\nP1;0,5;\nP2;0.5;\nP3;-1;\nP4;1,0005;\nP5;3;15-03-2026\nP6;3;2026-03-15\nP7;3;2026-12-05\nP8;abc;\nP9;3;14-03-2026\nP10;3;15-03-2026",
        )
        val l = lines(res)
        eq("0.5", text(l[0], "qty")); assertEquals("2026-12-04", text(l[0], "countedOn"))
        eq("0.5", text(l[1], "qty"))
        assertEquals("Aantal moet 0 of meer zijn", text(l[2], "error"))
        assertEquals("Maximaal 3 decimalen", text(l[3], "error"))
        assertEquals("2026-03-15", text(l[4], "countedOn")); assertNull(text(l[4], "error"))
        assertEquals("2026-03-15", text(l[5], "countedOn"))
        assertEquals("Datum ligt in de toekomst", text(l[6], "error"))
        assertEquals("Aantal is geen getal", text(l[7], "error"))
        assertEquals("Datum ligt vóór de laatste telling (15-03-2026)", text(l[8], "error"))
        assertNull(text(l[9], "error")); assertEquals("heeft al telling van 15-03-2026", text(l[9], "warning")); assertEquals("2026-03-15", text(l[9], "lastCountOn"))
        val alt = dry(c, "﻿SKU,Aantal,Datum\nonbekend,\"0,5\",\n")
        assertEquals("product niet gevonden", text(lines(alt)[0], "error")); eq("0.5", text(lines(alt)[0], "qty"))
        val bad = send(c, "naam;hoeveel\nP1;1".toByteArray(), true)
        assertEquals(400, bad.status); assertTrue(bad.contentAsString.contains("Kopregel"), bad.contentAsString)
        assertEquals(400, send(c, "product;aantal\n".toByteArray(), true).status, "geen regels")
    }

    @Test
    @DisplayName("AC146: 120 geldige regels -> 120 tellingen source=import, count_correction per product, E11 herberekend (< 1 s per product), audit stock.count_import met 120; anon 401, P1 en P2 ok")
    fun importAll() {
        val p1 = ctx("R1"); val p2 = ctx("R2", p1.practice)
        val ids = (1..120).map { product(p1, "Artikel $it") }
        val csv = "product;aantal\n" + (1..120).joinToString("\n") { "Artikel $it;$it" }
        assertEquals(401, send(null, csv.toByteArray(), true).status)
        val token = text(dry(p2, csv), "importToken")!!
        val start = System.nanoTime()
        val r = send(p2, csv.toByteArray(), false, token)
        val ms = (System.nanoTime() - start) / 1_000_000
        assertEquals(201, r.status, r.contentAsString)
        assertEquals(120, json.readTree(r.contentAsString).get("imported").asInt())
        assertTrue(ms < 120_000, "duurde $ms ms")
        assertEquals(120, rows("SELECT 1 FROM stock_count WHERE practice_id = ? AND source = 'import' AND counted_on = DATE '2026-12-04' AND user_id = ?", p1.practice, p2.user).size)
        assertEquals(120, rows("SELECT 1 FROM stock_movement WHERE practice_id = ? AND type = 'count_correction'", p1.practice).size)
        val e = rows("SELECT expected_qty, stock_status FROM consumption_estimate WHERE product_id = ?", ids[9]).single()
        eq("10", e["expected_qty"]); assertTrue(e["stock_status"] in setOf("ok", "unknown"), e["stock_status"].toString()) // telling 10, geen verbruik bekend
        val audit = rows("SELECT user_id, after::text AS after FROM audit_event WHERE practice_id = ? AND action = 'stock.count_import'", p1.practice).single()
        assertEquals(p2.user, audit["user_id"]); assertTrue(audit["after"].toString().contains("\"lines\": 120"), audit["after"].toString())
        val again = "product;aantal\nArtikel 1;2"
        assertEquals(201, send(p1, again.toByteArray(), false, text(dry(p1, again), "importToken")).status, "P1 mag ook")
        assertEquals(1, rows("SELECT 1 FROM stock_count WHERE product_id = ? AND voided_at IS NULL AND counted_qty = 2", ids[0]).size)
    }

    @Test
    @DisplayName("AC143 (replay, DV56): hetzelfde token na een geslaagde import nog eens -> 409, geen dubbele tellingen en één audit")
    fun replay() {
        val c = ctx(); val p = product(c, "Replay M")
        clock.set(Instant.parse("2026-12-04T09:00:00Z"))
        val ok = "product;aantal\nReplay M;4"
        val token = text(dry(c, ok), "importToken")!!
        assertEquals(201, send(c, ok.toByteArray(), false, token).status)
        val again = send(c, ok.toByteArray(), false, token)
        assertEquals(409, again.status, again.contentAsString); assertTrue(again.contentAsString.contains("voorbeeld is verlopen"), again.contentAsString)
        assertEquals(1, rows("SELECT 1 FROM stock_count WHERE product_id = ?", p).size)
        assertEquals(1, rows("SELECT 1 FROM audit_event WHERE practice_id = ? AND action = 'stock.count_import'", c.practice).size)
        assertEquals(201, send(c, ok.toByteArray(), false, text(dry(c, ok), "importToken")).status, "nieuw voorbeeld = nieuw token")
    }
}
