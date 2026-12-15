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
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.util.UUID

@RestController
@RequestMapping("/sync")
@Tag(name = "Sync")
class SyncController(private val pull: SyncPull, private val push: SyncPush, private val limits: RateLimits) {
    @GetMapping
    @Operation(summary = "The player's changes since a cursor, oldest first, 500 at a time")
    @SecurityRequirement(name = "bearer")
    @ApiResponse(
        responseCode = "200",
        description = "A page of changes, the next cursor, whether more wait, and the player's Lux, rank and streak",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = PullAnswer::class))],
    )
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
        description = "Too many pulls for this account. `Retry-After` says how many seconds to wait.",
        content = [Content(mediaType = PROBLEM, schema = Schema(implementation = ProblemShape::class))],
    )
    fun pull(
        @AuthenticationPrincipal jwt: Jwt,
        @Parameter(description = "The cursor from the last pull. 0 or left out for everything.")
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

    @PostMapping
    @Operation(summary = "Up to 100 changes from the phone, each checked and answered on its own")
    @SecurityRequirement(name = "bearer")
    @ApiResponse(
        responseCode = "200",
        description = "What became of each change. A batch sent again with its key gets the same answer.",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = PushAnswer::class))],
    )
    @ApiResponse(
        responseCode = "400",
        description = "No key, no changes, more than 100, or the key already used for other changes",
        content = [Content(mediaType = PROBLEM, schema = Schema(implementation = ProblemShape::class))],
    )
    @ApiResponse(
        responseCode = "401",
        description = "No access token, or the account is gone",
        content = [Content(mediaType = PROBLEM, schema = Schema(implementation = ProblemShape::class))],
    )
    @ApiResponse(
        responseCode = "413",
        description = "The body is over 64 KiB",
        content = [Content(mediaType = PROBLEM, schema = Schema(implementation = ProblemShape::class))],
    )
    @ApiResponse(
        responseCode = "429",
        description = "Too many pushes for this account. `Retry-After` says how many seconds to wait.",
        content = [Content(mediaType = PROBLEM, schema = Schema(implementation = ProblemShape::class))],
    )
    fun push(@AuthenticationPrincipal jwt: Jwt, @RequestBody request: PushRequest): ResponseEntity<*> {
        val userId = UUID.fromString(jwt.subject)
        val wait = limits.take(Limit.SYNC_PUSH, userId.toString())
        val key = request.key?.let { runCatching { UUID.fromString(it) }.getOrNull() }
        val changes = request.changes
        val problems = buildMap {
            if (key == null) put("key", if (request.key == null) "missing" else "invalid")
            when {
                changes.isNullOrEmpty() -> put("changes", "empty")
                changes.size > PushRules.MAX_CHANGES -> put("changes", "too_many")
            }
        }
        return when {
            wait != null -> Problems.tooManyTries(wait)
            problems.isNotEmpty() -> Problems.invalid(problems)
            else -> when (val pushed = push.push(userId, checkNotNull(key), checkNotNull(changes))) {
                is Pushed.Answered -> ResponseEntity.ok(pushed.answer)
                Pushed.KeyReused -> Problems.invalid(mapOf("key" to "used_for_other_changes"))
                Pushed.AccountGone -> Problems.signInAgain()
            }
        }
    }

    private companion object {
        const val PROBLEM = "application/problem+json"
    }
}
