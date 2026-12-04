// implements: [T11, TH7, AC26] — S3-adapter tegen een echte S3-compatibele server (SeaweedFS met SigV4-sleutels)
package nl.voorraad.storage

import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.testcontainers.containers.GenericContainer
import org.testcontainers.containers.wait.strategy.Wait
import org.testcontainers.images.builder.Transferable
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class S3FileStoreTest {
    private val config = """{"identities":[{"name":"app","credentials":[{"accessKey":"test-access","secretKey":"test-secret-0123456789"}],"actions":["Admin","Read","Write","List","Tagging"]}]}"""
    private val s3 = GenericContainer("chrislusf/seaweedfs:3.97")
        .withCopyToContainer(Transferable.of(config), "/etc/s3.json")
        .withCommand("server", "-dir=/data", "-s3", "-s3.port=8333", "-s3.config=/etc/s3.json", "-ip.bind=0.0.0.0")
        .withExposedPorts(8333)
        .waitingFor(Wait.forListeningPorts(8333).withStartupTimeout(Duration.ofSeconds(90)))
    private lateinit var props: S3Properties
    private val http = HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY).build()

    @BeforeAll
    fun start() {
        s3.start()
        props = S3Properties(endpoint = "http://${s3.host}:${s3.getMappedPort(8333)}", region = "nl-ams", bucket = "facturen-test", accessKey = "test-access", secretKey = "test-secret-0123456789")
        S3FileStore.createBucketForTests(props)
    }

    @AfterAll
    fun stop() = s3.stop()

    private fun fetch(uri: URI): HttpResponse<ByteArray> = http.send(HttpRequest.newBuilder(uri).GET().build(), HttpResponse.BodyHandlers.ofByteArray())

    @Test
    @DisplayName("AC26: put/get/delete via S3; signed URL geeft het bestand met geforceerd content-type en inline")
    fun roundTrip() {
        val store = S3FileStore(props, Clock.systemUTC())
        val bytes = "%PDF-1.7 test".toByteArray()
        store.put("0b9a1d2e-0000-4000-8000-000000000001", bytes, "application/pdf")
        assertArrayEquals(bytes, store.get("0b9a1d2e-0000-4000-8000-000000000001"))
        val url = store.signedUrl("0b9a1d2e-0000-4000-8000-000000000001", "application/pdf")
        assertTrue(url.query.contains("X-Amz-Expires=300"), url.toString())
        val res = fetch(url)
        assertEquals(200, res.statusCode())
        assertArrayEquals(bytes, res.body())
        assertEquals("application/pdf", res.headers().firstValue("Content-Type").orElse(""))
        assertTrue(res.headers().firstValue("Content-Disposition").orElse("").startsWith("inline"))
        store.delete("0b9a1d2e-0000-4000-8000-000000000001")
        assertEquals(404, fetch(store.signedUrl("0b9a1d2e-0000-4000-8000-000000000001", "application/pdf")).statusCode())
    }

    @Test
    @DisplayName("AC26: signed URL is 5:00 min geldig; daarna 403 (klok van de ondertekening 5 min terug)")
    fun expiry() {
        val store = S3FileStore(props, Clock.systemUTC())
        store.put("0b9a1d2e-0000-4000-8000-000000000002", byteArrayOf(1, 2, 3), "image/png")
        val almost = S3FileStore(props, Clock.fixed(Instant.now().minusSeconds(290), ZoneOffset.UTC))
        assertEquals(200, fetch(almost.signedUrl("0b9a1d2e-0000-4000-8000-000000000002", "image/png")).statusCode())
        val expired = S3FileStore(props, Clock.fixed(Instant.now().minusSeconds(301), ZoneOffset.UTC))
        assertEquals(403, fetch(expired.signedUrl("0b9a1d2e-0000-4000-8000-000000000002", "image/png")).statusCode())
    }
}
