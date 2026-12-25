package com.anadcurukovic.berylux.api.security

import com.anadcurukovic.berylux.api.TestAddresses
import com.anadcurukovic.berylux.api.TestDatabase
import com.jayway.jsonpath.JsonPath
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import
import org.springframework.http.HttpMethod
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.post
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import java.util.UUID
import kotlin.test.assertEquals

/**
 * What anyone on the internet can reach, pinned. Opening a route means changing this test on
 * purpose, in a pull request that says what it opens.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestDatabase::class)
class PublicSurfaceTest(@Autowired private val mvc: MockMvc, @Autowired private val google: GoogleClient) {
    /** A route that reads a body, the field it names first when the body is empty, and its size limit. */
    private data class BodyRoute(val method: HttpMethod, val path: String, val field: String, val limit: Int = 8 * 1024)

    private val bodyRoutes = listOf(
        BodyRoute(HttpMethod.POST, "/auth/register", "email"),
        BodyRoute(HttpMethod.POST, "/auth/login", "email"),
        BodyRoute(HttpMethod.POST, "/auth/google", "idToken"),
        BodyRoute(HttpMethod.POST, "/auth/refresh", "refreshToken"),
        BodyRoute(HttpMethod.POST, "/auth/logout", "refreshToken"),
        BodyRoute(HttpMethod.DELETE, "/account", "password"),
        BodyRoute(HttpMethod.POST, "/account/reset", "password"),
        BodyRoute(HttpMethod.POST, "/sync", "key", limit = 64 * 1024),
    )

    private fun accessToken(): String {
        val json = """
            {"email":"player-${UUID.randomUUID()}@example.com","password":"correct horse battery",
            "profile":{"name":"Marlowe","sigilSeed":7,"pickSeed":11,"timeZone":"Europe/Sarajevo","dayStartHour":4}}
        """.trimIndent()
        val answer = mvc.post("/auth/register") {
            contentType = MediaType.APPLICATION_JSON
            content = json
            with(TestAddresses.from())
        }.andReturn()
        return JsonPath.read(answer.response.contentAsString, "$.accessToken")
    }

    @Test
    fun `the open routes are exactly these`() {
        assertEquals(
            listOf(
                HttpMethod.GET to "/actuator/health",
                HttpMethod.POST to "/auth/register",
                HttpMethod.POST to "/auth/login",
                HttpMethod.POST to "/auth/refresh",
                HttpMethod.GET to "/v3/api-docs",
                HttpMethod.GET to "/v3/api-docs/**",
                HttpMethod.GET to "/v3/api-docs.yaml",
                HttpMethod.GET to "/swagger-ui.html",
                HttpMethod.GET to "/swagger-ui/**",
            ),
            SecurityConfig.OPEN,
        )
        // One more with a Google client ID, as the tests have. GoogleOffTest has a server without.
        assertEquals(SecurityConfig.OPEN + (HttpMethod.POST to "/auth/google"), SecurityConfig.open(google))
    }

    @Test
    fun `every route that takes a body turns away one byte past its limit`() {
        for (route in bodyRoutes) {
            mvc.perform(
                request(route.method, route.path)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("x".repeat(route.limit + 1))
                    .with(TestAddresses.from()),
            ).andExpect(status().`is`(413))
        }
    }

    @Test
    fun `every route that takes a body names what's missing`() {
        val token = accessToken()
        for ((method, path, field) in bodyRoutes) {
            mvc.perform(
                request(method, path)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{}")
                    .header("Authorization", "Bearer $token")
                    .with(TestAddresses.from()),
            )
                .andExpect(status().isBadRequest)
                .andExpect(jsonPath("$.problems.$field").value("missing"))
        }
    }
}
