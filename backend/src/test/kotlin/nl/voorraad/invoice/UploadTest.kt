// implements: [T11, AC21, AC22, AC23, AC24, A1, DR5, X1, TH4, TH15]
package nl.voorraad.invoice

import jakarta.servlet.http.Cookie
import nl.voorraad.mail.StubMail
import nl.voorraad.storage.InMemoryFileStore
import nl.voorraad.support.MutableClock
import nl.voorraad.support.Pg
import nl.voorraad.support.Sessions
import nl.voorraad.support.SpringIT
import nl.voorraad.support.TestClockConfig
import nl.voorraad.support.TestFiles
import nl.voorraad.support.Users
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import
import org.springframework.mock.web.MockHttpSession
import org.springframework.mock.web.MockMultipartFile
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.ResultActions
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.header
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import java.security.MessageDigest
import java.sql.Timestamp
import java.time.Duration
import java.time.Instant
import java.util.HexFormat
import java.util.UUID

@AutoConfigureMockMvc
@Import(TestClockConfig::class)
class UploadTest : SpringIT() {
    @Autowired lateinit var mvc: MockMvc
    @Autowired lateinit var encoder: PasswordEncoder
    @Autowired lateinit var clock: MutableClock
    @Autowired lateinit var files: InMemoryFileStore
    @Autowired lateinit var mail: StubMail

    @BeforeEach
    fun tick() {
        clock.advance(Duration.ofMinutes(1))
        mail.sent.clear()
    }

    private fun assistant(): Pair<Users.TestUser, MockHttpSession> {
        val owner = Users.create(encoder, role = "R1")
        val u = Users.create(encoder, role = "R2", practiceId = owner.practiceId)
        return u to Sessions.of(u, "R2", clock)
    }

    private fun upload(s: MockHttpSession, bytes: ByteArray, name: String = "factuur.pdf", type: String = "application/pdf"): ResultActions {
        val t = mvc.perform(get("/api/auth/csrf").session(s)).andReturn().response.getCookie("XSRF-TOKEN")!!.value
        return mvc.perform(multipart("/api/invoices").file(MockMultipartFile("file", name, type, bytes)).session(s).cookie(Cookie("XSRF-TOKEN", t)).header("X-XSRF-TOKEN", t))
    }

    private fun row(id: String): Map<String, Any?> = Pg.owner().use { c ->
        c.prepareStatement("SELECT practice_id, mime, status, file_key, file_sha256, uploaded_by, extraction_model FROM invoice WHERE id = ?::uuid").use {
            it.setString(1, id)
            it.executeQuery().use { rs -> rs.next(); (1..7).associate { i -> rs.metaData.getColumnName(i) to rs.getObject(i) } }
        }
    }

