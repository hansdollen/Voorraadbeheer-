// implements: [T43, PA6, TH17, TH4, A1, J2, W14, AC148, AC149, AC150, AC151]
package nl.voorraad.extraction

import com.sun.net.httpserver.HttpServer
import jakarta.servlet.http.Cookie
import nl.voorraad.storage.FileStore
import nl.voorraad.support.MutableClock
import nl.voorraad.support.Pg
import nl.voorraad.support.Sessions
import nl.voorraad.support.SpringIT
import nl.voorraad.support.TestClockConfig
import nl.voorraad.support.Users
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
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
import java.math.BigDecimal
import java.net.InetSocketAddress
import java.time.Duration
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

@AutoConfigureMockMvc
@Import(TestClockConfig::class)
class EInvoiceFlowTest : SpringIT() {
    @Autowired lateinit var mvc: MockMvc
    @Autowired lateinit var encoder: PasswordEncoder
    @Autowired lateinit var clock: MutableClock
    @Autowired lateinit var job: ExtractionJob
    @Autowired lateinit var stub: StubExtractor
    @Autowired lateinit var files: FileStore

    private val noteMsg = "Alleen PDF, JPG, PNG, HEIC of XML (e-factuur)"

    @BeforeEach
    fun isolate() {
        clock.advance(Duration.ofMinutes(1))
        sql("UPDATE invoice SET next_attempt_at = NULL WHERE status IN ('uploaded', 'extracting')")
        stub.calls.clear()
        stub.next = ExtractionResult.Failed("AI niet gebruikt in deze test", false)
    }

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

    private fun session(): MockHttpSession {
        val owner = Users.create(encoder, role = "R1")
        val u = Users.create(encoder, role = "R2", practiceId = owner.practiceId)
        return Sessions.of(u, "R2", clock)
    }

    private fun upload(s: MockHttpSession, bytes: ByteArray, name: String, type: String): MockHttpServletResponse {
        val t = mvc.perform(get("/api/auth/csrf").session(s)).andReturn().response.getCookie("XSRF-TOKEN")!!.value
        return mvc.perform(multipart("/api/invoices").file(MockMultipartFile("file", name, type, bytes)).session(s).cookie(Cookie("XSRF-TOKEN", t)).header("X-XSRF-TOKEN", t))
            .andReturn().response
    }

    private fun idOf(r: MockHttpServletResponse): UUID {
        assertEquals(202, r.status, r.contentAsString)
        return UUID.fromString(Regex("\"id\":\"([0-9a-f-]{36})\"").find(r.contentAsString)!!.groupValues[1])
    }

    private fun invoice(id: UUID) = rows("SELECT status, mime, extraction_model, extraction_error, total_excl_cents, sum_check FROM invoice WHERE id = ?", id).single()

    @Test
    @DisplayName("AC151: .xml (UBL) geaccepteerd als application/xml; .exe en .txt -> 415 'Alleen PDF, JPG, PNG, HEIC of XML (e-factuur)'; pdf met niet-XML-bijlage blijft 415 (TH4)")
    fun upload() {
        val s = session()
        val id = idOf(upload(s, EInvoiceFixtures.ubl(number = "AC151-${UUID.randomUUID()}").toByteArray(), "factuur.xml", "text/xml"))
        assertEquals("application/xml", invoice(id)["mime"])
        val exe = upload(s, byteArrayOf(0x4D, 0x5A, 0x90.toByte(), 0x00) + ByteArray(200), "factuur.exe", "application/octet-stream")
        assertEquals(415, exe.status); assertTrue(exe.contentAsString.contains(noteMsg), exe.contentAsString)
        val txt = upload(s, "Factuur 2026-11: 10 dozen handschoenen".toByteArray(), "factuur.txt", "text/plain")
        assertEquals(415, txt.status); assertTrue(txt.contentAsString.contains(noteMsg), txt.contentAsString)
        val withExe = upload(s, EInvoiceFixtures.pdfWith("factur-x.xml" to EInvoiceFixtures.ubl().toByteArray(), "virus.exe" to byteArrayOf(0x4D, 0x5A)), "f.pdf", "application/pdf")
        assertEquals(415, withExe.status, withExe.contentAsString)
        // pdf met alleen een ingesloten e-factuur is geen 'actieve inhoud' meer
        idOf(upload(s, EInvoiceFixtures.pdfWith("factur-x.xml" to EInvoiceFixtures.ubl(number = "AC151p-${UUID.randomUUID()}").toByteArray()), "f.pdf", "application/pdf"))
    }

    @Test
    @DisplayName("AC150: los .xml van 5 MB -> 202 en gelezen; 5 MB + 1 byte -> 413; diepte 65 -> extraction_failed met reden")
    fun limits() {
        val s = session()
        val ok = idOf(upload(s, EInvoiceFixtures.ublOfSize(5 * 1024 * 1024), "groot.xml", "application/xml"))
        val big = upload(s, EInvoiceFixtures.ublOfSize(5 * 1024 * 1024 + 1), "te-groot.xml", "application/xml")
        assertEquals(413, big.status); assertTrue(big.contentAsString.contains("E-factuur (XML) is groter dan 5 MB"), big.contentAsString)
        val deep = idOf(upload(s, EInvoiceFixtures.ubl(nested = 65, number = "AC150-${UUID.randomUUID()}").toByteArray(), "diep.xml", "application/xml"))
        job.tick()
        assertEquals("needs_review", invoice(ok)["status"])
        val d = invoice(deep)
        assertEquals("extraction_failed", d["status"]); assertEquals("E-factuur (XML) is te diep genest (maximaal 64 niveaus)", d["extraction_error"])
        assertEquals(0, stub.calls.size)
    }

