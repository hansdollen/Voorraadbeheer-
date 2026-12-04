// implements: [A1, T11] — factuur-endpoints (A2-A7 volgen in T12-T17)
package nl.voorraad.invoice

import nl.voorraad.auth.currentSessionUser
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.multipart.MultipartFile

@RestController
@RequestMapping("/api/invoices")
class InvoiceController(private val uploads: UploadService) {
    @PostMapping(consumes = [MediaType.MULTIPART_FORM_DATA_VALUE])
    fun upload(@RequestParam("file") file: MultipartFile): ResponseEntity<UploadResult> =
        ResponseEntity.status(HttpStatus.ACCEPTED).body(uploads.upload(currentSessionUser().userId, file.bytes))
}
