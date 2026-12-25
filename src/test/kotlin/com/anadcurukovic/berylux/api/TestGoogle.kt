package com.anadcurukovic.berylux.api

import com.anadcurukovic.berylux.api.security.GoogleKeys
import com.nimbusds.jose.JWSAlgorithm
import com.nimbusds.jose.JWSHeader
import com.nimbusds.jose.JWSSigner
import com.nimbusds.jose.crypto.RSASSASigner
import com.nimbusds.jose.jwk.JWKSet
import com.nimbusds.jose.jwk.RSAKey
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator
import com.nimbusds.jose.jwk.source.ImmutableJWKSet
import com.nimbusds.jwt.JWTClaimsSet
import com.nimbusds.jwt.SignedJWT
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Primary
import java.time.Instant
import java.util.Date
import java.util.UUID

/**
 * Stands in for Google: the API trusts a key made here, and nothing asks Google for its own. Every
 * other check on a token is the one that runs outside the tests.
 */
@TestConfiguration(proxyBeanMethods = false)
class TestGoogle {
    @Bean
    @Primary
    fun testKeys() = GoogleKeys(ImmutableJWKSet(JWKSet(KEY.toPublicJWK())))

    companion object {
        const val CLIENT_ID = "test-client.apps.googleusercontent.com"
        val KEY: RSAKey = RSAKeyGenerator(2048).keyID("test-key").generate()

        /** The claims of a good token, as Google writes them, for the person with [sub] and [email]. */
        fun claims(sub: String, email: String): JWTClaimsSet.Builder {
            val now = Instant.now()
            return JWTClaimsSet.Builder()
                .issuer("https://accounts.google.com")
                .audience(CLIENT_ID)
                .subject(sub)
                .claim("email", email)
                .claim("email_verified", true)
                .issueTime(Date.from(now))
                .expirationTime(Date.from(now.plusSeconds(3600)))
                // Makes each token its own, as two sign-ins in one second would otherwise be equal.
                .claim("nonce", UUID.randomUUID().toString())
        }

        fun sign(
            claims: JWTClaimsSet.Builder,
            signer: JWSSigner = RSASSASigner(KEY),
            header: JWSHeader = JWSHeader.Builder(JWSAlgorithm.RS256).keyID("test-key").build(),
        ): String = SignedJWT(header, claims.build()).apply { sign(signer) }.serialize()

        fun token(sub: String, email: String): String = sign(claims(sub, email))
    }
}
