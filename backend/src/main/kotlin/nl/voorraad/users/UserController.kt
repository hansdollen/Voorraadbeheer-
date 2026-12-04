// implements: [A20, A21, AC19, AC20, E2, T9] — gebruikers beheren (R1), eigen profiel (R1/R2)
package nl.voorraad.users

import jakarta.validation.Valid
import jakarta.validation.constraints.Email
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Pattern
import jakarta.validation.constraints.Size
import nl.voorraad.audit.AuditAction
import nl.voorraad.audit.AuditService
import nl.voorraad.auth.InviteService
import nl.voorraad.auth.currentSessionUser
import nl.voorraad.common.ApiException
import nl.voorraad.common.NotFoundException
import nl.voorraad.domain.AppUser
import nl.voorraad.domain.AppUserRepository
import nl.voorraad.tenant.TenantContext
import nl.voorraad.tenant.TenantTx
import org.springframework.data.domain.Sort
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Service
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PatchMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import java.time.Instant
import java.util.UUID

/** Wat de API over een gebruiker teruggeeft: nooit hash of TOTP-secret. */
data class UserView(val id: UUID, val email: String, val name: String, val role: String, val status: String, val notifyEmail: Boolean, val lastLoginAt: Instant?)

fun AppUser.view() = UserView(id, email, name, role, status, notifyEmail, lastLoginAt)

data class InviteRequest(
    @field:NotBlank @field:Email @field:Size(max = 254) val email: String,
    @field:NotBlank @field:Size(max = 120) val name: String,
    @field:NotBlank @field:Pattern(regexp = "R1|R2") val role: String,
)

data class UserPatch(
    @field:Pattern(regexp = "R1|R2") val role: String? = null,
    @field:Pattern(regexp = "active|deactivated") val status: String? = null,
)

data class MePatch(
    @field:Size(min = 1, max = 120) @field:Pattern(regexp = ".*\\S.*") val name: String? = null,
    val notifyEmail: Boolean? = null,
)

private const val LAST_OWNER = "Er moet minstens één actieve praktijkhouder blijven"

private fun unprocessable(message: String, field: String) = ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "validatie", message, field)

@Service
class UserAdmin(
    private val users: AppUserRepository,
    private val audit: AuditService,
    private val jdbc: JdbcTemplate,
    private val invites: InviteService,
) {
    @TenantTx(readOnly = true)
    fun list(): List<UserView> = users.findAll(Sort.by("createdAt", "email")).map { it.view() }

    /** Geen eigen transactie: InviteService/TokenWriter regelt die (self-invocation-trap). */
    fun invite(byUser: UUID, req: InviteRequest): UserView = invites.invite(byUser, req.email, req.name, req.role).view()

    /**
     * AC19: de praktijkrij wordt eerst vergrendeld, zodat twee gelijktijdige rol-/statuswijzigingen
     * in dezelfde praktijk na elkaar lopen en de telling van actieve R1 klopt.
     */
    @TenantTx
    fun update(byUser: UUID, id: UUID, patch: UserPatch): UserView {
        jdbc.queryForObject("SELECT id FROM practice WHERE id = ? FOR UPDATE", UUID::class.java, TenantContext.current())
        val user = users.findById(id).orElseThrow { NotFoundException() }
        val newRole = patch.role ?: user.role
        val newStatus = patch.status ?: user.status
        if (newRole == user.role && newStatus == user.status) return user.view().also { nl.voorraad.audit.AuditGuard.unchanged() }
        if (newStatus == "active" && user.status != "active") {
            if (user.status == "invited") throw unprocessable("Uitnodiging is nog niet geaccepteerd", "status")
            if (user.passwordHash == null) throw unprocessable("Gebruiker heeft geen wachtwoord, nodig opnieuw uit", "status")
        }
        val removesOwner = user.role == "R1" && user.status == "active" && (newRole != "R1" || newStatus != "active")
        if (removesOwner) {
            val owners = jdbc.queryForObject("SELECT count(*) FROM app_user WHERE role = 'R1' AND status = 'active'", Long::class.java)!!
            if (owners <= 1) throw unprocessable(LAST_OWNER, if (patch.status != null) "status" else "role")
        }
        val (oldRole, oldStatus) = user.role to user.status
        val before = """{"role":"$oldRole","status":"$oldStatus"}"""
        val after = """{"role":"$newRole","status":"$newStatus"}"""
        user.role = newRole
        user.status = newStatus
        users.flush()
        // Eén audit-regel per soort wijziging (spec: user.role_change, user.deactivate; DV14: user.reactivate).
        if (newRole != oldRole) audit.record(byUser, AuditAction.USER_ROLE_CHANGE, "app_user", user.id, before, after)
        if (newStatus != oldStatus) {
            val action = if (newStatus == "deactivated") AuditAction.USER_DEACTIVATE else AuditAction.USER_REACTIVATE
            audit.record(byUser, action, "app_user", user.id, before, after)
        }
        return user.view()
    }

    @TenantTx(readOnly = true)
    fun me(userId: UUID): UserView = users.findById(userId).orElseThrow { NotFoundException() }.view()

    @TenantTx
    fun updateMe(userId: UUID, patch: MePatch): UserView {
        val user = users.findById(userId).orElseThrow { NotFoundException() }
        patch.name?.let { user.name = it.trim() }
        patch.notifyEmail?.let { user.notifyEmail = it }
        return user.view()
    }
}

@RestController
@RequestMapping("/api")
class UserController(private val admin: UserAdmin) {
    @GetMapping("/users")
    fun list(): List<UserView> = admin.list()

    @PostMapping("/users")
    fun invite(@Valid @RequestBody body: InviteRequest): ResponseEntity<UserView> =
        ResponseEntity.status(HttpStatus.CREATED).body(admin.invite(currentSessionUser().userId, body))

    @PatchMapping("/users/{id}")
    fun update(@PathVariable id: UUID, @Valid @RequestBody body: UserPatch): UserView = admin.update(currentSessionUser().userId, id, body)

    @GetMapping("/me")
    fun me(): UserView = admin.me(currentSessionUser().userId)

    @PatchMapping("/me")
    fun me(@Valid @RequestBody body: MePatch): UserView = admin.updateMe(currentSessionUser().userId, body)
}
