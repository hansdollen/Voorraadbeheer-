// implements: [A22, TH12, AC14, AC6, AC7, R1, R2, T6, T10] — sessie-auth, CSRF (cookie XSRF-TOKEN + header X-XSRF-TOKEN), 401/403 als JSON
package nl.voorraad.config

import nl.voorraad.audit.AuditGuardFilter
import nl.voorraad.auth.Access
import nl.voorraad.auth.Permissions
import nl.voorraad.auth.SessionGuardFilter
import nl.voorraad.auth.UserStatus
import nl.voorraad.web.ApiError
import nl.voorraad.web.CORRELATION_MDC
import org.slf4j.MDC
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.security.config.annotation.web.builders.HttpSecurity
import org.springframework.security.config.http.SessionCreationPolicy
import org.springframework.security.web.SecurityFilterChain
import org.springframework.security.web.context.SecurityContextHolderFilter
import tools.jackson.databind.json.JsonMapper
import java.time.Clock

@Configuration(proxyBeanMethods = false)
class SecurityConfig {
    private val health = arrayOf("/actuator/health", "/actuator/health/**")

    @Bean
    fun api(
        http: HttpSecurity, clock: Clock, users: UserStatus, json: JsonMapper,
        @org.springframework.beans.factory.annotation.Value("\${voorraad.file-origin:}") filesOrigin: String,
    ): SecurityFilterChain {
        fun write(res: jakarta.servlet.http.HttpServletResponse, status: Int, code: String, message: String) {
            res.status = status
            res.contentType = "application/json"
            res.characterEncoding = "UTF-8"
            res.writer.write(json.writeValueAsString(ApiError(status, code, message, null, MDC.get(CORRELATION_MDC))))
        }
        return http
            .csrf { it.spa() }
            .sessionManagement { it.sessionCreationPolicy(SessionCreationPolicy.IF_REQUIRED) }
            .authorizeHttpRequests {
                it.requestMatchers(*health).permitAll()
                // T25: de gebouwde SPA (statische bestanden en client-routes) is openbaar; de API en overige actuator-paden blijven achter de regels hieronder
                it.requestMatchers(org.springframework.security.web.util.matcher.RequestMatcher { req -> req.method == "GET" && !req.requestURI.startsWith("/api") && !req.requestURI.startsWith("/actuator") }).permitAll()
                // AC6: autorisatie komt uit één tabel (Permissions); RbacMatrixTest bewijst hem per rol.
                Permissions.routes.forEach { r ->
                    val m = it.requestMatchers(r.method, r.pattern)
                    when (r.access) {
                        Access.ANON -> m.permitAll()
                        Access.SESSION -> m.authenticated()
                        Access.BOTH -> m.hasAnyRole("R1", "R2")
                        Access.OWNER -> m.hasRole("R1")
                    }
                }
                it.anyRequest().authenticated()
            }
            .exceptionHandling {
                it.authenticationEntryPoint { _, res, _ -> write(res, 401, "niet_ingelogd", "Niet ingelogd") }
                it.accessDeniedHandler { _, res, e ->
                    if (e is org.springframework.security.web.csrf.CsrfException) {
                        write(res, 403, "csrf", "Sessie verlopen, vernieuw de pagina")
                    } else {
                        write(res, 403, "geen_toegang", "Alleen de praktijkhouder kan dit")
                    }
                }
            }
            .formLogin { it.disable() }
            .httpBasic { it.disable() }
            .logout { it.disable() }
            .headers { h ->
                h.contentSecurityPolicy { it.policyDirectives(csp(filesOrigin)) }
                h.referrerPolicy { it.policy(org.springframework.security.web.header.writers.ReferrerPolicyHeaderWriter.ReferrerPolicy.NO_REFERRER) }
            }
            .addFilterAfter(SessionGuardFilter(clock, users, json), SecurityContextHolderFilter::class.java)
            .build()
    }

    /**
     * TH11 + S3 (T22): de bestandsviewer laadt de factuur via een signed URL van de opslag (AC22: nooit vanaf het app-domein),
     * dus img-src/frame-src krijgen precies die origin. Geen unsafe-inline (de SPA heeft geen inline code, csp-check bewaakt dat).
     */
    internal fun csp(filesOrigin: String): String {
        val origin = filesOrigin.trim().trimEnd('/')
        require(origin.isEmpty() || Regex("^https://[a-z0-9.-]+(:[0-9]+)?$").matches(origin) || Regex("^http://(localhost|127\\.0\\.0\\.1)(:[0-9]+)?$").matches(origin)) {
            "voorraad.file-origin moet https://host[:poort] zijn"
        }
        val files = if (origin.isEmpty()) "" else " $origin"
        val frame = if (origin.isEmpty()) "'none'" else origin
        return "default-src 'self'; img-src 'self'$files; frame-src $frame; frame-ancestors 'none'; object-src 'none'; base-uri 'self'; form-action 'self'"
    }

    /** AC7: audit-bewaker om elke request heen; strikt (overtreding verzamelen) alleen in tests. */
    @Bean
    fun auditGuard(@org.springframework.beans.factory.annotation.Value("\${voorraad.audit.strict:false}") strict: Boolean) =
        org.springframework.boot.web.servlet.FilterRegistrationBean(AuditGuardFilter(strict)).apply { order = org.springframework.core.Ordered.HIGHEST_PRECEDENCE + 10 }
}
