// implements: [T33, A23, DR7, AS19, AC105, AC106, AC107, AC108]
package nl.voorraad.stock

import nl.voorraad.support.MutableClock
import nl.voorraad.support.Pg
import nl.voorraad.support.Sessions
import nl.voorraad.support.SpringIT
import nl.voorraad.support.TestClockConfig
import nl.voorraad.support.Users
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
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
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

@AutoConfigureMockMvc
@Import(TestClockConfig::class)
class OrderListTest : SpringIT() {
    @Autowired lateinit var mvc: MockMvc
    @Autowired lateinit var encoder: PasswordEncoder
    @Autowired lateinit var clock: MutableClock

    @AfterEach fun restoreClock() = clock.set(Instant.parse("2026-12-04T09:00:00Z"))

    private val glove = UUID.fromString("0193a000-0000-7000-8000-000000000001")
    private fun today(): LocalDate = LocalDate.ofInstant(clock.instant(), ZoneId.of("Europe/Amsterdam"))

    private fun sql(q: String, vararg args: Any?) = Pg.owner().use { c ->
        c.prepareStatement(q).use { st -> args.forEachIndexed { i, a -> st.setObject(i + 1, a) }; st.executeUpdate() }
    }

    private class Ctx(val practice: UUID, val user: UUID, val session: MockHttpSession)
    private fun ctx(role: String = "R2"): Ctx = Users.create(encoder, role = role).let { Ctx(it.practiceId, it.id, Sessions.of(it, role, clock)) }

    private fun supplier(c: Ctx, name: String): UUID = UUID.randomUUID().also { sql("INSERT INTO supplier(id, practice_id, name) VALUES (?, ?, ?)", it, c.practice, name) }

    /** Product met verbruik [usage]/dag (override), doorlooptijd 3 + marge 7 dagen: bestelpunt = usage x 10. */
    private fun product(c: Ctx, name: String, usage: String, priceCents: Long? = null, status: String = "active", tracking: Boolean = true): UUID = UUID.randomUUID().also {
        sql(
            "INSERT INTO product(id, practice_id, name, category_id, stock_unit, lead_time_days, safety_days, usage_override_per_day, last_unit_price_cents, status, tracking) VALUES (?, ?, ?, ?, 'doos', 3, 7, ?::numeric, ?, ?, ?)",
            it, c.practice, name, glove, usage, priceCents, status, tracking,
        )
    }

    private fun article(c: Ctx, supplier: UUID, product: UUID, sku: String, perPack: String, unit: String = "doos"): UUID = UUID.randomUUID().also {
        sql(
            "INSERT INTO supplier_article(id, practice_id, supplier_id, supplier_sku, normalized_description, order_unit, units_per_pack, product_id) VALUES (?, ?, ?, ?, ?, ?, ?::numeric, ?)",
            it, c.practice, supplier, sku, "omschrijving $sku", unit, perPack, product,
        )
    }

    private fun receipt(c: Ctx, product: UUID, supplier: UUID, sku: String, daysAgo: Long) {
        val inv = UUID.randomUUID(); val line = UUID.randomUUID()
        sql("INSERT INTO invoice(id, practice_id, supplier_id, file_key, file_sha256, mime, status, uploaded_by, extraction_model) VALUES (?, ?, ?, ?, ?, 'application/pdf', 'booked', ?, 'x')", inv, c.practice, supplier, UUID.randomUUID().toString(), (UUID.randomUUID().toString() + UUID.randomUUID()).replace("-", ""), c.user)
        sql("INSERT INTO invoice_line(id, practice_id, invoice_id, line_no, raw_description, supplier_sku, quantity, unit_price_cents, line_total_cents, line_type, product_id, match_status, units_per_pack) VALUES (?, ?, ?, 1, 'r', ?, 1, 100, 100, 'product', ?, 'confirmed', 1)", line, c.practice, inv, sku, product)
        sql(
            "INSERT INTO stock_movement(id, practice_id, product_id, type, qty_delta, order_qty, units_per_pack_used, occurred_on, invoice_line_id, user_id) VALUES (?, ?, ?, 'receipt', 1, 1, 1, ?, ?, ?)",
            UUID.randomUUID(), c.practice, product, Date.valueOf(today().minusDays(daysAgo)), line, c.user,
        )
    }

    private fun count(c: Ctx, product: UUID, qty: String) =
        Sessions.send(mvc, POST, "/api/stock-counts", c.session, """[{"productId":"$product","countedQty":$qty}]""").andExpect(status().isCreated)

    private fun orderList(c: Ctx, query: String = ""): ResultActions = Sessions.send(mvc, GET, "/api/order-list$query", c.session, null)

