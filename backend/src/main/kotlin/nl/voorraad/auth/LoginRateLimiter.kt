// implements: [TH8, AC11, T6] — 5 mislukte pogingen per minuut per account+IP -> 15 minuten blokkade (in geheugen: 1 instance, DV8)
package nl.voorraad.auth

import org.springframework.stereotype.Component
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.ArrayDeque
import java.util.concurrent.ConcurrentHashMap

@Component
class LoginRateLimiter(private val clock: Clock) {
    private val window = Duration.ofMinutes(1)
    private val block = Duration.ofMinutes(15)
    private val maxFailures = 5
    private val failures = ConcurrentHashMap<String, ArrayDeque<Instant>>()
    private val blockedUntil = ConcurrentHashMap<String, Instant>()

    /** Resterende blokkadetijd, of null als inloggen mag. */
    fun retryAfter(key: String): Duration? {
        val until = blockedUntil[key] ?: return null
        val now = clock.instant()
        return if (now.isBefore(until)) Duration.between(now, until) else null.also { blockedUntil.remove(key) }
    }

    fun failed(key: String) {
        val now = clock.instant()
        val q = failures.computeIfAbsent(key) { ArrayDeque() }
        synchronized(q) {
            q.addLast(now)
            while (q.isNotEmpty() && !q.first().isAfter(now.minus(window))) q.removeFirst()
            if (q.size >= maxFailures) {
                blockedUntil[key] = now.plus(block)
                q.clear()
            }
        }
    }

    fun succeeded(key: String) {
        failures.remove(key)
        blockedUntil.remove(key)
    }

    fun clear() {
        failures.clear()
        blockedUntil.clear()
    }
}
