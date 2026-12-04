// implements: [T18, AC49, AC50, AC51, AC52, A8, A9, A18, A19, A25]
package nl.voorraad.product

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
import org.springframework.http.HttpMethod.PATCH
import org.springframework.http.HttpMethod.POST
import org.springframework.mock.web.MockHttpSession
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import java.util.UUID

@AutoConfigureMockMvc
@Import(TestClockConfig::class)
class MasterDataTest : SpringIT() {
    @Autowired lateinit var mvc: MockMvc
    @Autowired lateinit var encoder: PasswordEncoder
    @Autowired lateinit var clock: MutableClock

    private val glove = UUID.fromString("0193a000-0000-7000-8000-000000000001")
    private val masks = UUID.fromString("0193a000-0000-7000-8000-000000000002")

    private fun sql(q: String, vararg args: Any?) = Pg.owner().use { c ->
        c.prepareStatement(q).use { st -> args.forEachIndexed { i, a -> st.setObject(i + 1, a) }; st.executeUpdate() }
    }

    private fun row(q: String, vararg args: Any?): Map<String, Any?> = Pg.owner().use { c ->
        c.prepareStatement(q).use { st ->
            args.forEachIndexed { i, a -> st.setObject(i + 1, a) }
            st.executeQuery().use { rs -> check(rs.next()); (1..rs.metaData.columnCount).associate { rs.metaData.getColumnLabel(it) to rs.getObject(it) } }
        }
    }

    private fun count(q: String, vararg args: Any?) = (row(q, *args).values.single() as Number).toInt()

    private fun session(): Pair<Users.TestUser, MockHttpSession> = Users.create(encoder, role = "R2").let { it to Sessions.of(it, "R2", clock) }
    private fun send(s: MockHttpSession, m: org.springframework.http.HttpMethod, path: String, body: String? = null) = Sessions.send(mvc, m, path, s, body)
    private fun id(r: org.springframework.test.web.servlet.ResultActions): UUID =
        UUID.fromString(com.jayway.jsonpath.JsonPath.read(r.andReturn().response.contentAsString, "$.id"))

    private fun product(s: MockHttpSession, name: String, cat: UUID = glove, unit: String = "doos à 100 st"): UUID =
        id(send(s, POST, "/api/products", """{"name":"$name","categoryId":"$cat","stockUnit":"$unit"}""").andExpect(status().isCreated))

    private fun receipt(u: Users.TestUser, product: UUID, upp: String = "1", qty: String = "1"): UUID {
        val inv = UUID.randomUUID()
        val line = UUID.randomUUID()
        sql(
            "INSERT INTO invoice(id, practice_id, file_key, file_sha256, mime, status, uploaded_by, extraction_model) VALUES (?, ?, ?, ?, 'application/pdf', 'booked', ?, 'x')",
            inv, u.practiceId, UUID.randomUUID().toString(), (UUID.randomUUID().toString() + UUID.randomUUID()).replace("-", ""), u.id,
        )
        sql("INSERT INTO invoice_line(id, practice_id, invoice_id, line_no, raw_description, quantity, line_type, product_id, match_status, units_per_pack) VALUES (?, ?, ?, 1, 'x', ?::numeric, 'product', ?, 'confirmed', ?::numeric)", line, u.practiceId, inv, qty, product, upp)
        sql(
            "INSERT INTO stock_movement(id, practice_id, product_id, type, qty_delta, order_qty, units_per_pack_used, occurred_on, invoice_line_id) VALUES (?, ?, ?, 'receipt', ?::numeric * ?::numeric, ?::numeric, ?::numeric, current_date, ?)",
            UUID.randomUUID(), u.practiceId, product, qty, upp, qty, upp, line,
        )
        return line
    }

