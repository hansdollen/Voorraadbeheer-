// implements: [T6, AC12]
package nl.voorraad.auth

import nl.voorraad.common.ApiException
import nl.voorraad.support.SpringIT
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertDoesNotThrow
import org.junit.jupiter.api.assertThrows
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.security.crypto.password.PasswordEncoder

class PasswordPolicyTest : SpringIT() {
    @Autowired lateinit var policy: PasswordPolicy
    @Autowired lateinit var encoder: PasswordEncoder

    @Test
    @DisplayName("AC12: 11 tekens -> 400; 12 tekens niet gelekt -> ok")
    fun length() {
        assertThrows<ApiException> { policy.validate("Abcdefghij1") }.also { assertTrue(it.status.value() == 400) }
        assertDoesNotThrow { policy.validate("Abcdefghij12") }
    }

    @Test
    @DisplayName("AC12: 12 tekens maar in de gelekte lijst (stub) -> 400")
    fun breached() {
        val e = assertThrows<ApiException> { policy.validate(StubBreachedPasswords.KNOWN_BREACHED) }
        assertTrue(e.message.contains("gelekt"), e.message)
    }

    @Test
    @DisplayName("AC12: opgeslagen als argon2id met m=19456 KiB, t=2, p=1")
    fun argon2Params() {
        val hash = encoder.encode("Abcdefghij12")!!
        assertTrue(hash.startsWith("\$argon2id\$v=19\$m=19456,t=2,p=1\$"), hash)
        assertTrue(encoder.matches("Abcdefghij12", hash))
    }
}
