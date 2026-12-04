// implements: [T14, AC30, AC31, AC32, J2, X7, TH6]
package nl.voorraad.extraction

import nl.voorraad.storage.FileStore
import nl.voorraad.support.MutableClock
import nl.voorraad.support.Pg
import nl.voorraad.support.SpringIT
import nl.voorraad.support.TestClockConfig
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.annotation.Import
import java.sql.Timestamp
import java.time.Duration
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors

@Import(TestClockConfig::class)
class ExtractionJobTest : SpringIT() {
    @Autowired lateinit var job: ExtractionJob
    @Autowired lateinit var stub: StubExtractor
    @Autowired lateinit var files: FileStore
    @Autowired lateinit var clock: MutableClock
    @Autowired lateinit var steps: ExtractionSteps

    private val glove = "0193a000-0000-7000-8000-000000000001"

    private fun sql(q: String, vararg args: Any?) = Pg.owner().use { c ->
        c.prepareStatement(q).use { st -> args.forEachIndexed { i, a -> st.setObject(i + 1, a) }; st.executeUpdate() }
    }

    private fun row(q: String, vararg args: Any?): Map<String, Any?> = Pg.owner().use { c ->
        c.prepareStatement(q).use { st ->
            args.forEachIndexed { i, a -> st.setObject(i + 1, a) }
            st.executeQuery().use { rs ->
                check(rs.next()) { "geen rij" }
                (1..rs.metaData.columnCount).associate { rs.metaData.getColumnLabel(it) to rs.getObject(it) }
            }
        }
    }

    private fun count(q: String, vararg args: Any?) = (row(q, *args).values.single() as Number).toInt()

    private fun invoice(practice: UUID, user: UUID, bytes: ByteArray = "%PDF-1.7 ${UUID.randomUUID()}".toByteArray()): UUID {
        val id = UUID.randomUUID()
        val key = UUID.randomUUID().toString()
        files.put(key, bytes, "application/pdf")
        sql(
            "INSERT INTO invoice(id, practice_id, file_key, file_sha256, mime, status, uploaded_by, extraction_model, next_attempt_at) " +
                "VALUES (?, ?, ?, ?, 'application/pdf', 'uploaded', ?, 'claude-opus-5-5', ?)",
            id, practice, key, (UUID.randomUUID().toString() + UUID.randomUUID().toString()).replace("-", ""), user, Timestamp.from(clock.instant()),
        )
        return id
    }

    private fun product(practice: UUID, name: String, createdMinutesAgo: Long = 0): UUID = UUID.randomUUID().also {
        sql(
            "INSERT INTO product(id, practice_id, name, category_id, stock_unit, created_at) VALUES (?, ?, ?, ?::uuid, 'doos', ?)",
            it, practice, name, glove, Timestamp.from(clock.instant().minus(Duration.ofMinutes(createdMinutesAgo))),
        )
    }

    private fun doc(supplier: String, totalExcl: Long?, productId: UUID? = null) =
        """{"supplier_name":"$supplier","supplier_vat":null,"invoice_number":"2026-118","invoice_date":"2026-11-03","is_credit_note":false,"currency":"EUR",""" +
            """"total_excl_cents":${totalExcl ?: "null"},"vat_cents":null,"total_incl_cents":null,"lines":[""" +
            """{"line_no":1,"description":"Handschoenen nitril M","supplier_sku":"9008123","quantity":10,"unit":"doos","unit_price_cents":695,"discount_cents":0,"line_total_cents":6950,"vat_rate":21,"line_type":"product","category_suggestion":null,"product_match":{"product_id":${productId?.let { "\"$it\"" } ?: "null"},"confidence":0.8}},""" +
            """{"line_no":2,"description":"Verzendkosten","supplier_sku":null,"quantity":1,"unit":null,"unit_price_cents":750,"discount_cents":0,"line_total_cents":750,"vat_rate":21,"line_type":"shipping","category_suggestion":null,"product_match":{"product_id":null,"confidence":0}}""" +
            """],"warnings":[]}"""

