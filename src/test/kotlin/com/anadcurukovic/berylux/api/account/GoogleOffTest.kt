package com.anadcurukovic.berylux.api.account

import com.anadcurukovic.berylux.api.TestAddresses
import com.anadcurukovic.berylux.api.TestDatabase
import com.anadcurukovic.berylux.api.TestGoogle
import com.anadcurukovic.berylux.api.security.GoogleClient
import com.anadcurukovic.berylux.api.security.SecurityConfig
import com.jayway.jsonpath.JsonPath
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.post
import java.util.UUID
import kotlin.test.assertEquals

/** A server without a Google client ID, as `.env.example` leaves it. */
@SpringBootTest(properties = ["berylux.google-client-id="])
@AutoConfigureMockMvc
@Import(TestDatabase::class)
class GoogleOffTest(@Autowired private val mvc: MockMvc, @Autowired private val client: GoogleClient) {
    private val profile =
        """{"name":"Marlowe","sigilSeed":7,"pickSeed":11,"timeZone":"Europe/Sarajevo","dayStartHour":4}"""
    private val email = "player-${UUID.randomUUID()}@example.com"

    private fun post(path: String, json: String, bearer: String? = null) = mvc.post(path) {
        contentType = MediaType.APPLICATION_JSON
        content = json
        with(TestAddresses.from())
        bearer?.let { header("Authorization", "Bearer $it") }
    }

    @Test
    fun `without a client ID the route is closed`() {
        val body = """{"idToken":"${TestGoogle.token("someone", email)}","profile":$profile}"""
        val closed = post("/auth/google", body).andExpect { status { isUnauthorized() } }.andReturn().response
        val missing = post("/auth/nothing", body).andExpect { status { isUnauthorized() } }.andReturn().response
        assertEquals(missing.contentAsString, closed.contentAsString)
        assertEquals(SecurityConfig.OPEN, SecurityConfig.open(client))
    }

    @Test
    fun `nor does a good token get a signed-in player through it`() {
        val registered = post(
            "/auth/register",
            """{"email":"$email","password":"correct horse battery","profile":$profile}""",
        ).andReturn().response.contentAsString
        val access: String = JsonPath.read(registered, "$.accessToken")
        post("/auth/google", """{"idToken":"${TestGoogle.token("someone", email)}","profile":$profile}""", access)
            .andExpect { status { isUnauthorized() } }
    }
}
