// implements: [T3] — database.conventions: uuid v7 PK (tijd-geordend), gegenereerd door de app (PostgreSQL 17 heeft geen uuidv7())
package nl.voorraad.common

import java.security.SecureRandom
import java.util.UUID

object UuidV7 {
    private val random = SecureRandom()

    fun next(nowMillis: Long = System.currentTimeMillis()): UUID {
        val rand = ByteArray(10).also { random.nextBytes(it) }
        val msb = (nowMillis shl 16) or (0x7L shl 12) or ((rand[0].toLong() and 0x0F) shl 8) or (rand[1].toLong() and 0xFF)
        var lsb = 0L
        for (i in 2 until 10) lsb = (lsb shl 8) or (rand[i].toLong() and 0xFF)
        lsb = (lsb and 0x3FFFFFFFFFFFFFFFL) or Long.MIN_VALUE // variant 10
        return UUID(msb, lsb)
    }
}
