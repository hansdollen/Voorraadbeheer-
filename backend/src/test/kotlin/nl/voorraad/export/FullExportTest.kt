// implements: [T38, A30, W13, AS33, N10, TH2, AC133, AC134, AC135, AC155]
package nl.voorraad.export

import nl.voorraad.storage.FileStore
import nl.voorraad.support.MutableClock
import nl.voorraad.support.Pg
import nl.voorraad.support.Sessions
import nl.voorraad.support.SpringIT
import nl.voorraad.support.TestClockConfig
import nl.voorraad.support.Users
import nl.voorraad.tenant.TenantContext
import org.junit.jupiter.api.AfterEach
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
import org.springframework.http.HttpMethod.POST
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.mock.web.MockHttpSession
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import tools.jackson.databind.json.JsonMapper
import java.io.ByteArrayInputStream
import java.io.OutputStream
import java.lang.management.ManagementFactory
import java.time.Instant
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.zip.ZipInputStream
import kotlin.random.Random

@AutoConfigureMockMvc
@Import(TestClockConfig::class)
class FullExportTest : SpringIT() {
    @Autowired lateinit var mvc: MockMvc
    @Autowired lateinit var encoder: PasswordEncoder
    @Autowired lateinit var clock: MutableClock
    @Autowired lateinit var files: FileStore
    @Autowired lateinit var exporter: FullExportService

    // andere testklassen kunnen de gedeelde klok verzet hebben
    @BeforeEach fun fixClock() = clock.set(Instant.parse("2026-12-04T09:00:00Z"))
    @AfterEach fun restoreClock() = clock.set(Instant.parse("2026-12-04T09:00:00Z"))

    private val glove = UUID.fromString("0193a000-0000-7000-8000-000000000001")
    private val json = JsonMapper.builder().build()

    private fun sql(q: String, vararg args: Any?) = Pg.owner().use { c ->
        c.prepareStatement(q).use { st -> args.forEachIndexed { i, a -> st.setObject(i + 1, a) }; st.executeUpdate() }
    }

    private class Ctx(val practice: UUID, val user: UUID, val email: String, val session: MockHttpSession)
    private fun ctx(role: String = "R1", practice: UUID? = null): Ctx =
        Users.create(encoder, role = role, practiceId = practice).let { Ctx(it.practiceId, it.id, it.email, Sessions.of(it, role, clock)) }

    private fun invoiceWithFile(c: Ctx, bytes: ByteArray, mime: String = "application/pdf"): UUID {
        val key = UUID.randomUUID().toString()
        files.put(key, bytes, mime)
        return UUID.randomUUID().also {
            sql(
                "INSERT INTO invoice(id, practice_id, file_key, file_sha256, mime, status, uploaded_by, extraction_model) VALUES (?, ?, ?, ?, ?, 'needs_review', ?, 'x')",
                it, c.practice, key, (UUID.randomUUID().toString() + UUID.randomUUID()).replace("-", ""), mime, c.user,
            )
        }
    }

    private fun fill(c: Ctx, name: String) {
        val p = UUID.randomUUID()
        sql("INSERT INTO product(id, practice_id, name, category_id, stock_unit, usage_override_per_day) VALUES (?, ?, ?, ?, 'stuk', 0.25)", p, c.practice, name, glove)
        Sessions.send(mvc, POST, "/api/stock-counts", c.session, """[{"productId":"$p","countedQty":2.5}]""").andExpect(status().isCreated)
        sql("INSERT INTO supplier(id, practice_id, name) VALUES (?, ?, ?)", UUID.randomUUID(), c.practice, "Leverancier van $name")
        sql(
            "INSERT INTO auth_token(id, practice_id, user_id, kind, token_hash, expires_at) VALUES (?, ?, ?, 'reset', ?, now())",
            UUID.randomUUID(), c.practice, c.user, Random.nextBytes(32),
        )
        sql("UPDATE app_user SET totp_secret_enc = ? WHERE id = ?", Random.nextBytes(16), c.user)
    }

    private fun zip(c: Ctx?): MockHttpServletResponse =
        (if (c == null) mvc.perform(get("/api/exports/full.zip")) else Sessions.send(mvc, GET, "/api/exports/full.zip", c.session, null)).andReturn().response

    private fun entries(bytes: ByteArray): Map<String, ByteArray> {
        val out = linkedMapOf<String, ByteArray>()
        ZipInputStream(ByteArrayInputStream(bytes)).use { z -> generateSequence { z.nextEntry }.forEach { e -> out[e.name] = z.readAllBytes() } }
        return out
    }

    private fun csv(bytes: ByteArray): List<String> = String(bytes, Charsets.UTF_8).removeSuffix("\r\n").split("\r\n")

