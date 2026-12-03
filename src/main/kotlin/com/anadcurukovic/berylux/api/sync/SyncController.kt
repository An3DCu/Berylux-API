package com.anadcurukovic.berylux.api.sync

import com.anadcurukovic.berylux.api.security.Limit
import com.anadcurukovic.berylux.api.security.RateLimits
import com.anadcurukovic.berylux.api.web.ProblemShape
import com.anadcurukovic.berylux.api.web.Problems
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.Parameter
import io.swagger.v3.oas.annotations.media.Content
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.responses.ApiResponse
import io.swagger.v3.oas.annotations.security.SecurityRequirement
import io.swagger.v3.oas.annotations.tags.Tag
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.util.UUID

@RestController
@RequestMapping("/sync")
@Tag(name = "Sync")
class SyncController(private val pull: SyncPull, private val limits: RateLimits) {
    @GetMapping
    @Operation(summary = "The player's changes since a cursor, oldest first, 500 at a time")
    @SecurityRequirement(name = "bearer")
    @ApiResponse(responseCode = "200", description = "A page of changes, the next cursor, and whether more wait")
    @ApiResponse(
        responseCode = "400",
        description = "`after` isn't a whole number of 0 or more",
        content = [Content(mediaType = PROBLEM, schema = Schema(implementation = ProblemShape::class))],
    )
    @ApiResponse(
        responseCode = "401",
        description = "No access token",
        content = [Content(mediaType = PROBLEM, schema = Schema(implementation = ProblemShape::class))],
    )
    @ApiResponse(
        responseCode = "429",
        description = "Too many pulls for this account; `Retry-After` says how many seconds to wait",
        content = [Content(mediaType = PROBLEM, schema = Schema(implementation = ProblemShape::class))],
    )
    fun pull(
        @AuthenticationPrincipal jwt: Jwt,
        @Parameter(description = "The cursor from the last pull; 0 or left out for everything")
        @RequestParam(required = false) after: String?,
    ): ResponseEntity<*> {
        val from = after?.toLongOrNull()?.takeIf { it >= 0 } ?: 0L.takeIf { after == null }
        val userId = UUID.fromString(jwt.subject)
        val wait = limits.take(Limit.SYNC_PULL, userId.toString())
        return when {
            from == null -> Problems.invalid(mapOf("after" to "invalid"))
            wait != null -> Problems.tooManyTries(wait)
            else -> ResponseEntity.ok(pull.page(userId, from))
        }
    }

    private companion object {
        const val PROBLEM = "application/problem+json"
    }
}
