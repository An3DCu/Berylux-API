package com.anadcurukovic.berylux.api.account

import com.anadcurukovic.berylux.api.security.AccessTokens
import com.anadcurukovic.berylux.api.web.GoogleProblems
import com.anadcurukovic.berylux.api.web.ProblemShape
import com.anadcurukovic.berylux.api.web.Problems
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.media.Content
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.responses.ApiResponse
import io.swagger.v3.oas.annotations.tags.Tag
import org.springframework.http.CacheControl
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RestController

@RestController
@Tag(name = "Accounts")
class GoogleController(
    private val signIns: GoogleSignIns,
    private val accessTokens: AccessTokens,
    private val refreshTokens: RefreshTokens,
) {
    @PostMapping("/auth/google")
    @Operation(summary = "Sign in with Google, or make an account with the phone's profile")
    @ApiResponse(
        responseCode = "200",
        description = "Signed in to an account that was there. Its first tokens in a new chain.",
        content = [Content(mediaType = JSON, schema = Schema(implementation = GoogleSignInAnswer::class))],
    )
    @ApiResponse(
        responseCode = "201",
        description = "The account is new, and these are its first tokens",
        content = [Content(mediaType = JSON, schema = Schema(implementation = GoogleSignInAnswer::class))],
    )
    @ApiResponse(
        responseCode = "400",
        description = "The token or the profile is missing, or a profile field is wrong. Each one is named.",
        content = [Content(mediaType = PROBLEM, schema = Schema(implementation = ProblemShape::class))],
    )
    @ApiResponse(
        responseCode = "401",
        description = "The token isn't good, or it was used before. Also when Google sign-in is off.",
        content = [Content(mediaType = PROBLEM, schema = Schema(implementation = ProblemShape::class))],
    )
    @ApiResponse(
        responseCode = "409",
        description = "The email has a password account, named `has_password`, or can't be used, named `taken`",
        content = [Content(mediaType = PROBLEM, schema = Schema(implementation = ProblemShape::class))],
    )
    @ApiResponse(
        responseCode = "413",
        description = "The body is over 8 KiB",
        content = [Content(mediaType = PROBLEM, schema = Schema(implementation = ProblemShape::class))],
    )
    @ApiResponse(
        responseCode = "429",
        description = "Too many tries from this address. `Retry-After` says how many seconds to wait.",
        content = [Content(mediaType = PROBLEM, schema = Schema(implementation = ProblemShape::class))],
    )
    @ApiResponse(
        responseCode = "503",
        description = "Google's keys can't be fetched now. `Retry-After` says how many seconds to wait.",
        content = [Content(mediaType = PROBLEM, schema = Schema(implementation = ProblemShape::class))],
    )
    fun signIn(@RequestBody request: GoogleSignInRequest): ResponseEntity<*> {
        // The body is checked first: a request turned away for its shape doesn't spend the token.
        val problems = buildMap {
            if (request.idToken == null) put("idToken", "missing")
            putAll(RegisterRules.profileProblems(request.profile))
        }
        if (problems.isNotEmpty()) return Problems.invalid(problems)
        val profile = PhoneProfile.of(checkNotNull(request.profile))
        return when (val signIn = signIns.signIn(checkNotNull(request.idToken), profile)) {
            GoogleSignIn.Rejected -> GoogleProblems.signInAgain()
            GoogleSignIn.HasPassword -> GoogleProblems.emailHasPassword()
            GoogleSignIn.EmailUnavailable -> GoogleProblems.emailTaken()
            is GoogleSignIn.SignedIn -> tokens(signIn)
        }
    }

    private fun tokens(signIn: GoogleSignIn.SignedIn): ResponseEntity<GoogleSignInAnswer> =
        ResponseEntity.status(if (signIn.newAccount) HttpStatus.CREATED else HttpStatus.OK)
            .cacheControl(CacheControl.noStore())
            .header(HttpHeaders.PRAGMA, "no-cache")
            .body(
                GoogleSignInAnswer(
                    accessToken = accessTokens.issue(signIn.userId),
                    expiresIn = AccessTokens.LIFETIME.seconds,
                    refreshToken = refreshTokens.start(signIn.userId),
                    refreshExpiresIn = RefreshTokens.LIFETIME.seconds,
                    newAccount = signIn.newAccount,
                ),
            )

    private companion object {
        const val JSON = "application/json"
        const val PROBLEM = "application/problem+json"
    }
}
