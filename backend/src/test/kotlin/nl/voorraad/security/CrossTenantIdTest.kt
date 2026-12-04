// implements: [T4, AC4]
package nl.voorraad.security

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
import org.springframework.http.HttpMethod
import org.springframework.http.HttpMethod.GET
import org.springframework.http.HttpMethod.PATCH
import org.springframework.http.HttpMethod.POST
import org.springframework.http.HttpMethod.PUT
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import java.util.UUID

@AutoConfigureMockMvc
@Import(TestClockConfig::class)
class CrossTenantIdTest : SpringIT() {
    @Autowired lateinit var mvc: MockMvc
    @Autowired lateinit var encoder: PasswordEncoder
    @Autowired lateinit var clock: MutableClock

    private fun sql(q: String, vararg args: Any?) = Pg.owner().use { c ->
        c.prepareStatement(q).use { st -> args.forEachIndexed { i, a -> st.setObject(i + 1, a) }; st.executeUpdate() }
    }

    private fun statusOf(m: HttpMethod, path: String, s: org.springframework.mock.web.MockHttpSession, body: String? = null): Int =
        Sessions.send(mvc, m, path, s, body).andReturn().response.status

    @Test
    @DisplayName("AC4: elk endpoint met een id van een andere praktijk geeft 404 (nooit 403 of data), identiek aan een onbekend id")
    fun foreignIdsAre404() {
        val a = Users.create(encoder, role = "R1")
        val b = Users.create(encoder, role = "R1")
        val sa = Sessions.of(a, "R1", clock)
        val cat = UUID.randomUUID()
        sql("INSERT INTO category(id, practice_id, name) VALUES (?, ?, 'Handschoenen')", cat, b.practiceId)
        val product = UUID.randomUUID().also { sql("INSERT INTO product(id, practice_id, name, category_id, stock_unit) VALUES (?, ?, 'Nitril', ?, 'stuk')", it, b.practiceId, cat) }
        val supplier = UUID.randomUUID().also { sql("INSERT INTO supplier(id, practice_id, name) VALUES (?, ?, 'Henry Schein')", it, b.practiceId) }
        val article = UUID.randomUUID().also {
            sql("INSERT INTO supplier_article(id, practice_id, supplier_id, supplier_sku, normalized_description, order_unit, units_per_pack, product_id) VALUES (?, ?, ?, 'X1', 'nitril', 'doos', 1, ?)", it, b.practiceId, supplier, product)
        }
        val invoice = UUID.randomUUID().also {
            sql(
                "INSERT INTO invoice(id, practice_id, supplier_id, total_incl_cents, file_key, file_sha256, mime, status, uploaded_by, extraction_model, sum_check) VALUES (?, ?, ?, 100, ?, ?, 'application/pdf', 'needs_review', ?, 'x', 'ok')",
                it, b.practiceId, supplier, it.toString(), UUID.randomUUID().toString().replace("-", "").repeat(2), b.id,
            )
        }
        val alert = UUID.randomUUID().also { sql("INSERT INTO alert(id, practice_id, product_id, kind, status) VALUES (?, ?, ?, 'reorder_now', 'open')", it, b.practiceId, product) }
        val unknown = UUID.randomUUID()
        val calls = listOf(
            Triple(GET, "/api/invoices/%s", null),
            Triple(PUT, "/api/invoices/%s/lines", """{"version":1,"lines":[{"lineNo":1,"quantity":1}]}"""),
            Triple(POST, "/api/invoices/%s/book", "{}"),
            Triple(POST, "/api/invoices/%s/reject", """{"reason":"onleesbaar"}"""),
            Triple(POST, "/api/invoices/%s/reverse", """{"reason":"dubbel geboekt"}"""),
        ).map { Triple(it.first, it.second, it.third) to invoice } +
            listOf(
                Triple(GET, "/api/products/%s", null),
                Triple(PATCH, "/api/products/%s", """{"name":"gekaapt"}"""),
            ).map { it to product } +
            listOf(Triple(PATCH, "/api/suppliers/%s", """{"name":"gekaapt"}""")).map { it to supplier } +
            listOf(Triple(PATCH, "/api/supplier-articles/%s", """{"unitsPerPack":2}""")).map { it to article } +
            listOf(Triple(PATCH, "/api/users/%s", """{"status":"deactivated"}""")).map { it to b.id } +
            listOf(
                Triple(POST, "/api/alerts/%s/ack", "{}"),
                Triple(POST, "/api/alerts/%s/snooze", """{"until":"2026-12-10"}"""),
            ).map { it to alert }
        calls.forEach { (c, foreign) ->
            val (m, tpl, body) = c
            val real = statusOf(m, tpl.format(foreign), sa, body)
            val none = statusOf(m, tpl.format(unknown), sa, body)
            assertEquals(404, real, "$m $tpl met id van praktijk B")
            assertEquals(none, real, "$m $tpl: bestaand-vreemd en onbekend moeten identiek zijn")
        }
    }
}
