package com.anadcurukovic.berylux.api.account

import com.anadcurukovic.berylux.api.security.AccessTokens
import com.anadcurukovic.berylux.api.security.Limit
import com.anadcurukovic.berylux.api.security.RateLimits
import com.anadcurukovic.berylux.api.web.GoogleProblems
import com.anadcurukovic.berylux.api.web.ProblemShape
import com.anadcurukovic.berylux.api.web.Problems
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.media.Content
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.media.Schema.RequiredMode.REQUIRED
import io.swagger.v3.oas.annotations.responses.ApiResponse
import io.swagger.v3.oas.annotations.security.SecurityRequirement
import io.swagger.v3.oas.annotations.tags.Tag
import org.springframework.http.CacheControl
import org.springframework.http.HttpHeaders
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import java.time.OffsetDateTime
import java.util.UUID

data class DeleteAccountRequest(
    @field:Schema(description = "Asked again: an access token alone can't delete an account")
    val password: String? = null,
    @field:Schema(description = "In the password's place for a Google account: a token from signing in again just now")
    val googleIdToken: String? = null,
)

data class ResetAccountRequest(
    @field:Schema(description = "Asked again: an access token alone can't start a file over")
    val password: String? = null,
    @field:Schema(description = "In the password's place for a Google account: a token from signing in again just now")
    val googleIdToken: String? = null,
    @field:Schema(requiredMode = REQUIRED, description = "The phone's profile, which replaces the account's")
    val profile: ProfileFields? = null,
)

/** A fresh pair for the phone that reset, and where its next pull starts. */
data class ResetAnswer(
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
    @field:Schema(description = "The change log's position after the reset. The phone's next pull starts here.")
    val cursor: Long,
    @field:Schema(description = "When the account's new file started, as every pull will say")
    val fileStartedAt: OffsetDateTime,
    @field:Schema(description = "The profile's new time. The phone's next profile push has to be later.")
    val profileUpdatedAt: OffsetDateTime,
)

@RestController
@RequestMapping("/account")
@Tag(name = "Accounts")
class AccountController(
    private val accounts: Accounts,
    private val proof: AccountProof,
    private val limits: RateLimits,
    private val reset: AccountReset,
    private val accessTokens: AccessTokens,
    private val refreshTokens: RefreshTokens,
) {
    @DeleteMapping
    @Operation(summary = "Delete the account and everything in it")
    @SecurityRequirement(name = "bearer")
    @ApiResponse(
        responseCode = "204",
        description = "Gone: the account, its profile, cases and tokens",
        content = [Content()],
    )
    @ApiResponse(
        responseCode = "400",
        description = "The password is missing, with no Google token in its place",
        content = [Content(mediaType = PROBLEM, schema = Schema(implementation = ProblemShape::class))],
    )
    @ApiResponse(
        responseCode = "401",
        description = "No access token, or the password or the Google token is wrong",
        content = [Content(mediaType = PROBLEM, schema = Schema(implementation = ProblemShape::class))],
    )
    @ApiResponse(
        responseCode = "429",
        description = "Too many tries for this account. `Retry-After` says how many seconds to wait.",
        content = [Content(mediaType = PROBLEM, schema = Schema(implementation = ProblemShape::class))],
    )
    fun delete(@AuthenticationPrincipal jwt: Jwt, @RequestBody request: DeleteAccountRequest): ResponseEntity<*> {
        if (request.password == null && request.googleIdToken == null) {
            return Problems.invalid(mapOf("password" to "missing"))
        }
        val userId = UUID.fromString(jwt.subject)
        return refusal(userId, request.password, request.googleIdToken) ?: run {
            accounts.delete(userId)
            ResponseEntity.noContent().build<Unit>()
        }
    }

    @PostMapping("/reset")
    @Operation(summary = "Start the account's file over from this phone")
    @SecurityRequirement(name = "bearer")
    @ApiResponse(
        responseCode = "200",
        description = "The account's cases, own challenges and commendations are gone. Each delete is logged. " +
            "The profile is the phone's, off the board. Every other sign-in has ended. A fresh pair for this phone.",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = ResetAnswer::class))],
    )
    @ApiResponse(
        responseCode = "400",
        description = "The password or the profile is missing, or a profile field is wrong. Each one is named.",
        content = [Content(mediaType = PROBLEM, schema = Schema(implementation = ProblemShape::class))],
    )
    @ApiResponse(
        responseCode = "401",
        description = "No access token, or the password or the Google token is wrong",
        content = [Content(mediaType = PROBLEM, schema = Schema(implementation = ProblemShape::class))],
    )
    @ApiResponse(
        responseCode = "429",
        description = "Too many tries for this account, counted with delete's. " +
            "`Retry-After` says how many seconds to wait.",
        content = [Content(mediaType = PROBLEM, schema = Schema(implementation = ProblemShape::class))],
    )
    fun reset(@AuthenticationPrincipal jwt: Jwt, @RequestBody request: ResetAccountRequest): ResponseEntity<*> {
        val problems = buildMap {
            if (request.password == null && request.googleIdToken == null) put("password", "missing")
            putAll(RegisterRules.profileProblems(request.profile))
        }
        if (problems.isNotEmpty()) return Problems.invalid(problems)
        val userId = UUID.fromString(jwt.subject)
        return refusal(userId, request.password, request.googleIdToken)
            ?: startOver(userId, PhoneProfile.of(checkNotNull(request.profile)))
    }

    /**
     * Why the player hasn't shown it's still them, or null when they have. A Google token stands in
     * for the password. The try is counted first: a stolen access token gets 5 in 15 minutes, across
     * delete and the reset and both kinds of proof.
     */
    private fun refusal(userId: UUID, password: String?, googleIdToken: String?): ResponseEntity<*>? {
        val wait = limits.take(Limit.DELETE_ACCOUNT, userId.toString())
        return when {
            wait != null -> Problems.tooManyTries(wait)
            googleIdToken != null -> if (proof.byGoogle(userId, googleIdToken)) null else GoogleProblems.signInAgain()
            proof.byPassword(userId, checkNotNull(password)) -> null
            else -> Problems.wrongPassword()
        }
    }

    private fun startOver(userId: UUID, profile: PhoneProfile): ResponseEntity<*> {
        val done = reset.reset(userId, profile) ?: return Problems.signInAgain()
        return ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .header(HttpHeaders.PRAGMA, "no-cache")
            .body(
                ResetAnswer(
                    accessToken = accessTokens.issue(userId),
                    expiresIn = AccessTokens.LIFETIME.seconds,
                    refreshToken = refreshTokens.start(userId),
                    refreshExpiresIn = RefreshTokens.LIFETIME.seconds,
                    cursor = done.cursor,
                    fileStartedAt = done.fileStartedAt,
                    profileUpdatedAt = done.profileUpdatedAt,
                ),
            )
    }

    private companion object {
        const val PROBLEM = "application/problem+json"
    }
}
