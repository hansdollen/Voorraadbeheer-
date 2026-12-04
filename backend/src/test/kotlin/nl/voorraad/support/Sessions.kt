// implements: [T9] — ingelogde sessie zonder de loginflow (die is in LoginTest/MfaTest bewezen)
package nl.voorraad.support

import jakarta.servlet.http.Cookie
import nl.voorraad.auth.SessionAuthentication
import nl.voorraad.auth.SessionUser
import org.springframework.http.HttpMethod
import org.springframework.http.MediaType
import org.springframework.mock.web.MockHttpSession
import org.springframework.security.core.context.SecurityContextImpl
import org.springframework.security.web.context.HttpSessionSecurityContextRepository
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.ResultActions
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request
import java.time.Clock

object Sessions {
    fun of(u: Users.TestUser, role: String, clock: Clock): MockHttpSession = MockHttpSession().apply {
        setAttribute(
            HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY,
            SecurityContextImpl(SessionAuthentication(SessionUser(u.id, u.practiceId, role, false, clock.instant()))),
        )
    }

    /** Request met CSRF-cookie + header, zoals de SPA hem stuurt. */
    fun send(mvc: MockMvc, method: HttpMethod, path: String, s: MockHttpSession, body: String? = null): ResultActions {
        val b = request(method, path).session(s)
        if (method != HttpMethod.GET) {
            val t = mvc.perform(get("/api/auth/csrf").session(s)).andReturn().response.getCookie("XSRF-TOKEN")!!.value
            b.cookie(Cookie("XSRF-TOKEN", t)).header("X-XSRF-TOKEN", t)
        }
        if (body != null) b.contentType(MediaType.APPLICATION_JSON).content(body)
        return mvc.perform(b)
    }
}
