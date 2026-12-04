// implements: [A22, TH12, AC14, R1, R2, T6] — sessie-auth, CSRF (cookie XSRF-TOKEN + header X-XSRF-TOKEN), 401/403 als JSON
package nl.voorraad.config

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
    private val anonymous = arrayOf(
        "/api/auth/login", "/api/auth/csrf", "/api/auth/accept-invite", "/api/auth/reset-request", "/api/auth/reset",
        "/actuator/health", "/actuator/health/**",
    )

    @Bean
    fun api(http: HttpSecurity, clock: Clock, users: UserStatus, json: JsonMapper): SecurityFilterChain {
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
                it.requestMatchers(*anonymous).permitAll()
                it.requestMatchers("/api/users", "/api/users/**").hasRole("R1")
                it.requestMatchers(org.springframework.http.HttpMethod.PUT, "/api/settings").hasRole("R1")
                it.anyRequest().authenticated()
            }
            .exceptionHandling {
                it.authenticationEntryPoint { _, res, _ -> write(res, 401, "niet_ingelogd", "Niet ingelogd") }
                it.accessDeniedHandler { _, res, _ -> write(res, 403, "geen_toegang", "Geen toegang") }
            }
            .formLogin { it.disable() }
            .httpBasic { it.disable() }
            .logout { it.disable() }
            .headers { h ->
                h.contentSecurityPolicy { it.policyDirectives("default-src 'self'; frame-ancestors 'none'; object-src 'none'; base-uri 'self'") }
                h.referrerPolicy { it.policy(org.springframework.security.web.header.writers.ReferrerPolicyHeaderWriter.ReferrerPolicy.NO_REFERRER) }
            }
            .addFilterAfter(SessionGuardFilter(clock, users, json), SecurityContextHolderFilter::class.java)
            .build()
    }
}
