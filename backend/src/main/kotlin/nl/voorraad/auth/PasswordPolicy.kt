// implements: [AC12, T6] — min 12 tekens, max 128 (argon2-DoS), niet in gelekte lijst
package nl.voorraad.auth

import nl.voorraad.common.ApiException
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Component

@Component
class PasswordPolicy(private val breached: BreachedPasswords) {
    fun validate(password: String) {
        if (password.length < 12) throw ApiException(HttpStatus.BAD_REQUEST, "validatie", "Wachtwoord moet minstens 12 tekens hebben", "password")
        if (password.length > 128) throw ApiException(HttpStatus.BAD_REQUEST, "validatie", "Wachtwoord mag hoogstens 128 tekens hebben", "password")
        if (breached.isBreached(password)) {
            throw ApiException(HttpStatus.BAD_REQUEST, "validatie", "Dit wachtwoord komt voor in gelekte wachtwoordlijsten; kies een ander", "password")
        }
    }
}
