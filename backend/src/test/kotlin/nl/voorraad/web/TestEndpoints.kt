// implements: [T5] — alleen in tests: endpoints die foutsoorten opwekken voor ErrorHandler- en logtests
package nl.voorraad.web

import jakarta.validation.Valid
import jakarta.validation.constraints.NotBlank
import nl.voorraad.common.NotFoundException
import org.slf4j.LoggerFactory
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RestController
import java.math.BigDecimal
import java.sql.SQLException

data class EchoBody(@field:NotBlank val name: String, val qty: BigDecimal)

@RestController
class TestEndpoints {
    private val log = LoggerFactory.getLogger(javaClass)

    @PostMapping("/test/echo")
    fun echo(@Valid @RequestBody body: EchoBody) = body

    @PostMapping("/test/unique")
    fun unique(): Nothing = throw DataIntegrityViolationException("dup", SQLException("duplicate key value", "23505"))

    @PostMapping("/test/check")
    fun check(): Nothing = throw DataIntegrityViolationException("chk", SQLException("violates check constraint", "23514"))

    @PostMapping("/test/missing")
    fun missing(): Nothing = throw NotFoundException()

    @PostMapping("/test/boom")
    fun boom(): Nothing {
        log.warn("LOG-CANARY-boom")
        throw IllegalStateException("interne details die niet naar buiten mogen")
    }
}