    private fun audits(practice: UUID, action: String): Int = Pg.owner().use { cn ->
        cn.prepareStatement("SELECT count(*) FROM audit_event WHERE practice_id = ? AND action = ?").use { st ->
            st.setObject(1, practice); st.setString(2, action); st.executeQuery().use { rs -> rs.next(); rs.getInt(1) }
        }
    }

    @Test
    @DisplayName("AC133: anon 401; P2 403 'Alleen de praktijkhouder kan dit'; P1 200 ZIP met één CSV per tabel (komma, decimale punt, ISO-datum), facturen/ met originelen en manifest.json met aantallen")
    fun contents() {
        val p1 = ctx("R1"); val p2 = ctx("R2", p1.practice)
        fill(p1, "Composiet A2")
        val pdf = "%PDF-1.7 origineel".toByteArray()
        val inv = invoiceWithFile(p1, pdf)
        val png = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 1, 2, 3)
        val img = invoiceWithFile(p1, png, "image/png")

        assertEquals(401, zip(null).status)
        val denied = zip(p2)
        assertEquals(403, denied.status)
        assertTrue(denied.contentAsString.contains("Alleen de praktijkhouder kan dit"), denied.contentAsString)

        sql("INSERT INTO supplier(id, practice_id, name) VALUES (?, ?, ?)", UUID.randomUUID(), p1.practice, "Dental, Express")
        sql("INSERT INTO supplier(id, practice_id, name) VALUES (?, ?, ?)", UUID.randomUUID(), p1.practice, "Henry \"HS\" Schein")
        val res = zip(p1)
        assertEquals(200, res.status)
        assertEquals("application/zip", res.contentType)
        assertEquals("attachment; filename=\"voorraad-export-2026-12-04.zip\"", res.getHeader("Content-Disposition"))
        val e = entries(res.contentAsByteArray)
        val tables = listOf(
            "practice", "app_user", "category", "supplier", "product", "supplier_article", "invoice", "invoice_line",
            "stock_count", "stock_movement", "consumption_estimate", "alert", "audit_event",
        )
        assertEquals(tables.map { "$it.csv" }.toSet() + setOf("facturen/$inv.pdf", "facturen/$img.png", "manifest.json"), e.keys)
        assertTrue(e.getValue("facturen/$inv.pdf").contentEquals(pdf))
        assertTrue(e.getValue("facturen/$img.png").contentEquals(png))

        assertTrue(String(e.getValue("supplier.csv"), Charsets.UTF_8).contains(",\"Dental, Express\","), "RFC 4180: komma aangehaald")
        assertTrue(String(e.getValue("supplier.csv"), Charsets.UTF_8).contains(",\"Henry \"\"HS\"\" Schein\","), "RFC 4180: aanhalingsteken verdubbeld")
        val product = csv(e.getValue("product.csv"))
        assertTrue(product[0].split(",").containsAll(listOf("id", "name", "usage_override_per_day", "created_at")), product[0])
        assertEquals(2, product.size)
        assertTrue(product[1].contains(",Composiet A2,") && product[1].contains(",0.2500,"), product[1])
        val count = csv(e.getValue("stock_count.csv"))
        val cols = count[0].split(",")
        val row = count[1].split(",")
        assertEquals("2.500", row[cols.indexOf("counted_qty")])
        assertEquals("2026-12-04", row[cols.indexOf("counted_on")])
        assertTrue(row[cols.indexOf("created_at")].matches(Regex("\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}(\\.\\d+)?Z")), row[cols.indexOf("created_at")])
        assertFalse(String(e.getValue("product.csv"), Charsets.UTF_8).startsWith("﻿"), "machineformaat zonder BOM")