    @BeforeEach
    fun isolate() {
        // andere tests laten 'uploaded' facturen achter; die horen niet in deze wachtrij-tests
        sql("UPDATE invoice SET next_attempt_at = NULL WHERE status IN ('uploaded', 'extracting')")
        stub.calls.clear()
    }

    @Test
    @DisplayName("AC30: AI onbereikbaar -> pogingen direct en na 1, 5 en 15 min; daarna extraction_failed + melding; bestand blijft (X7)")
    fun retriesThenFailed() {
        val (practice, user) = Pg.newPractice()
        val bytes = "%PDF-1.7 blijft".toByteArray()
        val id = invoice(practice, user, bytes)
        stub.next = ExtractionResult.Failed("AI-dienst tijdelijk niet bereikbaar", true)

        job.tick()
        assertEquals(1, stub.calls.size)
        assertEquals("extracting", row("SELECT status FROM invoice WHERE id = ?", id)["status"])
        for ((wait, expectedCalls) in listOf(1L to 2, 5L to 3, 15L to 4)) {
            clock.advance(Duration.ofMinutes(wait).minusSeconds(1))
            job.tick()
            assertEquals(expectedCalls - 1, stub.calls.size, "te vroeg opnieuw geprobeerd (wacht $wait min)")
            clock.advance(Duration.ofSeconds(1))
            job.tick()
            assertEquals(expectedCalls, stub.calls.size, "poging na $wait min")
        }
        val r = row("SELECT status, extraction_attempts, extraction_error, next_attempt_at, file_key FROM invoice WHERE id = ?", id)
        assertEquals("extraction_failed", r["status"])
        assertEquals(4, r["extraction_attempts"])
        assertEquals("AI-dienst tijdelijk niet bereikbaar", r["extraction_error"])
        assertNull(r["next_attempt_at"])
        assertEquals(1, count("SELECT count(*) FROM alert WHERE invoice_id = ? AND kind = 'extraction_failed' AND status = 'open'", id))
        assertArrayEquals(bytes, files.get(r["file_key"] as String))
        clock.advance(Duration.ofHours(1)); job.tick()
        assertEquals(4, stub.calls.size, "na extraction_failed geen nieuwe poging")
    }

    @Test
    @DisplayName("AC30: niet-herhaalbare fout (bv. weigering) -> meteen extraction_failed + melding, geen tweede poging")
    fun nonRetryable() {
        val (practice, user) = Pg.newPractice()
        val id = invoice(practice, user)
        stub.next = ExtractionResult.Failed("Het model weigerde deze factuur te lezen", false)
        job.tick()
        clock.advance(Duration.ofMinutes(20)); job.tick()
        assertEquals(1, stub.calls.size)
        assertEquals("extraction_failed", row("SELECT status FROM invoice WHERE id = ?", id)["status"])
        assertEquals(1, count("SELECT count(*) FROM alert WHERE invoice_id = ? AND kind = 'extraction_failed'", id))
    }

    @Test
    @DisplayName("AC30: ongeldige modeluitvoer telt als mislukte poging (opnieuw na 1 min), niets opgeslagen")
    fun invalidOutput() {
        val (practice, user) = Pg.newPractice()
        val id = invoice(practice, user)
        stub.next = ExtractionResult.Ok("{niet: json", "claude-opus-5-5", PROMPT_VERSION)
        job.tick()
        val r = row("SELECT status, extraction_attempts, extraction_error FROM invoice WHERE id = ?", id)
        assertEquals("extracting", r["status"]); assertEquals(1, r["extraction_attempts"])
        assertEquals("Antwoord van het model was ongeldig", r["extraction_error"])
        assertEquals(0, count("SELECT count(*) FROM invoice_line WHERE invoice_id = ?", id))
    }

