package com.anadcurukovic.berylux.api.board

import com.anadcurukovic.berylux.api.security.Limit
import com.anadcurukovic.berylux.api.security.RateLimits
import com.anadcurukovic.berylux.api.web.ProblemShape
import com.anadcurukovic.berylux.api.web.Problems
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.media.Content
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.responses.ApiResponse
import io.swagger.v3.oas.annotations.security.SecurityRequirement
import io.swagger.v3.oas.annotations.tags.Tag
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RestController
import java.util.UUID

@RestController
@Tag(name = "Leaderboard")
class BoardController(private val board: Leaderboard, private val limits: RateLimits) {
    @GetMapping("/leaderboard")
    @Operation(summary = "This week's top 50 players on the board, and your own row")
    @SecurityRequirement(name = "bearer")
    @ApiResponse(
        responseCode = "200",
        description = "The week's start, the top 50, and your row when you're on the board",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = BoardAnswer::class))],
    )
    @ApiResponse(
        responseCode = "401",
        description = "No access token, or the account is gone",
        content = [Content(mediaType = PROBLEM, schema = Schema(implementation = ProblemShape::class))],
    )
    @ApiResponse(
        responseCode = "429",
        description = "Too many reads of the board for this account. `Retry-After` says how many seconds to wait.",
        content = [Content(mediaType = PROBLEM, schema = Schema(implementation = ProblemShape::class))],
    )
    fun board(@AuthenticationPrincipal jwt: Jwt): ResponseEntity<*> {
        val userId = UUID.fromString(jwt.subject)
        val wait = limits.take(Limit.LEADERBOARD, userId.toString())
        val answer = if (wait == null) board.board(userId) else null
        return when {
            wait != null -> Problems.tooManyTries(wait)
            answer == null -> Problems.signInAgain()
            else -> ResponseEntity.ok(answer)
        }
    }

    private companion object {
        const val PROBLEM = "application/problem+json"
    }
}
