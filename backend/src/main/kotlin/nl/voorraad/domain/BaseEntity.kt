// implements: [T3] — uuid v7 toegekend door de app; Persistable zodat save() een INSERT doet zonder eerst te SELECTen
package nl.voorraad.domain

import jakarta.persistence.Column
import jakarta.persistence.Id
import jakarta.persistence.MappedSuperclass
import jakarta.persistence.PostLoad
import jakarta.persistence.PostPersist
import jakarta.persistence.Transient
import nl.voorraad.common.UuidV7
import org.springframework.data.domain.Persistable
import java.util.UUID

@MappedSuperclass
abstract class BaseEntity(
    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private var id: UUID = UuidV7.next(),
) : Persistable<UUID> {
    @Transient
    private var fresh: Boolean = true

    override fun getId(): UUID = id

    override fun isNew(): Boolean = fresh

    @PostLoad
    @PostPersist
    fun markPersisted() {
        fresh = false
    }

    override fun equals(other: Any?): Boolean =
        this === other || (other is BaseEntity && other.javaClass == javaClass && other.id == id)

    override fun hashCode(): Int = id.hashCode()
}
