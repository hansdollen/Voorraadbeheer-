// implements: [A1, A2, A3, A4, A5, A6, A7, T11, T12, T15, T16, T17] — factuur-endpoints
package nl.voorraad.invoice

import nl.voorraad.auth.currentSessionUser
import org.springframework.format.annotation.DateTimeFormat
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.multipart.MultipartFile
import java.time.LocalDate
import java.util.UUID

@RestController
@RequestMapping("/api/invoices")
class InvoiceController(private val uploads: UploadService, private val query: InvoiceQueryService, private val review: ReviewService, private val booking: BookingService, private val reversal: ReversalService) {
    @GetMapping
    fun list(
        @RequestParam(defaultValue = "0") page: Int,
        @RequestParam(required = false) status: String?,
        @RequestParam(required = false) supplierId: UUID?,
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) from: LocalDate?,
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) to: LocalDate?,
    ): InvoicePage = query.list(page, status?.takeIf { it.isNotBlank() }, supplierId, from, to)

    @GetMapping("/{id}")
    fun detail(@PathVariable id: UUID): InvoiceDetail = query.detail(id)

    @PutMapping("/{id}/lines")
    fun updateLines(@PathVariable id: UUID, @RequestBody body: LinesUpdate): InvoiceDetail = review.updateLines(id, currentSessionUser().userId, body)

    @PostMapping("/{id}/book")
    fun book(@PathVariable id: UUID, @RequestBody(required = false) body: BookRequest?): InvoiceDetail =
        booking.book(id, currentSessionUser().userId, body ?: BookRequest())

    @PostMapping("/{id}/reject")
    fun reject(@PathVariable id: UUID, @RequestBody(required = false) body: ReasonRequest?): InvoiceDetail =
        reversal.reject(id, currentSessionUser().userId, body ?: ReasonRequest())

    @PostMapping("/{id}/reverse")
    fun reverse(@PathVariable id: UUID, @RequestBody(required = false) body: ReasonRequest?): InvoiceDetail =
        reversal.reverse(id, currentSessionUser().userId, body ?: ReasonRequest())

    @PostMapping(consumes = [MediaType.MULTIPART_FORM_DATA_VALUE])
    fun upload(@RequestParam("file") file: MultipartFile): ResponseEntity<UploadResult> =
        ResponseEntity.status(HttpStatus.ACCEPTED).body(uploads.upload(currentSessionUser().userId, file.bytes))
}