    private fun seed(practice: UUID, user: UUID, n: Int, at: Instant) = Pg.owner().use { c ->
        c.prepareStatement(
            "INSERT INTO invoice(id, practice_id, file_key, file_sha256, mime, status, uploaded_by, extraction_model, created_at) VALUES (?, ?, ?, ?, 'application/pdf', 'needs_review', ?, 'x', ?)",
        ).use { st ->
            repeat(n) {
                st.setObject(1, UUID.randomUUID()); st.setObject(2, practice); st.setString(3, UUID.randomUUID().toString())
                st.setString(4, HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(UUID.randomUUID().toString().toByteArray())))
                st.setObject(5, user); st.setTimestamp(6, Timestamp.from(at)); st.addBatch()
            }
            st.executeBatch()
        }
    }

    @Test
    @DisplayName("AC21: exact 20 MB -> 202 {id, status uploaded}; 20 MB + 1 byte -> 413")
    fun sizeBoundary() {
        val (u, s) = assistant()
        val id = upload(s, TestFiles.png(padTo = TestFiles.MB20), "scan.png", "image/png").andExpect(status().isAccepted)
            .andExpect(jsonPath("$.status").value("uploaded")).andReturn().response.contentAsString.let { Regex("\"id\":\"([0-9a-f-]{36})\"").find(it)!!.groupValues[1] }
        val r = row(id)
        assertEquals(u.practiceId, r["practice_id"]); assertEquals("uploaded", r["status"]); assertEquals(u.id, r["uploaded_by"]); assertEquals("claude-opus-5-5", r["extraction_model"])
        upload(s, TestFiles.png(padTo = TestFiles.MB20 + 1, salt = 1), "scan.png", "image/png").andExpect(status().isContentTooLarge)
            .andExpect(jsonPath("$.message").value("Bestand is groter dan 20 MB"))
    }

    @Test
    @DisplayName("AC21: .docx -> 415; PDF 10 pagina's -> 202, 11 -> 415 met reden")
    fun typeAndPages() {
        val (_, s) = assistant()
        upload(s, TestFiles.docx(), "factuur.docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document").andExpect(status().isUnsupportedMediaType)
            .andExpect(jsonPath("$.message").value("Bestandstype niet ondersteund: alleen PDF, JPEG, PNG of HEIC"))
        upload(s, TestFiles.pdf(10)).andExpect(status().isAccepted)
        upload(s, TestFiles.pdf(11)).andExpect(status().isUnsupportedMediaType).andExpect(jsonPath("$.message").value("PDF heeft 11 pagina's; maximaal 10"))
    }

    @Test
    @DisplayName("AC21: foto 40 MP -> 202; boven 40 MP (JPEG 40.000.005 px, PNG 40.000.001 px) -> 415 met reden; HEIC leest afmetingen")
    fun megapixels() {
        val (_, s) = assistant()
        upload(s, TestFiles.jpeg(8000, 5000), "foto.jpg", "image/jpeg").andExpect(status().isAccepted)
        upload(s, TestFiles.jpeg(3015, 13267), "foto.jpg", "image/jpeg").andExpect(status().isUnsupportedMediaType)
            .andExpect(jsonPath("$.message").value("Foto is te groot: maximaal 40 megapixel"))
        upload(s, TestFiles.png(40_000_001, 1), "foto.png", "image/png").andExpect(status().isUnsupportedMediaType)
        upload(s, TestFiles.png(40_000_000, 1, salt = 2), "foto.png", "image/png").andExpect(status().isAccepted)
        upload(s, TestFiles.heic(4032, 3024), "IMG_0001.HEIC", "image/heic").andExpect(status().isAccepted)
        upload(s, TestFiles.heic(8000, 5001), "IMG_0002.HEIC", "image/heic").andExpect(status().isUnsupportedMediaType)
    }

    @Test
    @DisplayName("AC22: PDF met JavaScript en polyglot PDF/HTML -> 415; .pdf-naam met PNG-bytes -> opgeslagen als image/png onder willekeurige sleutel")
    fun activeContent() {
        val (_, s) = assistant()
        upload(s, TestFiles.pdf(1, javascript = true)).andExpect(status().isUnsupportedMediaType)
            .andExpect(jsonPath("$.message").value("PDF bevat actieve inhoud (JavaScript) en wordt geweigerd"))
        upload(s, TestFiles.pdf(1, html = true, salt = "p")).andExpect(status().isUnsupportedMediaType)
            .andExpect(jsonPath("$.message").value("Bestand bevat HTML of script en wordt geweigerd"))
        val png = TestFiles.png(salt = 3)
        val id = upload(s, png, "factuur.pdf", "application/pdf").andExpect(status().isAccepted).andReturn().response.contentAsString
            .let { Regex("\"id\":\"([0-9a-f-]{36})\"").find(it)!!.groupValues[1] }
        val r = row(id)
        assertEquals("image/png", r["mime"])
        val key = r["file_key"] as String
        assertTrue(key.matches(Regex("[0-9a-f-]{36}")), "sleutel is een uuid, geen bestandsnaam: $key")
        assertFalse(key.contains("factuur"))
        assertArrayEquals(png, files.get(key))
        upload(s, ByteArray(0), "leeg.pdf").andExpect(status().isBadRequest)
    }

    @Test
    @DisplayName("AC23: zelfde bestand opnieuw -> 409 'Deze factuur is al geüpload op 3-11-2026' met verwijzing; na terugdraaien weer toegestaan (W7)")
    fun duplicate() {
        val (u, s) = assistant()
        val bytes = TestFiles.pdf(1, salt = UUID.randomUUID().toString())
        val id = upload(s, bytes).andExpect(status().isAccepted).andReturn().response.contentAsString.let { Regex("\"id\":\"([0-9a-f-]{36})\"").find(it)!!.groupValues[1] }
        Pg.owner().use { c -> c.prepareStatement("UPDATE invoice SET created_at = '2026-11-03T10:00:00Z' WHERE id = ?::uuid").use { it.setString(1, id); it.executeUpdate() } }
        upload(s, bytes).andExpect(status().isConflict).andExpect(jsonPath("$.message").value("Deze factuur is al geüpload op 3-11-2026"))
            .andExpect(jsonPath("$.ref").value("/api/invoices/$id"))
        // andere praktijk mag hetzelfde bestand wel
        val (_, other) = assistant()
        upload(other, bytes).andExpect(status().isAccepted)
        Pg.owner().use { c -> c.prepareStatement("UPDATE invoice SET status = 'reversed' WHERE id = ?::uuid").use { it.setString(1, id); it.executeUpdate() } }
        upload(s, bytes).andExpect(status().isAccepted)
        assertEquals(u.practiceId, row(id)["practice_id"])
    }

    @Test
    @DisplayName("AC24: 60 uploads in het laatste uur -> 61e 429 met Retry-After; uploads van >1 uur geleden tellen niet")
    fun hourlyLimit() {
        val (u, s) = assistant()
        seed(u.practiceId, u.id, 60, clock.instant().minus(Duration.ofMinutes(61)))
        upload(s, TestFiles.pdf(1, salt = "a")).andExpect(status().isAccepted)
        seed(u.practiceId, u.id, 59, clock.instant().minus(Duration.ofMinutes(30)))
        upload(s, TestFiles.pdf(1, salt = "b")).andExpect(status().isTooManyRequests).andExpect(header().string("Retry-After", "1800"))
    }

    @Test
    @DisplayName("AC24: 500e upload van de maand -> 202 + melding aan de praktijkhouder (soft cap); 499e en 501e geen melding")
    fun monthlySoftCap() {
        val (u, s) = assistant()
        val zone = java.time.ZoneId.of("Europe/Amsterdam")
        // gedeelde testklok kan door andere tests al in een volgende maand staan: maandbegin afleiden, niet vastzetten
        val monthStart = java.time.LocalDate.ofInstant(clock.instant(), zone).withDayOfMonth(1).atStartOfDay(zone).toInstant()
        if (Duration.between(monthStart, clock.instant()) < Duration.ofHours(2)) clock.advance(Duration.ofHours(2))
        seed(u.practiceId, u.id, 498, monthStart.plus(Duration.ofMinutes(30))) // telt in Amsterdam, nog niet in UTC
        seed(u.practiceId, u.id, 30, monthStart.minus(Duration.ofHours(2))) // november telt niet
        upload(s, TestFiles.pdf(1, salt = "499")).andExpect(status().isAccepted)
        assertTrue(mail.sent.isEmpty())
        upload(s, TestFiles.pdf(1, salt = "500")).andExpect(status().isAccepted)
        val owners = Pg.owner().use { c ->
            c.prepareStatement("SELECT email FROM app_user WHERE practice_id = ? AND role = 'R1' AND status = 'active'").use {
                it.setObject(1, u.practiceId); it.executeQuery().use { rs -> generateSequence { if (rs.next()) rs.getString(1) else null }.toSet() }
            }
        }
        assertEquals(owners, mail.sent.map { it.to }.toSet(), "melding naar elke actieve praktijkhouder, niet naar de uploader")
        assertTrue(mail.sent.all { it.body.contains("500") }, mail.sent.toString())
        val count = mail.sent.size
        upload(s, TestFiles.pdf(1, salt = "501")).andExpect(status().isAccepted)
        assertEquals(count, mail.sent.size)
    }
}