    @Test
    @DisplayName("AC105: A23 groepeert reorder_now/out per leverancier van de laatste ontvangst (onbekend onderaan) met DR7-voorstel, artikel (sku, verpakking, aantal verpakkingen), laatste prijs en subtotalen; ok/binnenkort/onbekend/gearchiveerd/niet-gevolgd ontbreken")
    fun groups() {
        val c = ctx()
        val henry = supplier(c, "Henry Schein"); val dental = supplier(c, "Dental Express")
        // verbruik 0,5/dag -> punt 5; verwacht 4 -> voorstel 5 + 7 - 4 = 8 stuks; artikel doos van 2 -> 4 dozen; prijs 250 per stuk -> 8 x 250 = 2000
        val a = product(c, "Alcohol", "0.5", priceCents = 250); article(c, henry, a, "ALC-1", "2"); receipt(c, a, henry, "ALC-1", 10); count(c, a, "4")
        // artikel doos van 3 -> ceil(8/3) = 3 dozen = 9 stuks; 9 x 100 = 900
        val b = product(c, "Beker", "0.5", priceCents = 100); article(c, henry, b, "BEK-1", "3", unit = "pak"); receipt(c, b, henry, "BEK-1", 10); count(c, b, "4")
        // uitgeraakt bij een andere leverancier, geen prijs
        val o = product(c, "Mondmasker", "1"); article(c, dental, o, "MM-1", "1"); receipt(c, o, dental, "MM-1", 10); count(c, o, "0")
        // geen ontvangst bekend -> onbekende leverancier, geen artikel, 8 stuks x 50
        val u = product(c, "Gaasje", "0.5", priceCents = 50); count(c, u, "4")
        // niet op de lijst: ok, binnenkort, onbekend, gearchiveerd, niet gevolgd
        count(c, product(c, "Genoeg", "0.5"), "500")
        count(c, product(c, "Binnenkort", "0.5"), "8")
        product(c, "Onbekend", "0.5").also { sql("UPDATE product SET usage_override_per_day = NULL WHERE id = ?", it) }
        val arch = product(c, "Archief", "0.5"); count(c, arch, "1"); sql("UPDATE product SET status = 'archived' WHERE id = ?", arch)
        val nt = product(c, "Niet gevolgd", "0.5"); count(c, nt, "1"); sql("UPDATE product SET tracking = false WHERE id = ?", nt)

        orderList(c).andExpect(status().isOk)
            .andExpect(jsonPath("$.groups.length()").value(3))
            .andExpect(jsonPath("$.groups[0].supplierName").value("Dental Express"))
            .andExpect(jsonPath("$.groups[1].supplierName").value("Henry Schein"))
            .andExpect(jsonPath("$.groups[2].supplierName").doesNotExist()).andExpect(jsonPath("$.groups[2].supplierId").doesNotExist())
            .andExpect(jsonPath("$.groups[0].items.length()").value(1)).andExpect(jsonPath("$.groups[0].items[0].name").value("Mondmasker")).andExpect(jsonPath("$.groups[0].items[0].status").value("out"))
            .andExpect(jsonPath("$.groups[0].items[0].suggestedUnits").value(24)) // punt 10 + 1 x 14 - 0
            .andExpect(jsonPath("$.groups[0].items[0].lineTotalCents").doesNotExist()).andExpect(jsonPath("$.groups[0].subtotalCents").doesNotExist())
            .andExpect(jsonPath("$.groups[1].items.length()").value(2))
            .andExpect(jsonPath("$.groups[1].items[0].name").value("Alcohol")).andExpect(jsonPath("$.groups[1].items[0].status").value("reorder_now"))
            .andExpect(jsonPath("$.groups[1].items[0].expectedQty").value("4.000")).andExpect(jsonPath("$.groups[1].items[0].suggestedUnits").value(8))
            .andExpect(jsonPath("$.groups[1].items[0].article.sku").value("ALC-1")).andExpect(jsonPath("$.groups[1].items[0].article.orderUnit").value("doos"))
            .andExpect(jsonPath("$.groups[1].items[0].article.packs").value(4)).andExpect(jsonPath("$.groups[1].items[0].lastUnitPriceCents").value(250)).andExpect(jsonPath("$.groups[1].items[0].lineTotalCents").value(2000))
            .andExpect(jsonPath("$.groups[1].items[1].name").value("Beker")).andExpect(jsonPath("$.groups[1].items[1].article.packs").value(3)).andExpect(jsonPath("$.groups[1].items[1].article.orderUnit").value("pak"))
            .andExpect(jsonPath("$.groups[1].items[1].lineTotalCents").value(900)).andExpect(jsonPath("$.groups[1].subtotalCents").value(2900))
            .andExpect(jsonPath("$.groups[2].items.length()").value(1)).andExpect(jsonPath("$.groups[2].items[0].name").value("Gaasje")).andExpect(jsonPath("$.groups[2].items[0].article").doesNotExist())
            .andExpect(jsonPath("$.groups[2].items[0].suggestedUnits").value(8)).andExpect(jsonPath("$.groups[2].items[0].lineTotalCents").value(400)).andExpect(jsonPath("$.groups[2].subtotalCents").value(400))
            .andExpect(jsonPath("$.totalCents").value(3300))
    }

