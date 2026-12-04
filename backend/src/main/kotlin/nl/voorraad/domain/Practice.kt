// implements: [E1, E2, E8]
package nl.voorraad.domain

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.Table
import jakarta.persistence.Version
import org.hibernate.annotations.JdbcTypeCode
import org.hibernate.type.SqlTypes
import java.time.Instant
import java.time.LocalTime
import java.util.UUID

@Entity
@Table(name = "practice")
class Practice(
    @Column(name = "name", nullable = false, length = 120) var name: String = "",
    @Column(name = "timezone", nullable = false) var timezone: String = "Europe/Amsterdam",
    @Column(name = "notify_time", nullable = false) var notifyTime: LocalTime = LocalTime.of(7, 0),
    @Column(name = "default_lead_time_days", nullable = false) var defaultLeadTimeDays: Int = 3,
    @Column(name = "default_safety_days", nullable = false) var defaultSafetyDays: Int = 7,
    @Column(name = "created_at", nullable = false, updatable = false) var createdAt: Instant = Instant.now(),
) : BaseEntity()

@Entity
@Table(name = "app_user")
class AppUser(
    @Column(name = "practice_id", nullable = false, updatable = false) var practiceId: UUID = UUID(0, 0),
    @Column(name = "email", nullable = false) var email: String = "",
    @Column(name = "name", nullable = false) var name: String = "",
    @Column(name = "role", nullable = false) var role: String = "R2",
    @Column(name = "status", nullable = false) var status: String = "invited",
    @Column(name = "notify_email", nullable = false) var notifyEmail: Boolean = true,
    @Column(name = "password_hash") var passwordHash: String? = null,
    @Column(name = "totp_secret_enc") @JdbcTypeCode(SqlTypes.VARBINARY) var totpSecretEnc: ByteArray? = null,
    @Column(name = "totp_enabled", nullable = false) var totpEnabled: Boolean = false,
    @Column(name = "last_login_at") var lastLoginAt: Instant? = null,
    @Column(name = "created_at", nullable = false, updatable = false) var createdAt: Instant = Instant.now(),
    @Version @Column(name = "version", nullable = false) var version: Int = 0,
) : BaseEntity()

@Entity
@Table(name = "category")
class Category(
    @Column(name = "practice_id", updatable = false) var practiceId: UUID? = null,
    @Column(name = "name", nullable = false) var name: String = "",
) : BaseEntity()