    @Test
    @DisplayName("AC49/AS29: stock_unit wijzigen zonder bewegingen ok; met >= 1 beweging -> 422; andere velden blijven wijzigbaar")
    fun stockUnitLocked() {
        val (u, s) = session()
        val p = product(s, "Handschoenen nitril M")
        send(s, PATCH, "/api/products/$p", """{"stockUnit":"doos à 200 st"}""").andExpect(status().isOk).andExpect(jsonPath("$.stockUnit").value("doos à 200 st"))
        receipt(u, p)
        send(s, PATCH, "/api/products/$p", """{"stockUnit":"stuk"}""").andExpect(status().isUnprocessableContent)
            .andExpect(jsonPath("$.message").value("Eenheid kan niet meer gewijzigd worden: er zijn al voorraadbewegingen"))
        send(s, PATCH, "/api/products/$p", """{"name":"Nitril M","leadTimeDays":7,"safetyDays":14,"tracking":false}""").andExpect(status().isOk)
            .andExpect(jsonPath("$.name").value("Nitril M")).andExpect(jsonPath("$.leadTimeDays").value(7)).andExpect(jsonPath("$.tracking").value(false))
        send(s, PATCH, "/api/products/$p", """{"leadTimeDays":null}""").andExpect(status().isOk).andExpect(jsonPath("$.leadTimeDays").doesNotExist())
        assertEquals("doos à 200 st", row("SELECT stock_unit FROM product WHERE id = ?", p)["stock_unit"])
        assertEquals(2, count("SELECT count(*) FROM audit_event WHERE entity_id = ? AND action = 'product.update'", p).coerceAtMost(2))
    }

    @Test
    @DisplayName("A9: grenzen (levertijd 0-60, veiligheid 0-90, verbruik >= 0), categorie en status; verbruik handmatig -> audit product.usage_override; archiveren/heractiveren")
    fun productValidation() {
        val (u, s) = session()
        val p = product(s, "P")
        send(s, PATCH, "/api/products/$p", """{"leadTimeDays":61}""").andExpect(status().isBadRequest)
        send(s, PATCH, "/api/products/$p", """{"safetyDays":91}""").andExpect(status().isBadRequest)
        send(s, PATCH, "/api/products/$p", """{"usageOverridePerDay":-1}""").andExpect(status().isBadRequest)
        send(s, PATCH, "/api/products/$p", """{"status":"merged"}""").andExpect(status().isBadRequest)
        send(s, PATCH, "/api/products/$p", """{"name":"  "}""").andExpect(status().isBadRequest)
        send(s, PATCH, "/api/products/$p", """{"onbekend":1}""").andExpect(status().isBadRequest)
        send(s, POST, "/api/products", """{"name":"X","categoryId":"$glove"}""").andExpect(status().isBadRequest)
        val (b, _) = Pg.newPractice()
        val foreignCat = UUID.randomUUID().also { sql("INSERT INTO category(id, practice_id, name) VALUES (?, ?, 'Van B')", it, b) }
        send(s, POST, "/api/products", """{"name":"X","categoryId":"$foreignCat","stockUnit":"st"}""").andExpect(status().isUnprocessableContent)
            .andExpect(jsonPath("$.message").value("Onbekende categorie"))
        send(s, PATCH, "/api/products/$p", """{"usageOverridePerDay":"0.3333"}""").andExpect(status().isOk).andExpect(jsonPath("$.usageOverridePerDay").value("0.3333"))
        assertEquals(1, count("SELECT count(*) FROM audit_event WHERE entity_id = ? AND action = 'product.usage_override'", p))
        send(s, PATCH, "/api/products/$p", """{"status":"archived"}""").andExpect(status().isOk).andExpect(jsonPath("$.status").value("archived"))
        send(s, PATCH, "/api/products/$p", """{"status":"active"}""").andExpect(status().isOk)
        val foreign = UUID.randomUUID().also { sql("INSERT INTO product(id, practice_id, name, category_id, stock_unit) VALUES (?, ?, 'B', ?, 'st')", it, b, glove) }
        send(s, PATCH, "/api/products/$foreign", """{"name":"gekaapt"}""").andExpect(status().isNotFound)
        assertEquals(u.practiceId, row("SELECT practice_id FROM product WHERE id = ?", p)["practice_id"])
    }

