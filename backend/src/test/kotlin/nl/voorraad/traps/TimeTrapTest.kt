// implements: [T5, AS13, AS24] — stack-trap tijd: Europe/Amsterdam, DST, kalenderdagen, geïnjecteerde klok
package nl.voorraad.traps

import nl.voorraad.common.PracticeTime
import nl.voorraad.support.SpringIT
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset

class TimeTrapTest : SpringIT() {
    @Autowired lateinit var clock: Clock

    private val ams = ZoneId.of("Europe/Amsterdam")
    private fun at(iso: String) = Clock.fixed(Instant.parse(iso), ZoneOffset.UTC)

    @Test
    @DisplayName("trap: Clock is een injecteerbare bean (tests zetten hem vast; nooit Instant.now() in domeincode)")
    fun clockBean() {
        assertEquals(ZoneOffset.UTC, clock.zone)
    }

    @Test
    @DisplayName("trap: 'vandaag' van de praktijk: 23:30 UTC op 28 mrt = 29 mrt in Amsterdam (wintertijd)")
    fun todayAcrossMidnight() {
        assertEquals(LocalDate.of(2026, 3, 29), PracticeTime.today(at("2026-03-28T23:30:00Z"), ams))
        assertEquals(LocalDate.of(2026, 3, 28), PracticeTime.today(at("2026-03-28T22:59:59Z"), ams))
    }

    @Test
    @DisplayName("trap: zomertijd 25 okt: 22:30 UTC = 23:30 lokaal (zelfde dag), 23:00 UTC = 0:00 volgende dag")
    fun todayAfterDst() {
        assertEquals(LocalDate.of(2026, 10, 25), PracticeTime.today(at("2026-10-25T22:30:00Z"), ams))
        assertEquals(LocalDate.of(2026, 10, 26), PracticeTime.today(at("2026-10-25T23:00:00Z"), ams))
    }

    @Test
    @DisplayName("AS24: dagen tellen in kalenderdagen, ook over de DST-wissel (28 mrt -> 30 mrt = 2)")
    fun calendarDays() {
        assertEquals(2, PracticeTime.daysBetween(LocalDate.of(2026, 3, 28), LocalDate.of(2026, 3, 30)))
        assertEquals(61, PracticeTime.daysBetween(LocalDate.of(2026, 1, 1), LocalDate.of(2026, 3, 3)))
    }

    @Test
    @DisplayName("AS13: 07:00 Amsterdam is 06:00 UTC in de winter en 05:00 UTC in de zomer")
    fun notifyInstant() {
        assertEquals(Instant.parse("2026-01-15T06:00:00Z"), PracticeTime.instantAt(LocalDate.of(2026, 1, 15), java.time.LocalTime.of(7, 0), ams))
        assertEquals(Instant.parse("2026-07-15T05:00:00Z"), PracticeTime.instantAt(LocalDate.of(2026, 7, 15), java.time.LocalTime.of(7, 0), ams))
    }
}
