package com.anadcurukovic.berylux.api.security

import com.nimbusds.jose.jwk.source.JWKSource
import com.nimbusds.jose.jwk.source.JWKSourceBuilder
import com.nimbusds.jose.proc.SecurityContext
import com.nimbusds.jose.util.DefaultResourceRetriever
import com.nimbusds.jwt.SignedJWT
import org.springframework.beans.factory.annotation.Value
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm
import org.springframework.security.oauth2.jwt.BadJwtException
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.security.oauth2.jwt.JwtClaimNames
import org.springframework.security.oauth2.jwt.JwtClaimValidator
import org.springframework.security.oauth2.jwt.JwtException
import org.springframework.security.oauth2.jwt.JwtTimestampValidator
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder
import org.springframework.stereotype.Component
import java.net.URI
import java.security.MessageDigest
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.HexFormat

/**
 * The app's Web client ID from Google Cloud: `BERYLUX_GOOGLE_CLIENT_ID`. It isn't a secret. Every
 * token has to be made for it. Without one, Google sign-in is off and its route is closed.
 */
@Component
class GoogleClient(@Value("\${berylux.google-client-id:}") clientId: String) {
    val id: String? = clientId.trim().ifEmpty { null }
}

/** Google's public keys. Tests put their own here, and never call Google. */
class GoogleKeys(val source: JWKSource<SecurityContext>)

@Configuration
class GoogleKeySetup {
    /**
     * Fetched from Google when a token first needs them, then kept 5 minutes. A token naming an
     * unknown key makes the API look again, but only so often: made-up keys can't turn every
     * request into a call to Google. If Google can't be reached, the last keys are used for 4 hours.
     */
    @Bean
    fun googleKeys(): GoogleKeys = GoogleKeys(
        JWKSourceBuilder.create<SecurityContext>(
            URI(KEYS_URL).toURL(),
            DefaultResourceRetriever(TIMEOUT_MS, TIMEOUT_MS, JWKSourceBuilder.DEFAULT_HTTP_SIZE_LIMIT),
        )
            .refreshAheadCache(false)
            .outageTolerant(Duration.ofHours(OUTAGE_HOURS).toMillis())
            .build(),
    )

    private companion object {
        const val KEYS_URL = "https://www.googleapis.com/oauth2/v3/certs"
        const val TIMEOUT_MS = 2_000
        const val OUTAGE_HOURS = 4L
    }
}

/**
 * A Google ID token that passed every check: whose it is, and what's needed to accept it only once.
 * [fingerprint] is the SHA-256 of what Google signed, and [keepUntil] is when the token is no good to anyone.
 */
data class GoogleIdToken(val subject: String, val email: String, val fingerprint: String, val keepUntil: Instant)

/**
 * Checks Google ID tokens: signed by one of Google's keys with RS256, issued by Google, made for
 * this app, not run out, and for an email Google has verified. This is a class of its own, not a
 * `JwtDecoder` bean. Spring Security takes that bean for access tokens, and a Google token must
 * never work as one.
 */
@Component
class GoogleIdTokens(client: GoogleClient, keys: GoogleKeys, clock: Clock) {
    private val decoder: NimbusJwtDecoder? = client.id?.let { clientId ->
        NimbusJwtDecoder.withJwkSource(keys.source).jwsAlgorithm(SignatureAlgorithm.RS256).build().apply {
            val times = JwtTimestampValidator(CLOCK_SKEW).apply {
                setClock(clock)
                setAllowEmptyExpiryClaim(false)
            }
            setJwtValidator(
                DelegatingOAuth2TokenValidator(
                    times,
                    JwtClaimValidator<Any>(JwtClaimNames.ISS) { it.toString() in ISSUERS },
                    // Made for this app alone. Spring's own check would also take one made for others too.
                    JwtClaimValidator<Any>(JwtClaimNames.AUD) { it == listOf(clientId) },
                    JwtClaimValidator<Any>(EMAIL_VERIFIED) { it == true },
                ),
            )
        }
    }

    /** The token, if it's good, or null. Throws [ServerBusyException] when Google's keys can't be had. */
    fun check(token: String): GoogleIdToken? {
        val jwt = decoder?.let { decode(it, token) }
        val subject = jwt?.subject
        val email = jwt?.getClaimAsString(EMAIL)?.trim()?.lowercase()
        val expires = jwt?.expiresAt
        if (subject.isNullOrBlank() || email.isNullOrEmpty() || expires == null) return null
        return GoogleIdToken(subject, email, fingerprint(token), expires.plus(CLOCK_SKEW.multipliedBy(2)))
    }

    private fun decode(decoder: NimbusJwtDecoder, token: String): Jwt? = try {
        decoder.decode(token)
    } catch (_: BadJwtException) {
        null
    } catch (_: JwtException) {
        // Not the token's fault: the keys to check it with couldn't be fetched.
        throw ServerBusyException("Google's keys can't be fetched")
    }

    /**
     * Of the part Google signed, as the decoder reads it. The token's text won't do. A copy with a
     * space in front reads as the same token.
     */
    private fun fingerprint(token: String): String =
        HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(SignedJWT.parse(token).signingInput))

    companion object {
        /** Google writes its issuer both ways. */
        private val ISSUERS = setOf("https://accounts.google.com", "accounts.google.com")
        private const val EMAIL = "email"
        private const val EMAIL_VERIFIED = "email_verified"

        /** How far Google's clock and this one may disagree. */
        val CLOCK_SKEW: Duration = Duration.ofSeconds(60)
    }
}
