// implements: [errors.status_map, T5]
package nl.voorraad.common

import org.springframework.http.HttpStatus

/** Fout met vaste status, code en Nederlandse melding (errors.scenarios). */
open class ApiException(val status: HttpStatus, val code: String, override val message: String, val field: String? = null) :
    RuntimeException(message)

class NotFoundException : ApiException(HttpStatus.NOT_FOUND, "niet_gevonden", "Niet gevonden")