    @Test
    @DisplayName("AC106 (DR7): voorstel = ceil(punt + verbruik x 14 - verwacht), minimaal 1; 0,1/dag punt 1,0 verwacht 0,95 -> 2; uitgeraakt telt verwacht 0; meldingstatus wordt meegegeven (open/bevestigd)")
    fun suggestions() {
        val c = ctx()
        val p = product(c, "Klein", "0.1"); count(c, p, "0.95")
        val q = product(c, "Uit", "0.5"); count(c, q, "0")
        val r = product(c, "Net op punt", "0.5"); count(c, r, "5") // punt 5, verwacht 5 -> 5 + 7 - 5 = 7
        orderList(c).andExpect(status().isOk)
            .andExpect(jsonPath("$.groups[0].items.length()").value(3))
            .andExpect(jsonPath("$.groups[0].items[0].name").value("Uit")).andExpect(jsonPath("$.groups[0].items[0].suggestedUnits").value(12)) // 5 + 7 - 0
            .andExpect(jsonPath("$.groups[0].items[1].name").value("Klein")).andExpect(jsonPath("$.groups[0].items[1].suggestedUnits").value(2))
            .andExpect(jsonPath("$.groups[0].items[2].name").value("Net op punt")).andExpect(jsonPath("$.groups[0].items[2].suggestedUnits").value(7))
            .andExpect(jsonPath("$.groups[0].items[0].alertStatus").value("open")).andExpect(jsonPath("$.groups[0].items[0].alertId").exists())
        val alert = Pg.owner().use { cn -> cn.prepareStatement("SELECT id FROM alert WHERE product_id = ?").use { st -> st.setObject(1, q); st.executeQuery().use { rs -> rs.next(); rs.getObject(1) as UUID } } }
        Sessions.send(mvc, POST, "/api/alerts/$alert/ack", c.session, "{}").andExpect(status().isOk)
        orderList(c).andExpect(jsonPath("$.groups[0].items[0].name").value("Uit")).andExpect(jsonPath("$.groups[0].items[0].alertStatus").value("acknowledged"))
    }

    @Test
    @DisplayName("AC107: A23 voor P1 en P2, niet zonder login, en alleen de eigen praktijk; lege lijst geeft lege groepen en totaal 0")
    fun access() {
        val a = ctx("R1"); val b = ctx("R2")
        val pa = product(a, "Alleen A", "0.5"); count(a, pa, "1")
        val pb = product(b, "Alleen B", "0.5"); count(b, pb, "1")
        orderList(a).andExpect(status().isOk).andExpect(jsonPath("$.groups[0].items[0].name").value("Alleen A")).andExpect(jsonPath("$.groups.length()").value(1))
        orderList(b).andExpect(status().isOk).andExpect(jsonPath("$.groups[0].items[0].name").value("Alleen B")).andExpect(jsonPath("$.groups.length()").value(1))
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/order-list")).andExpect(status().isUnauthorized)
        orderList(a, "?format=xml").andExpect(status().isBadRequest)
        orderList(a, "?format=json").andExpect(status().isOk)
        val empty = ctx(); orderList(empty).andExpect(status().isOk).andExpect(jsonPath("$.groups.length()").value(0)).andExpect(jsonPath("$.totalCents").value(0))
    }

