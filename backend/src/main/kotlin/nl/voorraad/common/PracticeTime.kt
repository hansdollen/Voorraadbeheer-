// implements: [AS13, AS24, T5] — 'vandaag' en tijdstippen in de tijdzone van de praktijk; dagen = kalenderdagen
package nl.voorraad.common

import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.temporal.ChronoUnit

object PracticeTime {
    fun today(clock: Clock, zone: ZoneId): LocalDate = LocalDate.ofInstant(clock.instant(), zone)

    fun daysBetween(from: LocalDate, to: LocalDate): Long = ChronoUnit.DAYS.between(from, to)

    fun instantAt(date: LocalDate, time: LocalTime, zone: ZoneId): Instant = date.atTime(time).atZone(zone).toInstant()
}