        val manifest = json.readTree(e.getValue("manifest.json"))
        assertEquals(p1.practice.toString(), manifest.get("practiceId").asString())
        assertEquals("2026-12-04T09:00:00Z", manifest.get("exportedAt").asString())
        assertEquals(1, manifest.get("tables").get("product").asInt())
        assertEquals(3, manifest.get("tables").get("app_user").asInt()) // Pg.newPractice maakt ook een eigenaar aan
        assertEquals(2, manifest.get("tables").get("invoice").asInt())
        assertEquals(2, manifest.get("files").asInt())
        for (t in tables) assertEquals(csv(e.getValue("$t.csv")).size - 1, manifest.get("tables").get(t).asInt(), t)
        assertEquals(1, audits(p1.practice, "export.full"))
    }

    @Test
    @DisplayName("AC134: geen password_hash, totp_secret of token-hashes in de ZIP; gebruikers wel met naam en e-mail; andere praktijk 0 rijen")
    fun noSecretsNoLeak() {
        val a = ctx("R1"); val b = ctx("R1")
        fill(a, "Product van A"); fill(b, "Product van B")
        invoiceWithFile(b, "%PDF B".toByteArray())
        val e = entries(zip(a).contentAsByteArray)
        val all = e.filterKeys { it.endsWith(".csv") }.values.joinToString("\n") { String(it, Charsets.UTF_8) }
        for (secret in listOf("password_hash", "totp_secret", "token_hash", "\$argon2")) assertFalse(all.contains(secret), "lek: $secret")
        assertFalse(e.keys.any { it.startsWith("auth_token") || it.startsWith("shedlock") }, e.keys.toString())
        val users = csv(e.getValue("app_user.csv"))
        assertTrue(users[0].split(",").containsAll(listOf("id", "email", "name", "role", "status")), users[0])
        assertEquals(3, users.size, "eigen gebruiker + eigenaar uit Pg.newPractice + kopregel")
        assertTrue(users.any { it.contains(a.email) && it.contains("Test Gebruiker") }, users.toString())
        assertFalse(all.contains(b.email) || all.contains("Product van B") || all.contains(b.practice.toString()), "rijen van praktijk B")
        assertFalse(e.keys.any { it.startsWith("facturen/") }, "factuur van B")
        val categories = csv(e.getValue("category.csv"))
        assertEquals(13, categories.size, "12 systeemcategorieën + kopregel")
    }

    @Test
    @DisplayName("AC135: export om 09:00:00, opnieuw om 09:09:59 -> 429 'probeer het over 10 minuten opnieuw', om 09:10:00 -> 200; audit export.full per geslaagde export; andere praktijk niet geremd")
    fun rateLimit() {
        clock.set(Instant.parse("2026-12-05T08:00:00Z"))
        val a = ctx("R1"); val b = ctx("R1")
        assertEquals(200, zip(a).status)
        clock.set(Instant.parse("2026-12-05T08:09:59Z"))
        val again = zip(a)
        assertEquals(429, again.status)
        assertTrue(again.contentAsString.contains("probeer het over 10 minuten opnieuw"), again.contentAsString)
        assertEquals("1", again.getHeader("Retry-After"))
        assertEquals(200, zip(b).status)
        clock.set(Instant.parse("2026-12-05T08:10:00Z"))
        assertEquals(200, zip(a).status)
        assertEquals(2, audits(a.practice, "export.full"))
        assertEquals(1, audits(b.practice, "export.full"))
    }

    @Test
    @DisplayName("AC155 (N10): A30 gestreamd — 500 facturen van 1 MB geven een vastgehouden heap-piek < 256 MB tijdens het schrijven")
    fun streaming() {
        val c = ctx("R1")
        // 500 facturen die naar hetzelfde bestand van 1 MB wijzen: elke get() levert een nieuwe kopie (zoals S3), de test-JVM houdt geen 500 MB vast
        val key = UUID.randomUUID().toString()
        files.put(key, Random.nextBytes(1_000_000), "application/pdf")
        repeat(500) {
            sql(
                "INSERT INTO invoice(id, practice_id, file_key, file_sha256, mime, status, uploaded_by, extraction_model) VALUES (?, ?, ?, ?, 'application/pdf', 'needs_review', ?, 'x')",
                UUID.randomUUID(), c.practice, key, (UUID.randomUUID().toString() + UUID.randomUUID()).replace("-", ""), c.user,
            )
        }
        val heap = ManagementFactory.getMemoryMXBean()
        System.gc(); Thread.sleep(200)
        val base = heap.heapMemoryUsage.used
        val peak = AtomicLong(base)
        val running = AtomicBoolean(true)
        // vastgehouden geheugen: na elke GC gemeten (afval van tijdelijke kopieën telt niet als piek)
        val sampler = Thread { while (running.get()) { System.gc(); peak.accumulateAndGet(heap.heapMemoryUsage.used, ::maxOf); Thread.sleep(20) } }.apply { start() }
        val written = AtomicLong()
        val sink = object : OutputStream() {
            override fun write(b: Int) { written.incrementAndGet() }
            override fun write(b: ByteArray, off: Int, len: Int) { written.addAndGet(len.toLong()) }
        }
        TenantContext.runAs(c.practice) { exporter.write(c.user) { sink } }
        running.set(false); sampler.join()
        assertTrue(written.get() > 500_000_000L, "ZIP bevat de originelen (${written.get()} bytes)")
        val delta = (peak.get() - base) / 1_000_000
        assertTrue(delta < 256, "heap-piek $delta MB")
    }
}
