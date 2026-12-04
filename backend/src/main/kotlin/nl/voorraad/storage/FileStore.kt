// implements: [TH7, AC26, T11] — skelet (rood)
package nl.voorraad.storage

import org.springframework.stereotype.Component
import java.net.URI
import java.time.Clock

interface FileStore {
    fun put(key: String, bytes: ByteArray, contentType: String)
    fun get(key: String): ByteArray
    fun delete(key: String)
    fun signedUrl(key: String, contentType: String): URI
}

data class S3Properties(val endpoint: String, val region: String, val bucket: String, val accessKey: String, val secretKey: String)

class S3FileStore(@Suppress("unused") private val props: S3Properties, @Suppress("unused") private val clock: Clock) : FileStore {
    override fun put(key: String, bytes: ByteArray, contentType: String) = TODO("T11")
    override fun get(key: String): ByteArray = TODO("T11")
    override fun delete(key: String) = TODO("T11")
    override fun signedUrl(key: String, contentType: String): URI = TODO("T11")

    companion object {
        fun createBucketForTests(@Suppress("UNUSED_PARAMETER") props: S3Properties) {}
    }
}

@Component
class InMemoryFileStore : FileStore {
    override fun put(key: String, bytes: ByteArray, contentType: String) = TODO("T11")
    override fun get(key: String): ByteArray = TODO("T11")
    override fun delete(key: String) = TODO("T11")
    override fun signedUrl(key: String, contentType: String): URI = TODO("T11")
}
