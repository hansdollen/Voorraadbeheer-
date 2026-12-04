// implements: [J1, AS25, W4, E12, TH6, TH13, N4, AC95-AC100, T31] — dagjob per praktijk: E11 herberekenen, meldingen heropenen, digest-mail
package nl.voorraad.job

import nl.voorraad.common.PracticeTime
import nl.voorraad.mail.Mail
import nl.voorraad.mail.MailPort
import nl.voorraad.stock.EstimateService
import nl.voorraad.tenant.TenantContext
import nl.voorraad.tenant.TenantTx
import org.slf4j.LoggerFactory
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.scheduling.annotation.EnableScheduling
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import org.springframework.stereotype.Service
import java.sql.Date
import java.sql.Timestamp
import java.time.Clock
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.util.UUID

data class J1Outcome(
    val ran: Boolean = false, val wokenFromSnooze: Int = 0, val overdue: Int = 0,
    val digestItems: Int = 0, val digestSent: Int = 0, val digestFailed: Int = 0,
)

/** J1 start om 06:30 lokale tijd; de digest gaat om notify_time, maar nooit vóórdat J1 die dag gedraaid heeft. */
val J1_START: LocalTime = LocalTime.of(6, 30)
const val OVERDUE_GRACE_DAYS = 3L

/** Praktijk-overzicht (id + tijdzone + meldtijd) komt uit een SECURITY DEFINER-functie; het werk zelf draait per praktijk onder RLS. */
@Component
class J1Job(private val jdbc: JdbcTemplate, private val service: J1Service) {
    private val log = LoggerFactory.getLogger(javaClass)

    /** [only]: beperk tot deze praktijken (tests). Eén mislukte praktijk stopt de rest niet. */
    fun tick(only: Collection<UUID>? = null): Map<UUID, J1Outcome> {
        val practices = jdbc.query("SELECT id, timezone, notify_time FROM j1_practices()") { rs, _ ->
            Triple(rs.getObject(1, UUID::class.java), ZoneId.of(rs.getString(2)), rs.getTime(3).toLocalTime())
        }.filter { only == null || it.first in only }
        val out = linkedMapOf<UUID, J1Outcome>()
        for ((id, zone, notify) in practices) {
            try {
                out[id] = TenantContext.runAs(id) { service.run(zone, notify) }
            } catch (e: Exception) {
                log.error("J1 voor praktijk {} mislukt ({})", id, e.javaClass.simpleName)
            }
        }
        return out
    }
}

@Service
class J1Service(private val jdbc: JdbcTemplate, private val estimate: EstimateService, private val mail: MailPort, private val clock: Clock) {
    private val log = LoggerFactory.getLogger(javaClass)

    @TenantTx
    fun run(zone: ZoneId, notifyTime: LocalTime): J1Outcome {
        val practiceId = TenantContext.current()
        val now = clock.instant()
        val local = now.atZone(zone)
        val today = local.toLocalDate()
        var out = J1Outcome()
        if (local.toLocalTime() >= J1_START && claim("j1_last_on", practiceId, today)) {
            estimate.recomputeAll()
            val woken = wakeSnoozed(practiceId, today)
            val overdue = reopenOverdue(practiceId, zone, today)
            out = out.copy(ran = true, wokenFromSnooze = woken, overdue = overdue)
        }
        val j1Done = jdbc.queryForObject("SELECT j1_last_on = ? FROM practice WHERE id = ?", Boolean::class.java, Date.valueOf(today), practiceId) == true
        if (j1Done && local.toLocalTime() >= notifyTime && claim("digest_last_on", practiceId, today)) {
            out = digest(practiceId, today, out)
        }
        return out
    }

    /** Eén keer per dag per praktijk, ook bij meerdere instances: alleen de UPDATE die de datum zet wint. */
    private fun claim(column: String, practiceId: UUID, today: LocalDate): Boolean =
        jdbc.update("UPDATE practice SET $column = ? WHERE id = ? AND ($column IS NULL OR $column < ?)", Date.valueOf(today), practiceId, Date.valueOf(today)) == 1

    /** E12: snoozed -> open zodra snoozed_until bereikt is. De voorwaarde is net herberekend: wat niet meer geldt, is al gesloten. */
    private fun wakeSnoozed(practiceId: UUID, today: LocalDate): Int =
        jdbc.update("UPDATE alert SET status = 'open', snoozed_until = NULL WHERE practice_id = ? AND status = 'snoozed' AND snoozed_until <= ?", practiceId, Date.valueOf(today))

