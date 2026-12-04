// implements: [T6] — alleen in tests: /test/** (fout- en log-probes) buiten de beveiliging, eigen filterketen met voorrang
package nl.voorraad.support

import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.core.annotation.Order
import org.springframework.security.config.annotation.web.builders.HttpSecurity
import org.springframework.security.web.SecurityFilterChain

@Configuration(proxyBeanMethods = false)
class TestSecurityConfig {
    @Bean
    @Order(0)
    fun testProbes(http: HttpSecurity): SecurityFilterChain =
        http.securityMatcher("/test/**")
            .authorizeHttpRequests { it.anyRequest().permitAll() }
            .csrf { it.disable() }
            .build()
}
