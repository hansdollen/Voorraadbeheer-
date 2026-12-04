// implements: [AC53, T20] — OpenAPI uit de backend == gecommitte frontend/openapi.json (bron van de gegenereerde client)
package nl.voorraad.api

import nl.voorraad.support.MutableClock
import nl.voorraad.support.Sessions
import nl.voorraad.support.SpringIT
import nl.voorraad.support.TestClockConfig
import nl.voorraad.support.Users
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import
import org.springframework.http.HttpMethod
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.test.web.servlet.MockMvc
import tools.jackson.databind.JsonNode
import tools.jackson.databind.SerializationFeature
import tools.jackson.databind.json.JsonMapper
import tools.jackson.databind.node.ObjectNode
import java.io.File

/** Snapshot-bestand dat de frontend-generator leest; bijwerken met -Dvoorraad.openapi.update=true. */
val OPENAPI_SNAPSHOT = File("../frontend/openapi.json")

@AutoConfigureMockMvc
@Import(TestClockConfig::class)
class OpenApiSnapshotTest : SpringIT() {
    @Autowired lateinit var mvc: MockMvc
    @Autowired lateinit var encoder: PasswordEncoder
    @Autowired lateinit var clock: MutableClock
    @Autowired lateinit var mappings: List<org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping>

    private val mapper = JsonMapper.builder().enable(SerializationFeature.INDENT_OUTPUT).enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS).build()

    /** Sorteert objecten recursief zodat de snapshot niet afhangt van de volgorde waarin Spring beans vindt. */
    private fun canonical(n: JsonNode): JsonNode = when {
        n.isObject -> mapper.createObjectNode().also { o ->
            n.properties().sortedBy { it.key }.forEach { (k, v) -> o.set(k, canonical(v)) }
            decimalAsString(o)
        }
        n.isArray -> mapper.createArrayNode().also { a -> n.forEach { a.add(canonical(it)) } }
        else -> n
    }

    /**
     * JacksonConfig schrijft BigDecimal als JSON-string (stack trap: precisie in JS); springdoc beschrijft hem als "number"
     * zonder format. Zonder deze correctie zou de gegenereerde client aantallen als number typen terwijl er "5.000" binnenkomt.
     * Long/Int hebben altijd format int64/int32 en blijven getallen.
     */
    private fun decimalAsString(o: ObjectNode) {
        val t = o.get("type") ?: return
        if (o.has("format")) return
        if (t.isString && t.asString() == "number") {
            o.put("type", "string"); o.put("format", "decimal")
        } else if (t.isArray && t.any { it.asString() == "number" }) {
            o.set("type", mapper.createArrayNode().apply { t.forEach { add(if (it.asString() == "number") "string" else it.asString()) } })
            o.put("format", "decimal")
        }
    }

    private fun generated(): String {
        val owner = Users.create(encoder, role = "R1")
        val body = Sessions.send(mvc, HttpMethod.GET, "/v3/api-docs", Sessions.of(owner, "R1", clock)).andReturn().response.contentAsString
        val tree = mapper.readTree(body) as ObjectNode
        tree.remove("servers") // bevat http://localhost:<poort>: niet stabiel
        return mapper.writeValueAsString(canonical(tree)) + "\n"
    }

    @Test
    @DisplayName("AC53: OpenAPI uit de backend wijkt niet af van frontend/openapi.json (anders client opnieuw genereren)")
    fun snapshotMatches() {
        val now = generated()
        if (System.getProperty("voorraad.openapi.update") == "true") OPENAPI_SNAPSHOT.writeText(now)
        assertTrue(OPENAPI_SNAPSHOT.exists(), "frontend/openapi.json ontbreekt; draai met -Dvoorraad.openapi.update=true")
        assertEquals(OPENAPI_SNAPSHOT.readText(), now, "API gewijzigd zonder nieuwe client: draai ./gradlew :backend:test -Dvoorraad.openapi.update=true en daarna npm run api:gen in frontend/")
    }

    @Test
    @DisplayName("AC53: BigDecimal-velden staan als string (decimal) in de OpenAPI, net als op de draad; geen kale number")
    fun decimalsAreStrings() {
        val text = generated()
        assertTrue(!Regex("\"type\"\\s*:\\s*(\"number\"|\\[[^]]*\"number\")").containsMatchIn(text), "kale number in OpenAPI")
        val qty = mapper.readTree(text).at("/components/schemas/InvoiceLineView/properties/quantity")
        assertEquals("string", qty.get("type").asString())
        assertEquals("decimal", qty.get("format").asString())
    }

    @Test
    @DisplayName("AC53: snapshot bevat elke gebouwde /api-route (client mist geen endpoint)")
    fun coversBuiltRoutes() {
        val paths = mapper.readTree(generated()).get("paths").propertyNames().toSet()
        val built = mappings.flatMap { it.handlerMethods.keys }.flatMap { it.patternValues }.filter { it.startsWith("/api/") }.toSet()
        assertTrue(built.size > 20, "te weinig routes gevonden: $built")
        val missing = built - paths
        assertEquals(emptySet<String>(), missing)
    }
}