    /** AS25: acknowledged + doorlooptijd van het product + 3 dagen en de status is nog reorder_now/out -> open, 'levering uitgebleven?'. */
    private fun reopenOverdue(practiceId: UUID, zone: ZoneId, today: LocalDate): Int {
        val acked = jdbc.query(
            "SELECT id, product_id, acknowledged_at FROM alert WHERE practice_id = ? AND status = 'acknowledged' AND product_id IS NOT NULL AND acknowledged_at IS NOT NULL",
            { rs, _ -> Triple(rs.getObject(1, UUID::class.java), rs.getObject(2, UUID::class.java), rs.getTimestamp(3).toInstant()) }, practiceId,
        )
        var n = 0
        for ((id, productId, at) in acked) {
            val due = at.atZone(zone).toLocalDate().plusDays(estimate.leadDays(productId).toLong() + OVERDUE_GRACE_DAYS)
            if (!due.isAfter(today)) {
                n += jdbc.update("UPDATE alert SET status = 'open', acknowledged_at = NULL, overdue = true WHERE id = ? AND practice_id = ?", id, practiceId)
            }
        }
        return n
    }

    private data class Item(val rank: Int, val sort: String, val line: String)

    private fun digest(practiceId: UUID, today: LocalDate, so: J1Outcome): J1Outcome {
        val items = jdbc.query(
            """SELECT a.kind, a.overdue, p.name, e.predicted_stockout_on, p.stock_unit, i.invoice_number, a.invoice_id
               FROM alert a LEFT JOIN product p ON p.id = a.product_id AND p.practice_id = a.practice_id
               LEFT JOIN consumption_estimate e ON e.product_id = a.product_id AND e.practice_id = a.practice_id
               LEFT JOIN invoice i ON i.id = a.invoice_id AND i.practice_id = a.practice_id
               WHERE a.practice_id = ? AND a.status = 'open'""",
            { rs, _ ->
                val kind = rs.getString(1); val overdue = rs.getBoolean(2); val name = rs.getString(3) ?: ""
                val stockout = rs.getDate(4)?.toLocalDate(); val invoice = rs.getString(6) ?: rs.getObject(7)?.toString()?.take(8) ?: "?"
                val tail = if (overdue) " — levering uitgebleven?" else ""
                when (kind) {
                    "out_of_stock" -> Item(0, name, "$name: op, bestel direct$tail")
                    "reorder_now" -> {
                        val days = stockout?.let { ChronoUnit.DAYS.between(today, it).coerceAtLeast(0) }
                        Item(1, name, "$name: " + (days?.let { "nog ~$it dagen, " } ?: "") + "bestel nu$tail")
                    }
                    "extraction_failed" -> Item(2, invoice, "Factuur $invoice: uitlezen mislukt — handmatig invoeren")
                    else -> Item(3, invoice, "Factuur $invoice: som klopt niet — controleer de factuur")
                }
            },
            practiceId,
        ).sortedWith(compareBy({ it.rank }, { it.sort.lowercase() }))
        if (items.isEmpty()) return so
        val recipients = jdbc.queryForList("SELECT email FROM app_user WHERE practice_id = ? AND status = 'active' AND notify_email ORDER BY email", String::class.java, practiceId).filterNotNull()
        val subject = "Voorraad: ${items.size} ${if (items.size == 1) "melding" else "meldingen"} om op te volgen"
        val body = "Open meldingen van vandaag:\n\n" + items.joinToString("\n") { "- ${it.line}" } + "\n"
        var sent = 0; var failed = 0
        for (to in recipients) {
            try { mail.send(Mail(to, subject, body)); sent++ } catch (e: Exception) { failed++; log.error("digest-mail mislukt ({})", e.javaClass.simpleName) }
        }
        return so.copy(digestItems = items.size, digestSent = sent, digestFailed = failed)
    }
}

@Component
@EnableScheduling
@ConditionalOnProperty("voorraad.jobs.enabled", havingValue = "true", matchIfMissing = true)
class J1Scheduler(private val job: J1Job) {
    @Scheduled(fixedDelayString = "\${voorraad.jobs.j1-interval:PT60S}", initialDelayString = "PT45S")
    fun run() {
        job.tick()
    }
}
