// implements: [TH7, AC26, T11] — bestandsopslag-port; S3-adapter (privé-bucket, signed URL 5 min, inline met geforceerd type) en in-memory voor tests
package nl.voorraad.storage

import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.stereotype.Component
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider
import software.amazon.awssdk.core.checksums.RequestChecksumCalculation
import software.amazon.awssdk.core.checksums.ResponseChecksumValidation
import software.amazon.awssdk.core.sync.RequestBody
import software.amazon.awssdk.http.SdkHttpMethod
import software.amazon.awssdk.http.SdkHttpRequest
import software.amazon.awssdk.http.auth.aws.signer.AwsV4FamilyHttpSigner
import software.amazon.awssdk.http.auth.aws.signer.AwsV4HttpSigner
import software.amazon.awssdk.http.auth.spi.signer.HttpSigner
import software.amazon.awssdk.identity.spi.AwsCredentialsIdentity
import software.amazon.awssdk.regions.Region
import software.amazon.awssdk.services.s3.S3Client
import java.net.URI
import java.net.URLEncoder
import java.time.Clock
import java.time.Duration
import java.util.concurrent.ConcurrentHashMap

interface FileStore {
    fun put(key: String, bytes: ByteArray, contentType: String)
    /** Gooit NoSuchElementException als het object niet (meer) bestaat (contract voor alle adapters; A30 meldt het als missingFiles). */
    fun get(key: String): ByteArray
    fun delete(key: String)

    /** Kort geldige lees-URL (5 min) voor precies één bestand; geen lijst-rechten (TH7). */
    fun signedUrl(key: String, contentType: String): URI
}

data class S3Properties(val endpoint: String, val region: String, val bucket: String, val accessKey: String, val secretKey: String)

val SIGNED_URL_TTL: Duration = Duration.ofMinutes(5)

private val KEY = Regex("^[0-9a-f-]{36}$")

/** TH4: alleen pdf en afbeeldingen inline met hun eigen type; al het andere (e-factuur-XML) als platte tekst en download, zodat SVG/XHTML nooit actief wordt. */
internal fun inline(contentType: String) = contentType in setOf("application/pdf", "image/jpeg", "image/png", "image/heic")
internal fun servedType(contentType: String) = if (inline(contentType)) contentType else "text/plain; charset=utf-8"

class S3FileStore(private val props: S3Properties, private val clock: Clock) : FileStore {
    private val client = client(props)
    private val signer = AwsV4HttpSigner.create()
    private val identity = AwsCredentialsIdentity.create(props.accessKey, props.secretKey)

    override fun put(key: String, bytes: ByteArray, contentType: String) {
        require(KEY.matches(key))
        client.putObject({ it.bucket(props.bucket).key(key).contentType(servedType(contentType)).contentDisposition(if (inline(contentType)) "inline" else "attachment") }, RequestBody.fromBytes(bytes))
    }

    override fun get(key: String): ByteArray = try {
        client.getObjectAsBytes { it.bucket(props.bucket).key(key) }.asByteArray()
    } catch (e: software.amazon.awssdk.services.s3.model.NoSuchKeyException) {
        throw NoSuchElementException("bestand ontbreekt: $key")
    }

    override fun delete(key: String) {
        client.deleteObject { it.bucket(props.bucket).key(key) }
    }

    override fun signedUrl(key: String, contentType: String): URI {
        require(KEY.matches(key))
        val request = SdkHttpRequest.builder().method(SdkHttpMethod.GET)
            .uri(URI.create("${props.endpoint.trimEnd('/')}/${props.bucket}/$key"))
            .appendRawQueryParameter("response-content-type", servedType(contentType))
            .appendRawQueryParameter("response-content-disposition", if (inline(contentType)) "inline" else "attachment")
            .build()
        val signed = signer.sign { r ->
            r.request(request).identity(identity)
                .putProperty(AwsV4FamilyHttpSigner.SERVICE_SIGNING_NAME, "s3")
                .putProperty(AwsV4HttpSigner.REGION_NAME, props.region)
                .putProperty(AwsV4FamilyHttpSigner.AUTH_LOCATION, AwsV4FamilyHttpSigner.AuthLocation.QUERY_STRING)
                .putProperty(AwsV4FamilyHttpSigner.EXPIRATION_DURATION, SIGNED_URL_TTL)
                .putProperty(AwsV4FamilyHttpSigner.PAYLOAD_SIGNING_ENABLED, false)
                .putProperty(HttpSigner.SIGNING_CLOCK, clock)
        }
        return signed.request().uri
    }

    companion object {
        private fun client(p: S3Properties): S3Client = S3Client.builder()
            .endpointOverride(URI.create(p.endpoint))
            .region(Region.of(p.region))
            .forcePathStyle(true)
            .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create(p.accessKey, p.secretKey)))
            .requestChecksumCalculation(RequestChecksumCalculation.WHEN_REQUIRED)
            .responseChecksumValidation(ResponseChecksumValidation.WHEN_REQUIRED)
            .build()

        /** Alleen voor tests: bucket aanmaken zodra de S3-server klaar is. */
        fun createBucketForTests(p: S3Properties) {
            val c = client(p)
            var last: Exception? = null
            repeat(30) {
                try {
                    c.createBucket { it.bucket(p.bucket) }
                    return
                } catch (e: Exception) {
                    last = e
                    Thread.sleep(1000)
                }
            }
            throw IllegalStateException("bucket niet aangemaakt", last)
        }
    }
}

/** Alleen tests en lokale ontwikkeling (voorraad.files=memory). */
@Component
@ConditionalOnProperty("voorraad.files", havingValue = "memory")
class InMemoryFileStore : FileStore {
    private val objects = ConcurrentHashMap<String, ByteArray>()

    override fun put(key: String, bytes: ByteArray, contentType: String) {
        require(KEY.matches(key))
        objects[key] = bytes.copyOf()
    }

    override fun get(key: String): ByteArray = objects[key]?.copyOf() ?: throw NoSuchElementException("bestand ontbreekt")

    override fun delete(key: String) {
        objects.remove(key)
    }

    override fun signedUrl(key: String, contentType: String): URI = URI.create("memory://$key?type=${URLEncoder.encode(contentType, Charsets.UTF_8)}")
}

@Configuration(proxyBeanMethods = false)
class FileStoreConfig {
    @Bean
    @ConditionalOnProperty("voorraad.files", havingValue = "s3", matchIfMissing = true)
    fun s3FileStore(
        @Value("\${voorraad.s3.endpoint}") endpoint: String,
        @Value("\${voorraad.s3.region}") region: String,
        @Value("\${voorraad.s3.bucket}") bucket: String,
        @Value("\${voorraad.s3.access-key}") accessKey: String,
        @Value("\${voorraad.s3.secret-key}") secretKey: String,
        clock: Clock,
    ): FileStore = S3FileStore(S3Properties(endpoint, region, bucket, accessKey, secretKey), clock)
}
