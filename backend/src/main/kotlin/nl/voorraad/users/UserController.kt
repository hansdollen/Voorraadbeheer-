// implements: [A20, A21, AC19, AC20, T9] — skelet (rood)
package nl.voorraad.users

import org.springframework.stereotype.Service
import java.util.UUID

data class UserPatch(val role: String? = null, val status: String? = null)

@Service
class UserAdmin {
    fun update(byUser: UUID, id: UUID, patch: UserPatch): Any = TODO("T9")
}
