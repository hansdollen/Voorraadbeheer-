// implements: [A17, E1, AC10, T9] — praktijkinstellingen: lezen R1/R2, wijzigen R1
package nl.voorraad.practice

import jakarta.validation.Valid
import jakarta.validation.constraints.Max
import jakarta.validation.constraints.Min
import jakarta.validation.constraints.NotNull
import jakarta.validation.constraints.Pattern
import nl.voorraad.audit.AuditAction
import nl.voorraad.audit.AuditService
import nl.voorraad.auth.currentSessionUser
import nl.voorraad.common.NotFoundException
import nl.voorraad.domain.Practice
import nl.voorraad.domain.PracticeRepository
import nl.voorraad.tenant.TenantContext
import nl.voorraad.tenant.TenantTx
import org.springframework.stereotype.Service
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.UUID

private val HH_MM: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")

data class SettingsView(val notifyTime: String, val defaultLeadTimeDays: Int, val defaultSafetyDays: Int)

data class SettingsUpdate(
    @field:NotNull @field:Pattern(regexp = "^([01]\\d|2[0-3]):[0-5]\\d$") val notifyTime: String,
    @field:Min(0) @field:Max(60) val defaultLeadTimeDays: Int,
    @field:Min(0) @field:Max(90) val defaultSafetyDays: Int,
)

private fun Practice.settings() = SettingsView(notifyTime.format(HH_MM), defaultLeadTimeDays, defaultSafetyDays)

@Service
class SettingsService(private val practices: PracticeRepository, private val audit: AuditService) {
    @TenantTx(readOnly = true)
    fun get(): SettingsView = practices.findById(TenantContext.current()).orElseThrow { NotFoundException() }.settings()

    @TenantTx
    fun update(byUser: UUID, req: SettingsUpdate): SettingsView {
        val p = practices.findById(TenantContext.current()).orElseThrow { NotFoundException() }
        val before = p.settings()
        p.notifyTime = LocalTime.parse(req.notifyTime, HH_MM)
        p.defaultLeadTimeDays = req.defaultLeadTimeDays
        p.defaultSafetyDays = req.defaultSafetyDays
        practices.flush()
        val after = p.settings()
        audit.record(byUser, AuditAction.SETTINGS_UPDATE, "practice", p.id, json(before), json(after))
        return after
    }

    private fun json(s: SettingsView) = """{"notifyTime":"${s.notifyTime}","defaultLeadTimeDays":${s.defaultLeadTimeDays},"defaultSafetyDays":${s.defaultSafetyDays}}"""
}

@RestController
@RequestMapping("/api/settings")
class SettingsController(private val settings: SettingsService) {
    @GetMapping
    fun get(): SettingsView = settings.get()

    @PutMapping
    fun put(@Valid @RequestBody body: SettingsUpdate): SettingsView = settings.update(currentSessionUser().userId, body)
}