    @Test
    @DisplayName("AC31: 'Henry Schein Dental' als alias -> supplier_id gezet, needs_review, regels opgeslagen, sum_check ok; onbekende naam -> null")
    fun supplierAndLines() {
        val (practice, user) = Pg.newPractice()
        val (other, otherUser) = Pg.newPractice()
        val supplier = UUID.randomUUID()
        sql("INSERT INTO supplier(id, practice_id, name, aliases) VALUES (?, ?, 'Henry Schein', ARRAY['Henry Schein Dental'])", supplier, practice)
        sql("INSERT INTO supplier(id, practice_id, name, aliases) VALUES (?, ?, 'Dentsply', ARRAY['Onbekend BV'])", UUID.randomUUID(), other)
        val glovesProduct = product(practice, "Handschoenen nitril M")

        val id = invoice(practice, user)
        stub.next = ExtractionResult.Ok(doc("  henry   SCHEIN dental ", 7700, glovesProduct), "claude-opus-5-5", PROMPT_VERSION)
        job.tick()
        val r = row("SELECT status, supplier_id, invoice_number, invoice_date::text d, total_excl_cents, sum_check, prompt_version, extraction_model, extraction_error, next_attempt_at FROM invoice WHERE id = ?", id)
        assertEquals("needs_review", r["status"])
        assertEquals(supplier, r["supplier_id"])
        assertEquals("2026-118", r["invoice_number"]); assertEquals("2026-11-03", r["d"]); assertEquals(7700L, r["total_excl_cents"])
        assertEquals("ok", r["sum_check"]); assertEquals("v1", r["prompt_version"]); assertEquals("claude-opus-5-5", r["extraction_model"])
        assertNull(r["extraction_error"]); assertNull(r["next_attempt_at"])
        val l1 = row("SELECT raw_description, quantity, line_total_cents, product_id, match_status, ai_confidence, line_type FROM invoice_line WHERE invoice_id = ? AND line_no = 1", id)
        assertEquals("Handschoenen nitril M", l1["raw_description"]); assertEquals(0, (l1["quantity"] as java.math.BigDecimal).compareTo(java.math.BigDecimal.TEN))
        assertEquals(glovesProduct, l1["product_id"]); assertEquals("ai_suggested", l1["match_status"]); assertEquals("0.80", l1["ai_confidence"].toString())
        val l2 = row("SELECT product_id, match_status, line_type FROM invoice_line WHERE invoice_id = ? AND line_no = 2", id)
        assertNull(l2["product_id"]); assertNull(l2["match_status"]); assertEquals("shipping", l2["line_type"])
        assertEquals(0, count("SELECT count(*) FROM alert WHERE invoice_id = ?", id))

        val unknown = invoice(practice, user)
        stub.next = ExtractionResult.Ok(doc("Onbekend BV", 7700), "claude-opus-5-5", PROMPT_VERSION)
        job.tick()
        assertNull(row("SELECT supplier_id FROM invoice WHERE id = ?", unknown)["supplier_id"], "alias van praktijk B mag niet matchen (TH6)")
        assertEquals("needs_review", row("SELECT status FROM invoice WHERE id = ?", unknown)["status"])
        assertTrue(otherUser != user)
    }

    @Test
    @DisplayName("AC31/DR4: totaal wijkt af -> sum_check mismatch + melding sum_mismatch; totaal niet gelezen -> unknown zonder melding")
    fun sumMismatch() {
        val (practice, user) = Pg.newPractice()
        val mismatch = invoice(practice, user)
        stub.next = ExtractionResult.Ok(doc("X", 7800), "claude-opus-5-5", PROMPT_VERSION)
        job.tick()
        assertEquals("mismatch", row("SELECT sum_check FROM invoice WHERE id = ?", mismatch)["sum_check"])
        assertEquals(1, count("SELECT count(*) FROM alert WHERE invoice_id = ? AND kind = 'sum_mismatch' AND status = 'open'", mismatch))
        val unknown = invoice(practice, user)
        stub.next = ExtractionResult.Ok(doc("X", null), "claude-opus-5-5", PROMPT_VERSION)
        job.tick()
        assertEquals("unknown", row("SELECT sum_check FROM invoice WHERE id = ?", unknown)["sum_check"])
        assertEquals(0, count("SELECT count(*) FROM alert WHERE invoice_id = ?", unknown))
    }

