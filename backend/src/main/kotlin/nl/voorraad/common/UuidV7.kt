// implements: [T3] — database.conventions: uuid v7 PK (tijd-geordend), gegenereerd door de app (PostgreSQL 17 heeft geen uuidv7())
package nl.voorraad.common

import java.security.SecureRandom
import java.util.UUID

object UuidV7 {
    private val random = SecureRandom()

    private var lastMsb = 0L
    private var lastLsb = 0L

    /**
     * RFC 9562 methode 1: binnen dezelfde (of een teruggelopen) milliseconde wordt de vorige waarde met 1 verhoogd, zodat id's
     * uit deze JVM strikt oplopen. Nodig als tiebreak bij gelijke created_at (o.a. tellingen op dezelfde dag, DV55).
     */
    @Synchronized
    fun next(nowMillis: Long = System.currentTimeMillis()): UUID {
        val lastMillis = lastMsb ushr 16
        if (lastMsb != 0L && nowMillis <= lastMillis) {
            val counter = (lastLsb and 0x3FFFFFFFFFFFFFFFL) + 1
            if (counter <= 0x3FFFFFFFFFFFFFFFL) {
                lastLsb = (counter and 0x3FFFFFFFFFFFFFFFL) or Long.MIN_VALUE
            } else {
                // rand_b vol: rand_a ophogen (12 bits); daarna pas de tijd 1 ms vooruit
                val randA = (lastMsb and 0xFFFL) + 1
                lastMsb = if (randA <= 0xFFFL) (lastMsb and 0xFFFL.inv()) or randA else ((lastMillis + 1) shl 16) or (0x7L shl 12)
                lastLsb = Long.MIN_VALUE
            }
            return UUID(lastMsb, lastLsb)
        }
        val rand = ByteArray(10).also { random.nextBytes(it) }
        val msb = (nowMillis shl 16) or (0x7L shl 12) or ((rand[0].toLong() and 0x0F) shl 8) or (rand[1].toLong() and 0xFF)
        var lsb = 0L
        for (i in 2 until 10) lsb = (lsb shl 8) or (rand[i].toLong() and 0xFF)
        // bovenste bit van rand_b vrij laten: ruimte om binnen dezelfde ms op te hogen
        lsb = (lsb and 0x1FFFFFFFFFFFFFFFL) or Long.MIN_VALUE // variant 10
        lastMsb = msb
        lastLsb = lsb
        return UUID(msb, lsb)
    }
}
