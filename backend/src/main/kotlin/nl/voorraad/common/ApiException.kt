// implements: [errors.status_map, T5]
package nl.voorraad.common

import org.springframework.http.HttpStatus

/** Fout met vaste status, code en Nederlandse melding (errors.scenarios). */
open class ApiException(val status: HttpStatus, val code: String, override val message: String, val field: String? = null) :
    RuntimeException(message)

class NotFoundException : ApiException(HttpStatus.NOT_FOUND, "niet_gevonden", "Niet gevonden")

class RateLimitedException(
    val retryAfterSeconds: Long,
    message: String = "Te veel pogingen, probeer het over ${(retryAfterSeconds + 59) / 60} min opnieuw",
) : ApiException(HttpStatus.TOO_MANY_REQUESTS, "te_veel_verzoeken", message)

class UnauthorizedException(code: String = "niet_ingelogd", message: String = "Niet ingelogd") :
    ApiException(HttpStatus.UNAUTHORIZED, code, message)

/** 409 met verwijzing naar het bestaande object (X1, X3). */
class ConflictException(message: String, val ref: String) : ApiException(HttpStatus.CONFLICT, "duplicaat", message)
