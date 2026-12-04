// implements: [TH1, TH6, AC3, AC5, T4] — zet app.practice_id met SET LOCAL aan het begin van elke transactie (RLS-laag 2)
package nl.voorraad.tenant

import jakarta.persistence.EntityManagerFactory
import org.springframework.jdbc.datasource.DataSourceUtils
import org.springframework.orm.jpa.JpaTransactionManager
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.interceptor.TransactionAttribute

class TenantTransactionManager(emf: EntityManagerFactory) : JpaTransactionManager(emf) {

    override fun doBegin(transaction: Any, definition: TransactionDefinition) {
        val system = (definition as? TransactionAttribute)?.labels?.contains(SYSTEM_LABEL) == true
        // Elke niet-systeemtransactie (ook impliciete repository-transacties) vereist een praktijk.
        val practice = if (system) null else TenantContext.current()
        super.doBegin(transaction, definition)
        if (practice != null) {
            // HibernateJpaDialect bindt de JDBC-connectie van deze transactie aan de DataSource
            val connection = DataSourceUtils.getConnection(checkNotNull(dataSource) { "geen DataSource bij de EntityManagerFactory" })
            connection.prepareStatement("SELECT set_config('app.practice_id', ?, true)").use {
                it.setString(1, practice.toString())
                it.execute()
            }
        }
    }
}