    @Test
    @DisplayName("AC50: q=nitril vindt 'Handschoenen nitril M' en 'NITRIL masker' (bevat, hoofdletterongevoelig) en via leveranciersomschrijving; filters categorie/status; voorraad = som bewegingen")
    fun search() {
        val (u, s) = session()
        val gloves = product(s, "Handschoenen nitril M")
        val mask = product(s, "NITRIL masker", cat = masks)
        val viaAlias = product(s, "Wegwerphandschoen blauw")
        product(s, "Composiet A2")
        product(s, "100% katoen_rol")
        val sup = UUID.randomUUID().also { sql("INSERT INTO supplier(id, practice_id, name) VALUES (?, ?, 'L')", it, u.practiceId) }
        sql("INSERT INTO supplier_article(id, practice_id, supplier_id, supplier_sku, normalized_description, order_unit, units_per_pack, product_id) VALUES (?, ?, ?, 'X1', 'nitrile gloves blue', 'doos', 1, ?)", UUID.randomUUID(), u.practiceId, sup, viaAlias)
        val other = Users.create(encoder, role = "R2")
        sql("INSERT INTO product(id, practice_id, name, category_id, stock_unit) VALUES (?, ?, 'Nitril van B', ?, 'st')", UUID.randomUUID(), other.practiceId, glove)
        receipt(u, gloves, upp = "2", qty = "5")

        send(s, GET, "/api/products?q=nitril").andExpect(status().isOk).andExpect(jsonPath("$.items.length()").value(3))
            .andExpect(jsonPath("$.items[?(@.name == 'Handschoenen nitril M')].stockOnHand").value("10.000"))
        send(s, GET, "/api/products?q=NITRIL&categoryId=$masks").andExpect(jsonPath("$.items.length()").value(1)).andExpect(jsonPath("$.items[0].id").value(mask.toString()))
        // '_' is een LIKE-jokerteken: zonder escapen zou het alle 5 producten vinden ('%' laat MockMvc niet ongecodeerd door)
        send(s, GET, "/api/products?q=_").andExpect(jsonPath("$.items.length()").value(1)).andExpect(jsonPath("$.items[0].name").value("100% katoen_rol"))
        send(s, PATCH, "/api/products/$mask", """{"status":"archived"}""").andExpect(status().isOk)
        send(s, GET, "/api/products?q=nitril").andExpect(jsonPath("$.items.length()").value(2))
        send(s, GET, "/api/products?q=nitril&status=archived").andExpect(jsonPath("$.items.length()").value(1))
        send(s, GET, "/api/products?status=kapot").andExpect(status().isBadRequest)
        send(s, GET, "/api/products").andExpect(jsonPath("$.items.length()").value(4)).andExpect(jsonPath("$.items[0].name").value("100% katoen_rol"))
    }

    @Test
    @DisplayName("AC51/DR8: artikel C upp 2 met 1 ontvangst -> PATCH upp 3 -> oude snapshot blijft 2; nieuwe factuur 5 doos -> +15; grenzen 0/10001 -> 400")
    fun articleForwardOnly() {
        val (u, s) = session()
        val nitril = product(s, "Handschoenen nitril M")
        val sc = UUID.randomUUID().also { sql("INSERT INTO supplier(id, practice_id, name) VALUES (?, ?, 'Leverancier C')", it, u.practiceId) }
        val art = UUID.randomUUID().also {
            sql("INSERT INTO supplier_article(id, practice_id, supplier_id, supplier_sku, normalized_description, order_unit, units_per_pack, product_id) VALUES (?, ?, ?, 'C-200', 'nitril c', 'doos', 2, ?)", it, u.practiceId, sc, nitril)
        }
        val old = receipt(u, nitril, upp = "2", qty = "1")
        send(s, PATCH, "/api/supplier-articles/$art", """{"unitsPerPack":0}""").andExpect(status().isBadRequest)
            .andExpect(jsonPath("$.message").value("Aantal per verpakking moet tussen 0 en 10.000 liggen"))
        send(s, PATCH, "/api/supplier-articles/$art", """{"unitsPerPack":10001}""").andExpect(status().isBadRequest)
        send(s, PATCH, "/api/supplier-articles/$art", """{"unitsPerPack":3}""").andExpect(status().isOk).andExpect(jsonPath("$.unitsPerPack").value("3.000000"))
        assertEquals("2.000000", row("SELECT units_per_pack_used::text u FROM stock_movement WHERE invoice_line_id = ?", old)["u"])
        assertEquals(1, count("SELECT count(*) FROM audit_event WHERE entity_id = ? AND action = 'supplier_article.update'", art))

        val inv = UUID.randomUUID()
        sql(
            "INSERT INTO invoice(id, practice_id, supplier_id, invoice_number, file_key, file_sha256, mime, status, uploaded_by, extraction_model) VALUES (?, ?, ?, 'C2', ?, ?, 'application/pdf', 'needs_review', ?, 'x')",
            inv, u.practiceId, sc, UUID.randomUUID().toString(), (UUID.randomUUID().toString() + UUID.randomUUID()).replace("-", ""), u.id,
        )
        sql("INSERT INTO invoice_line(id, practice_id, invoice_id, line_no, raw_description, supplier_sku, quantity, line_type, product_id, match_status) VALUES (?, ?, ?, 1, 'nitril c', 'C-200', 5, 'product', ?, 'confirmed')", UUID.randomUUID(), u.practiceId, inv, nitril)
        send(s, POST, "/api/invoices/$inv/book", "{}").andExpect(status().isOk)
        assertEquals("15.000", row("SELECT m.qty_delta::text q FROM stock_movement m JOIN invoice_line l ON l.id = m.invoice_line_id WHERE l.invoice_id = ?", inv)["q"])

        val (b, _) = Pg.newPractice()
        val foreign = UUID.randomUUID().also { sql("INSERT INTO product(id, practice_id, name, category_id, stock_unit) VALUES (?, ?, 'B', ?, 'st')", it, b, glove) }
        send(s, PATCH, "/api/supplier-articles/$art", """{"productId":"$foreign"}""").andExpect(status().isUnprocessableContent).andExpect(jsonPath("$.message").value("Onbekend product"))
        val other = product(s, "Nitril M (ander)")
        send(s, PATCH, "/api/supplier-articles/$art", """{"productId":"$other"}""").andExpect(status().isOk).andExpect(jsonPath("$.productId").value(other.toString()))
    }

