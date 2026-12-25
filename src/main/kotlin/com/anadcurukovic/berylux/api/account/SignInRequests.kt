package com.anadcurukovic.berylux.api.account

import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.media.Schema.RequiredMode.REQUIRED

data class LoginRequest(
    @field:Schema(requiredMode = REQUIRED, example = "player@example.com")
    val email: String? = null,
    @field:Schema(requiredMode = REQUIRED)
    val password: String? = null,
)

/** For refresh and for log out: the refresh token the phone holds. */
data class RefreshRequest(
    @field:Schema(requiredMode = REQUIRED)
    val refreshToken: String? = null,
)

data class GoogleSignInRequest(
    @field:Schema(requiredMode = REQUIRED, description = "The Google ID token the phone just got. It works once.")
    val idToken: String? = null,
    @field:Schema(requiredMode = REQUIRED, description = "The phone's profile. Only a new account takes it.")
    val profile: ProfileFields? = null,
)

/** The pair a Google sign-in gives the phone, and whether it made the account. */
data class GoogleSignInAnswer(
    @field:Schema(description = "Sent as `Authorization: Bearer` on every signed-in call")
    val accessToken: String,
    @field:Schema(example = "Bearer")
    val tokenType: String = "Bearer",
    @field:Schema(description = "Seconds the access token lasts", example = "900")
    val expiresIn: Long,
    @field:Schema(description = "Works once, for the next pair of tokens")
    val refreshToken: String,
    @field:Schema(description = "Seconds the refresh token lasts", example = "2592000")
    val refreshExpiresIn: Long,
    @field:Schema(description = "True when this sign-in made the account from the phone's profile")
    val newAccount: Boolean,
)

/** What sign-up, log in and refresh give the phone. */
data class TokenAnswer(
    @field:Schema(description = "Sent as `Authorization: Bearer` on every signed-in call")
    val accessToken: String,
    @field:Schema(example = "Bearer")
    val tokenType: String = "Bearer",
    @field:Schema(description = "Seconds the access token lasts", example = "900")
    val expiresIn: Long,
    @field:Schema(description = "Works once, for the next pair of tokens")
    val refreshToken: String,
    @field:Schema(description = "Seconds the refresh token lasts", example = "2592000")
    val refreshExpiresIn: Long,
)