    @Test
    @DisplayName("AC108: ?format=csv geeft een UTF-8 CSV (BOM, ; als scheiding, komma als decimaalteken) met een regel per product en bedragen in euro; velden die met = + - @ beginnen worden onschadelijk gemaakt (CSV-injectie)")
    fun csv() {
        val c = ctx()
        val henry = supplier(c, "Henry; Schein")
        fun item(name: String, sku: String, price: Long, unit: String = "doos", perPack: String = "2") = product(c, name, "0.5", priceCents = price).also {
            article(c, henry, it, sku, perPack, unit = unit); receipt(c, it, henry, sku, 10); count(c, it, "4")
        }
        item("-2+3", "-SKU", 100); item("=HYPERLINK(\"http://x\")", "+SKU-1", 250); item("@SUM(1)", "@SKU", 100); item("Beker \"groot\"", "BEK-1", 105, unit = "pak", perPack = "3")
        val res = orderList(c, "?format=csv").andExpect(status().isOk).andReturn().response
        assertTrue(res.contentType!!.startsWith("text/csv"), res.contentType)
        assertEquals("attachment; filename=\"bestellijst-${today()}.csv\"", res.getHeader("Content-Disposition"))
        val bytes = res.contentAsByteArray
        assertEquals(listOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()), bytes.take(3))
        val lines = String(bytes, Charsets.UTF_8).removePrefix("\uFEFF").trimEnd().lines()
        assertEquals("Leverancier;Product;SKU;Verwacht;Eenheid;Voorgesteld aantal (eenheden);Besteleenheid;Aantal verpakkingen;Laatste prijs per eenheid (EUR);Regeltotaal (EUR)", lines[0])
        assertEquals(5, lines.size)
        assertEquals("\"Henry; Schein\";'-2+3;'-SKU;4,000;doos;8;doos;4;1,00;8,00", lines[1])
        assertEquals("\"Henry; Schein\";\"'=HYPERLINK(\"\"http://x\"\")\";'+SKU-1;4,000;doos;8;doos;4;2,50;20,00", lines[2])
        assertEquals("\"Henry; Schein\";'@SUM(1);'@SKU;4,000;doos;8;doos;4;1,00;8,00", lines[3])
        assertEquals("\"Henry; Schein\";\"Beker \"\"groot\"\"\";BEK-1;4,000;doos;8;pak;3;1,05;9,45", lines[4])
        assertFalse(String(bytes, Charsets.UTF_8).contains("\r\n\r\n"))
    }

    @Test
    @DisplayName("AC105: leverancier = die van de laatste niet-teruggedraaide ontvangst; artikel met de sku van die ontvangst gaat voor; regeltotaal rondt half-up af op hele centen")
    fun lastReceipt() {
        val c = ctx()
        val dental = supplier(c, "Dental Express"); val henry = supplier(c, "Henry Schein")
        // oude ontvangst bij Dental; nieuwere bij Henry is teruggedraaid -> Dental
        val p = product(c, "Handschoen", "0.5", priceCents = 101)
        val keep = article(c, dental, p, "OLD", "2.5"); article(c, dental, p, "ZZ", "5"); article(c, henry, p, "NEW", "4")
        receipt(c, p, dental, "OLD", 20)
        receipt(c, p, henry, "NEW", 10)
        sql(
            "INSERT INTO stock_movement(id, practice_id, product_id, type, qty_delta, occurred_on, invoice_line_id, user_id, reason, units_per_pack_used) " +
                "SELECT ?, m.practice_id, m.product_id, 'reversal', -m.qty_delta, ?, m.invoice_line_id, m.user_id, 'terug', m.units_per_pack_used FROM stock_movement m JOIN invoice_line l ON l.id = m.invoice_line_id WHERE m.product_id = ? AND l.supplier_sku = 'NEW'",
            UUID.randomUUID(), Date.valueOf(today().minusDays(9)), p,
        )
        // twee niet-teruggedraaide ontvangsten bij verschillende leveranciers: de laatste wint
        val q = product(c, "Zijden", "0.5"); receipt(c, q, dental, "OLD-Q", 20); receipt(c, q, henry, "NEW-Q", 10); count(c, q, "4")
        count(c, p, "0") // uit: voorstel 5 + 7 - 0 = 12 stuks -> artikel OLD (2,5 per doos): 5 dozen = 12,5 stuks x 101 = 1262,5 -> 1263
        orderList(c).andExpect(status().isOk)
            .andExpect(jsonPath("$.groups.length()").value(2)).andExpect(jsonPath("$.groups[0].supplierName").value("Dental Express")).andExpect(jsonPath("$.groups[0].items.length()").value(1))
            .andExpect(jsonPath("$.groups[1].supplierName").value("Henry Schein")).andExpect(jsonPath("$.groups[1].items[0].name").value("Zijden"))
            .andExpect(jsonPath("$.groups[0].items[0].article.id").value(keep.toString())).andExpect(jsonPath("$.groups[0].items[0].article.sku").value("OLD"))
            .andExpect(jsonPath("$.groups[0].items[0].suggestedUnits").value(12)).andExpect(jsonPath("$.groups[0].items[0].article.packs").value(5))
            .andExpect(jsonPath("$.groups[0].items[0].lineTotalCents").value(1263)).andExpect(jsonPath("$.totalCents").value(1263))
    }
}
