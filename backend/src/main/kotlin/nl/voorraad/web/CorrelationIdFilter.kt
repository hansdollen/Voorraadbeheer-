// implements: [observability.logs, AC9, T5] — correlation-id per request in MDC en response-header
package nl.voorraad.web

import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.slf4j.MDC
import org.springframework.core.Ordered
import org.springframework.core.annotation.Order
import org.springframework.stereotype.Component
import org.springframework.web.filter.OncePerRequestFilter
import java.util.UUID

const val CORRELATION_HEADER = "X-Correlation-Id"
const val CORRELATION_MDC = "correlation_id"
private val UUID_RE = Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")

@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
class CorrelationIdFilter : OncePerRequestFilter() {
    override fun doFilterInternal(req: HttpServletRequest, res: HttpServletResponse, chain: FilterChain) {
        // alleen een geldige UUID overnemen: geen vrije tekst van buiten in de logs
        val id = req.getHeader(CORRELATION_HEADER)?.takeIf { UUID_RE.matches(it) }?.lowercase() ?: UUID.randomUUID().toString()
        MDC.put(CORRELATION_MDC, id)
        res.setHeader(CORRELATION_HEADER, id)
        try {
            chain.doFilter(req, res)
        } finally {
            MDC.remove(CORRELATION_MDC)
        }
    }
}