    @Test
    @DisplayName("AC32/TH6: kandidatenlijst praktijk A = max 300 meest recente eigen producten, 0 van praktijk B; product_id van B -> geen match")
    fun candidates() {
        val (a, user) = Pg.newPractice()
        val (b, _) = Pg.newPractice()
        val oldest = product(a, "Oudste product", createdMinutesAgo = 10_000)
        repeat(300) { product(a, "Product $it", createdMinutesAgo = it.toLong()) }
        val foreign = product(b, "Geheim product praktijk B")
        val id = invoice(a, user)
        stub.next = ExtractionResult.Ok(doc("X", 7700, foreign), "claude-opus-5-5", PROMPT_VERSION)
        job.tick()
        val sent = stub.calls.single().candidates
        assertEquals(300, sent.size)
        assertTrue(sent.none { it.id == foreign || it.name.contains("praktijk B") })
        assertTrue(sent.none { it.id == oldest }, "oudste valt buiten de 300 meest recente")
        assertNull(row("SELECT product_id FROM invoice_line WHERE invoice_id = ? AND line_no = 1", id)["product_id"])
    }

    @Test
    @DisplayName("J2: twee gelijktijdige runs pakken dezelfde factuur maar één keer op")
    fun concurrentTicks() {
        val (practice, user) = Pg.newPractice()
        val id = invoice(practice, user)
        stub.next = ExtractionResult.Ok(doc("X", 7700), "claude-opus-5-5", PROMPT_VERSION)
        val start = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(2)
        val futures = (1..2).map { pool.submit { start.await(); job.tick() } }
        start.countDown(); futures.forEach { it.get() }; pool.shutdown()
        assertEquals(1, stub.calls.size)
        assertEquals(2, count("SELECT count(*) FROM invoice_line WHERE invoice_id = ?", id))
        assertNotNull(row("SELECT 1 x FROM invoice WHERE id = ? AND status = 'needs_review'", id))
    }

    @Test
    @DisplayName("J2: geclaimde factuur (run loopt of is gecrasht) wordt 10 min niet opnieuw gepakt; daarna wel, als nieuwe poging")
    fun leaseAfterCrash() {
        val (practice, user) = Pg.newPractice()
        val id = invoice(practice, user)
        stub.next = ExtractionResult.Ok(doc("X", 7700), "claude-opus-5-5", PROMPT_VERSION)
        assertNotNull(nl.voorraad.tenant.TenantContext.runAs(practice) { steps.claim(id) }) // 'crash' direct na claimen
        job.tick()
        assertEquals(0, stub.calls.size, "lopende claim niet dubbel oppakken")
        clock.advance(Duration.ofMinutes(10)); job.tick()
        assertEquals(1, stub.calls.size)
        val r = row("SELECT status, extraction_attempts FROM invoice WHERE id = ?", id)
        assertEquals("needs_review", r["status"]); assertEquals(2, r["extraction_attempts"])
    }

    @Test
    @DisplayName("J2: een verouderde run (claim verlopen, factuur intussen klaar) mag het resultaat niet overschrijven")
    fun staleClaimIgnored() {
        val (practice, user) = Pg.newPractice()
        val id = invoice(practice, user)
        val stale = nl.voorraad.tenant.TenantContext.runAs(practice) { steps.claim(id) }!!
        clock.advance(Duration.ofMinutes(10))
        stub.next = ExtractionResult.Ok(doc("X", 7700), "claude-opus-5-5", PROMPT_VERSION)
        job.tick()
        nl.voorraad.tenant.TenantContext.runAs(practice) { steps.fail(stale, "AI-dienst tijdelijk niet bereikbaar", false) }
        val r = row("SELECT status, extraction_error FROM invoice WHERE id = ?", id)
        assertEquals("needs_review", r["status"]); assertNull(r["extraction_error"])
        assertEquals(0, count("SELECT count(*) FROM alert WHERE invoice_id = ?", id))
    }
}
