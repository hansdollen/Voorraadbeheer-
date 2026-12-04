// implements: [AC12, T6] — port + HIBP-adapter (k-anonimiteit, alleen 5 hex-tekens van SHA-1 naar buiten) + stub
package nl.voorraad.auth

import org.slf4j.LoggerFactory
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.stereotype.Component
import org.springframework.web.client.RestClient
import java.security.MessageDigest

fun interface BreachedPasswords {
    fun isBreached(password: String): Boolean
}

/** [range] geeft de body van GET https://api.pwnedpasswords.com/range/{prefix} terug. */
class HibpBreachedPasswords(private val range: (String) -> String) : BreachedPasswords {
    override fun isBreached(password: String): Boolean {
        val sha1 = MessageDigest.getInstance("SHA-1").digest(password.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02X".format(it) }
        val prefix = sha1.substring(0, 5)
        val suffix = sha1.substring(5)
        return range(prefix).lineSequence().any { it.substringBefore(':').trim().equals(suffix, ignoreCase = true) }
    }
}

@Component
@ConditionalOnProperty(name = ["voorraad.breached-passwords"], havingValue = "hibp", matchIfMissing = true)
class HibpClient : BreachedPasswords {
    private val log = LoggerFactory.getLogger(javaClass)
    private val client = RestClient.builder().baseUrl("https://api.pwnedpasswords.com").build()
    private val delegate = HibpBreachedPasswords { prefix ->
        client.get().uri("/range/{p}", prefix).header("Add-Padding", "true").retrieve().body(String::class.java).orEmpty()
    }

    // DV9 (voorstel, groep beveiliging): bij storing van de dienst niet blokkeren, wel loggen.
    override fun isBreached(password: String): Boolean = try {
        delegate.isBreached(password)
    } catch (e: Exception) {
        log.warn("gelekte-wachtwoordcheck niet bereikbaar: {}", e.javaClass.simpleName)
        false
    }
}

@Component
@ConditionalOnProperty(name = ["voorraad.breached-passwords"], havingValue = "stub")
class StubBreachedPasswords : BreachedPasswords {
    companion object {
        const val KNOWN_BREACHED = "Welkom123456"
    }

    override fun isBreached(password: String): Boolean = password == KNOWN_BREACHED
}
