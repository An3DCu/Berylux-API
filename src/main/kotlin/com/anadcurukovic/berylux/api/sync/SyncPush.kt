package com.anadcurukovic.berylux.api.sync

import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import tools.jackson.core.JacksonException
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.security.MessageDigest
import java.time.Clock
import java.time.OffsetDateTime
import java.util.HexFormat
import java.util.UUID

/** How a push ended: answered, its key already used for other changes, or the account gone. */
sealed interface Pushed {
    data class Answered(val answer: PushAnswer) : Pushed

    data object KeyReused : Pushed

    data object AccountGone : Pushed
}

/**
 * Applies a push in one transaction. Each change is checked and answered on its own: a bad one is
 * refused and the good ones are kept. The answer is stored with the batch's key. The same batch
 * sent again gets that answer and changes nothing.
 */
@Service
class SyncPush(
    private val batches: SyncBatches,
    private val writes: SyncWrites,
    private val cases: CaseWrites,
    private val own: OwnChallengeWrites,
    private val mapper: JsonMapper,
    private val clock: Clock,
) {
    /** One change as read: the change, or the field whose type was wrong. */
    private data class ReadChange(val change: PushChange?, val raw: JsonNode?, val wrongField: String?)

    @Transactional
    fun push(userId: UUID, key: UUID, nodes: List<JsonNode?>): Pushed {
        // Two phones of one player push one after the other, never at once.
        if (!writes.lockPlayer(userId)) return Pushed.AccountGone
        val changes = nodes.map(::read)
        val fingerprint = fingerprint(changes)
        val used = batches.claim(userId, key, fingerprint)
        return when {
            used == null -> {
                val answer = PushAnswer(apply(userId, changes))
                batches.answer(userId, key, mapper.writeValueAsString(answer))
                Pushed.Answered(answer)
            }
            used.fingerprint != fingerprint -> Pushed.KeyReused
            else -> Pushed.Answered(mapper.readValue(used.answer, PushAnswer::class.java))
        }
    }

    private fun read(node: JsonNode?): ReadChange {
        if (node == null || node.isNull) return ReadChange(null, null, null)
        return try {
            ReadChange(mapper.treeToValue(node, PushChange::class.java), node, null)
        } catch (e: JacksonException) {
            val field = e.path.mapNotNull { it.propertyName }.joinToString(".").ifEmpty { "change" }
            ReadChange(null, node, field)
        }
    }

    private fun apply(userId: UUID, changes: List<ReadChange>): List<PushResult> {
        val now = OffsetDateTime.now(clock)
        return changes.mapIndexed { index, read ->
            val change = read.change
            val problems = read.wrongField?.let { mapOf(it to "invalid") } ?: PushRules.problems(change, now)
            val written = if (change == null || problems.isNotEmpty()) {
                Written.Refused(problems)
            } else {
                write(userId, change)
            }
            when (written) {
                Written.Changed -> PushResult.changed(index)
                Written.Unchanged -> PushResult.unchanged(index)
                is Written.Refused -> PushResult.refused(index, written.problems)
            }
        }
    }

    private fun write(userId: UUID, change: PushChange): Written = when {
        change.kind == "profile" -> writes.profile(userId, checkNotNull(change.profile))
        change.kind == "case" -> cases.save(userId, checkNotNull(change.case))
        change.deleted -> own.delete(userId, UUID.fromString(change.id))
        change.kind == "ownChallenge" -> own.save(userId, checkNotNull(change.ownChallenge))
        else -> writes.commendation(userId, checkNotNull(change.commendation))
    }

    // The changes as the server read them, written out again: spacing and key order don't count.
    // One that couldn't be read counts as it was sent.
    private fun fingerprint(changes: List<ReadChange>): String {
        val written = changes.map { it.change ?: it.raw }
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(mapper.writeValueAsBytes(written)))
    }
}
