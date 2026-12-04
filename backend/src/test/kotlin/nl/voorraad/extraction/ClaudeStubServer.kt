// implements: [T13, AC27] — speelt de WireMock-mappings uit stubs/claude-stub af (JDK-HttpServer, geen extra afhankelijkheid)
package nl.voorraad.extraction

import com.sun.net.httpserver.HttpServer
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.io.File
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList

class ClaudeStubServer : AutoCloseable {
    private val json = JsonMapper.builder().build()
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    private val script = CopyOnWriteArrayList<String>()
    val requests = CopyOnWriteArrayList<Pair<Map<String, List<String>>, JsonNode>>()

    val baseUrl: String get() = "http://127.0.0.1:${server.address.port}"

    /** Volgorde van antwoorden; de laatste blijft herhalen. */
    fun respond(vararg mappings: String) {
        script.clear(); script.addAll(mappings); requests.clear()
    }

    init {
        server.createContext("/v1/messages") { ex ->
            requests += ex.requestHeaders.mapKeys { it.key.lowercase() } to json.readTree(ex.requestBody.readAllBytes())
            val name = if (script.size > 1) script.removeAt(0) else script.first()
            val m = json.readTree(File("../stubs/claude-stub/mappings/$name.json"))["response"]
            m["headers"].properties().forEach { (k, v) -> ex.responseHeaders.add(k, v.asString()) }
            val body = json.writeValueAsBytes(m["jsonBody"])
            ex.sendResponseHeaders(m["status"].asInt(), body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        server.start()
    }

    override fun close() = server.stop(0)
}
