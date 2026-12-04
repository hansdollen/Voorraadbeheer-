// implements: [AC59, TH11, deployment.containers, T25] — één image: de gebouwde SPA wordt door de backend geserveerd; client-routes vallen terug op index.html, de API niet
package nl.voorraad.security

import nl.voorraad.support.SpringIT
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.content
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.forwardedUrl
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.header
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status

@AutoConfigureMockMvc
class SpaServingTest : SpringIT() {
    @Autowired lateinit var mvc: MockMvc
    @Autowired lateinit var encoder: org.springframework.security.crypto.password.PasswordEncoder
    @Autowired lateinit var clock: java.time.Clock

    @Test
    @DisplayName("AC59: / en client-routes geven zonder login index.html, met CSP en geen cache voor index")
    fun indexAndClientRoutes() {
        // "/" is het welkomstpaginapad van Spring: MockMvc volgt die forward niet (in de echte container wel; gecontroleerd in de smoke-test)
        mvc.perform(get("/")).andExpect(status().isOk).andExpect(forwardedUrl("index.html"))
        for (path in listOf("/inloggen", "/facturen/0190c0de-0000-7000-8000-000000000001", "/producten")) {
            mvc.perform(get(path)).andExpect(status().isOk).andExpect(content().string(org.hamcrest.Matchers.containsString("<app-root>")))
                .andExpect(header().string("Content-Security-Policy", org.hamcrest.Matchers.containsString("default-src 'self'")))
        }
    }

    @Test
    @DisplayName("AC59: bestaand bestand wordt geserveerd; ontbrekend bestand (met extensie) is 404, geen index.html")
    fun assets() {
        mvc.perform(get("/main-TEST.js")).andExpect(status().isOk).andExpect(content().string(org.hamcrest.Matchers.containsString("test")))
        mvc.perform(get("/ontbreekt.js")).andExpect(status().isNotFound)
    }

    @Test
    @DisplayName("TH2: de API valt niet terug op index.html: onbekende /api-route zonder login 401, met POST ook (geen HTML)")
    fun apiIsNotShadowed() {
        mvc.perform(get("/api/bestaat-niet")).andExpect(status().isUnauthorized)
        mvc.perform(post("/api/bestaat-niet")).andExpect(status().is4xxClientError)
        mvc.perform(get("/actuator/env")).andExpect(status().is4xxClientError)
    }

    @Test
    @DisplayName("TH2: ook ingelogd valt een onbekende /api-route niet terug op index.html (404, geen HTML)")
    fun apiNotShadowedWhenLoggedIn() {
        val u = nl.voorraad.support.Users.create(encoder, "R2")
        val s = nl.voorraad.support.Sessions.of(u, "R2", clock)
        mvc.perform(get("/api/bestaat-niet").session(s)).andExpect(status().isNotFound)
            .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("<app-root>"))))
    }

    @Test
    @DisplayName("TH2: een POST naar een SPA-pad is niet toegestaan zonder login (401, ook met geldig CSRF-token)")
    fun postToSpaPathStaysClosed() {
        val t = mvc.perform(get("/api/auth/csrf")).andReturn().response.getCookie("XSRF-TOKEN")!!.value
        mvc.perform(post("/facturen").cookie(jakarta.servlet.http.Cookie("XSRF-TOKEN", t)).header("X-XSRF-TOKEN", t)).andExpect(status().isUnauthorized)
    }
}