    @Test
    @DisplayName("AC148: los UBL en pdf met ingesloten XML -> needs_review, regels exact, extraction_model 'einvoice-xml', AI-adapter 0 keer aangeroepen")
    fun noAi() {
        val s = session()
        val xmlId = idOf(upload(s, EInvoiceFixtures.ubl(number = "AC148-${UUID.randomUUID()}").toByteArray(), "factuur.xml", "application/xml"))
        val pdfId = idOf(upload(s, EInvoiceFixtures.pdfWith("factur-x.xml" to EInvoiceFixtures.ubl(number = "AC148p-${UUID.randomUUID()}").toByteArray()), "factuur.pdf", "application/pdf"))
        job.tick()
        assertEquals(0, stub.calls.size, "AI-adapter mag niet aangeroepen worden")
        for (id in listOf(xmlId, pdfId)) {
            val inv = invoice(id)
            assertEquals("needs_review", inv["status"]); assertEquals(EINVOICE_MODEL, inv["extraction_model"]); assertEquals("einvoice-xml", inv["extraction_model"])
            assertEquals(19100L, (inv["total_excl_cents"] as Number).toLong()); assertEquals("ok", inv["sum_check"])
            val lines = rows("SELECT raw_description, supplier_sku, quantity, unit_raw, unit_price_cents, line_total_cents, vat_rate, ai_confidence FROM invoice_line WHERE invoice_id = ? ORDER BY line_no", id)
            assertEquals(listOf("Handschoenen nitril M", "Filtek Supreme XTE A2", "Wattenrollen nr. 2", "Desinfectiedoekjes"), lines.map { it["raw_description"] })
            assertEquals(listOf(6950L, 9050L, 1230L, 1870L), lines.map { (it["line_total_cents"] as Number).toLong() })
            assertEquals(0, BigDecimal("10").compareTo(lines[0]["quantity"] as BigDecimal))
            assertEquals(listOf("9008123", "6033A2", "WR-2", null), lines.map { it["supplier_sku"] })
            assertTrue(lines.all { it["ai_confidence"] == null }, "geen AI-voorstel, dus geen AI-zekerheid")
        }
    }

    @Test
    @DisplayName("AC149: los .xml met XXE -> extraction_failed, geen netwerkaanroep; pdf met dezelfde XML ingesloten -> XML genegeerd, AI leest de pdf")
    fun xxe() {
        val hits = AtomicInteger()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/") { ex -> hits.incrementAndGet(); ex.sendResponseHeaders(200, 0); ex.responseBody.close() }
            start()
        }
        try {
            val s = session()
            val attack = EInvoiceFixtures.xxe("file:///etc/passwd", "http://127.0.0.1:${server.address.port}/x")
            val xmlId = idOf(upload(s, attack.toByteArray(), "factuur.xml", "application/xml"))
            job.tick()
            val x = invoice(xmlId)
            assertEquals("extraction_failed", x["status"]); assertTrue((x["extraction_error"] as String).startsWith("E-factuur (XML) kon niet worden gelezen"), x["extraction_error"].toString())
            assertEquals(0, stub.calls.size)
            assertEquals(1, rows("SELECT 1 FROM alert WHERE invoice_id = ? AND kind = 'extraction_failed'", xmlId).size)

            val pdfId = idOf(upload(s, EInvoiceFixtures.pdfWith("factur-x.xml" to (attack + "<!-- ${UUID.randomUUID()} -->").toByteArray()), "factuur.pdf", "application/pdf"))
            job.tick()
            assertEquals(1, stub.calls.size, "pdf met ongeldige ingesloten XML gaat naar de AI")
            assertEquals("application/pdf", stub.calls.single().mime)
            assertNull(rows("SELECT extraction_model FROM invoice WHERE id = ? AND extraction_model = 'einvoice-xml'", pdfId).firstOrNull())
            assertEquals(0, hits.get(), "parser deed een netwerkaanroep")
        } finally {
            server.stop(0)
        }
    }

    @Test
    @DisplayName("AC148 (X7, DV56): los .xml waarvan het bestand tijdelijk niet te lezen is -> opnieuw proberen (geen definitieve extraction_failed); daarna gelezen")
    fun storageRetry() {
        val s = session()
        val id = idOf(upload(s, EInvoiceFixtures.ubl(number = "X7-${UUID.randomUUID()}").toByteArray(), "factuur.xml", "application/xml"))
        val key = rows("SELECT file_key FROM invoice WHERE id = ?", id).single()["file_key"] as String
        val bytes = files.get(key)
        files.delete(key)
        job.tick()
        val failed = rows("SELECT status, next_attempt_at FROM invoice WHERE id = ?", id).single()
        assertNotEquals("extraction_failed", failed["status"]); assertNotNull(failed["next_attempt_at"])
        files.put(key, bytes, "application/xml")
        clock.advance(Duration.ofHours(1))
        job.tick()
        assertEquals("needs_review", invoice(id)["status"])
        assertEquals(0, stub.calls.size)
    }
}
