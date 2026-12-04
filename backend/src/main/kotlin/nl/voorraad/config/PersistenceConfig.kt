// implements: [T4]
package nl.voorraad.config

import jakarta.persistence.EntityManagerFactory
import nl.voorraad.tenant.TenantTransactionManager
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.transaction.PlatformTransactionManager

@Configuration(proxyBeanMethods = false)
class PersistenceConfig {
    @Bean
    fun transactionManager(emf: EntityManagerFactory): PlatformTransactionManager = TenantTransactionManager(emf)
}
