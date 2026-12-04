// implements: [errors.status_map, AC8, AC9, T5] — één foutformaat: {status, code, message (nl), field?, correlationId}
package nl.voorraad.web

import nl.voorraad.common.ApiException
import nl.voorraad.common.RateLimitedException
import org.slf4j.LoggerFactory
import org.slf4j.MDC
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.dao.OptimisticLockingFailureException
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.http.converter.HttpMessageNotReadableException
import org.springframework.web.bind.MethodArgumentNotValidException
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.RestControllerAdvice
import tools.jackson.core.JacksonException
import tools.jackson.databind.exc.MismatchedInputException
import tools.jackson.databind.exc.UnrecognizedPropertyException
import java.sql.SQLException

data class ApiError(
    val status: Int,
    val code: String,
    val message: String,
    val field: String? = null,
    val correlationId: String? = null,
    @field:com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) val ref: String? = null,
)

@RestControllerAdvice
class ErrorHandler {
    private val log = LoggerFactory.getLogger(javaClass)

    private fun body(status: HttpStatus, code: String, message: String, field: String? = null) =
        ResponseEntity.status(status).body(ApiError(status.value(), code, message, field, MDC.get(CORRELATION_MDC)))

    @ExceptionHandler(ApiException::class)
    fun api(e: ApiException): ResponseEntity<ApiError> {
        val res = ResponseEntity.status(e.status).body(ApiError(e.status.value(), e.code, e.message, e.field, MDC.get(CORRELATION_MDC), (e as? nl.voorraad.common.ConflictException)?.ref))
        return if (e is RateLimitedException) {
            ResponseEntity.status(res.statusCode).header("Retry-After", e.retryAfterSeconds.toString()).body(res.body)
        } else {
            res
        }
    }

    @ExceptionHandler(HttpMessageNotReadableException::class)
    fun unreadable(e: HttpMessageNotReadableException): ResponseEntity<ApiError> {
        val cause = generateSequence(e.cause) { it.cause }.filterIsInstance<JacksonException>().firstOrNull()
        val field = cause?.path?.lastOrNull()?.propertyName
        val message = when (cause) {
            is UnrecognizedPropertyException -> "Onbekend veld"
            is MismatchedInputException -> if (cause.message?.contains("missing", ignoreCase = true) == true ||
                cause.message?.contains("null", ignoreCase = true) == true
            ) "Verplicht veld ontbreekt" else "Ongeldige waarde"
            else -> "Ongeldige invoer"
        }
        return body(HttpStatus.BAD_REQUEST, "validatie", message, field)
    }

    @ExceptionHandler(MethodArgumentNotValidException::class)
    fun invalid(e: MethodArgumentNotValidException): ResponseEntity<ApiError> {
        val fe = e.bindingResult.fieldErrors.firstOrNull()
        val message = when (fe?.code) {
            "NotBlank", "NotNull", "NotEmpty" -> "Verplicht veld ontbreekt"
            null -> "Ongeldige invoer"
            else -> "Ongeldige waarde"
        }
        return body(HttpStatus.BAD_REQUEST, "validatie", message, fe?.field)
    }

    /** Upload boven de multipart-limiet van de servlet (eigen grens van 20 MB zit in FileValidation). */
    @ExceptionHandler(org.springframework.web.multipart.MaxUploadSizeExceededException::class)
    fun tooLarge(@Suppress("UNUSED_PARAMETER") e: org.springframework.web.multipart.MaxUploadSizeExceededException) =
        body(HttpStatus.CONTENT_TOO_LARGE, "te_groot", "Bestand is groter dan 20 MB", "file")

    @ExceptionHandler(org.springframework.web.multipart.support.MissingServletRequestPartException::class, org.springframework.web.multipart.MultipartException::class)
    fun badMultipart(@Suppress("UNUSED_PARAMETER") e: Exception) = body(HttpStatus.BAD_REQUEST, "validatie", "Kies een bestand", "file")

    @ExceptionHandler(org.springframework.web.method.annotation.MethodArgumentTypeMismatchException::class)
    fun typeMismatch(e: org.springframework.web.method.annotation.MethodArgumentTypeMismatchException) =
        body(HttpStatus.BAD_REQUEST, "validatie", "Ongeldige waarde", e.name)

    /** Verplichte queryparameter ontbreekt (T23: GET /api/supplier-articles zonder productId): 400, niet de generieke 500. */
    @ExceptionHandler(org.springframework.web.bind.MissingServletRequestParameterException::class)
    fun missingParam(e: org.springframework.web.bind.MissingServletRequestParameterException) =
        body(HttpStatus.BAD_REQUEST, "validatie", "Verplicht veld ontbreekt", e.parameterName)

    @ExceptionHandler(org.springframework.web.HttpRequestMethodNotSupportedException::class)
    fun method(@Suppress("UNUSED_PARAMETER") e: org.springframework.web.HttpRequestMethodNotSupportedException) =
        body(HttpStatus.METHOD_NOT_ALLOWED, "methode", "Methode niet toegestaan")

    /** Onbekende route: 404, niet de generieke 500. */
    @ExceptionHandler(org.springframework.web.servlet.resource.NoResourceFoundException::class)
    fun noRoute(@Suppress("UNUSED_PARAMETER") e: org.springframework.web.servlet.resource.NoResourceFoundException) =
        body(HttpStatus.NOT_FOUND, "niet_gevonden", "Niet gevonden")

    @ExceptionHandler(OptimisticLockingFailureException::class)
    fun stale(@Suppress("UNUSED_PARAMETER") e: OptimisticLockingFailureException) =
        body(HttpStatus.CONFLICT, "versieconflict", "Iemand anders heeft dit gewijzigd — herladen")

    @ExceptionHandler(DataIntegrityViolationException::class)
    fun integrity(e: DataIntegrityViolationException): ResponseEntity<ApiError> {
        val state = generateSequence<Throwable>(e) { it.cause }.filterIsInstance<SQLException>().firstOrNull()?.sqlState
        return when (state) {
            "23505" -> body(HttpStatus.CONFLICT, "conflict", "Bestaat al")
            "23514", "23502", "23503" -> body(HttpStatus.UNPROCESSABLE_CONTENT, "bedrijfsregel", "Bedrijfsregel geschonden")
            else -> unexpected(e)
        }
    }

    @ExceptionHandler(Exception::class)
    fun unexpected(e: Exception): ResponseEntity<ApiError> {
        // Alleen klasse + plaats: exception-teksten kunnen invoer of SQL-waarden bevatten (observability.logs)
        val where = e.stackTrace.firstOrNull()?.let { "${it.className}.${it.methodName}:${it.lineNumber}" }
        log.error("onverwachte fout {} bij {}", e.javaClass.name, where)
        return body(HttpStatus.INTERNAL_SERVER_ERROR, "onverwacht", "Er ging iets mis. Noem deze code bij contact met support.")
    }
}