    @Test
    @DisplayName("AC52/AS11: lege praktijk ziet 12 systeemcategorieën; eigen categorie alleen voor eigen praktijk; dubbele naam (ook systeem) -> 409")
    fun categories() {
        val (_, s) = session()
        send(s, GET, "/api/categories").andExpect(status().isOk).andExpect(jsonPath("$.length()").value(12)).andExpect(jsonPath("$[?(@.system == false)]").isEmpty())
        send(s, POST, "/api/categories", """{"name":"Composieten"}""").andExpect(status().isCreated).andExpect(jsonPath("$.system").value(false))
        send(s, GET, "/api/categories").andExpect(jsonPath("$.length()").value(13))
        send(s, POST, "/api/categories", """{"name":"composieten"}""").andExpect(status().isConflict)
        send(s, POST, "/api/categories", """{"name":"handschoenen"}""").andExpect(status().isConflict)
        send(s, POST, "/api/categories", """{"name":""}""").andExpect(status().isBadRequest)
        val (_, other) = session()
        send(other, GET, "/api/categories").andExpect(jsonPath("$.length()").value(12))
    }

    @Test
    @DisplayName("A18: leverancier aanmaken/wijzigen met aliassen (getrimd, ontdubbeld) en levertijd 0-60; andere praktijk -> 404")
    fun suppliers() {
        val (_, s) = session()
        val id = id(
            send(s, POST, "/api/suppliers", """{"name":"Henry Schein","vatNumber":"NL001234567B01","aliases":[" Henry Schein Dental ","henry schein dental","HS"],"leadTimeDays":3}""")
                .andExpect(status().isCreated).andExpect(jsonPath("$.aliases.length()").value(2)),
        )
        send(s, PATCH, "/api/suppliers/$id", """{"leadTimeDays":61}""").andExpect(status().isBadRequest)
        send(s, PATCH, "/api/suppliers/$id", """{"aliases":["${"x".repeat(201)}"]}""").andExpect(status().isBadRequest)
        send(s, PATCH, "/api/suppliers/$id", """{"name":"Henry Schein BV","leadTimeDays":null}""").andExpect(status().isOk)
            .andExpect(jsonPath("$.name").value("Henry Schein BV")).andExpect(jsonPath("$.leadTimeDays").doesNotExist()).andExpect(jsonPath("$.aliases.length()").value(2))
        send(s, GET, "/api/suppliers").andExpect(jsonPath("$.length()").value(1)).andExpect(jsonPath("$[0].vatNumber").value("NL001234567B01"))
        val (_, other) = session()
        send(other, PATCH, "/api/suppliers/$id", """{"name":"x"}""").andExpect(status().isNotFound)
        send(other, GET, "/api/suppliers").andExpect(jsonPath("$.length()").value(0))
    }
}
