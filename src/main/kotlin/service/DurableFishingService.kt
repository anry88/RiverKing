package service

import db.BaitActiveCasts
import db.DurableFishingCasts
import db.PendingCatches
import db.Users
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.jetbrains.exposed.sql.*
import org.jetbrains.exposed.sql.SqlExpressionBuilder.less
import org.jetbrains.exposed.sql.transactions.transaction
import java.security.MessageDigest
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.UUID

/** Transactional receipts for opt-in clients; no new gameplay probabilities or outcomes. */
internal class DurableFishingService(
    private val fishing: FishingService,
    private val clock: Clock = Clock.systemUTC(),
) {
    companion object {
        val ACTIVE_WINDOW: Duration = Duration.ofMinutes(2)
        private val START_WINDOW: Duration = Duration.ofMinutes(5)
        private val FUTURE_CLOCK_SKEW: Duration = Duration.ofMinutes(2)
        private val RECEIPT_WINDOW: Duration = Duration.ofHours(24)
        private val json = Json { ignoreUnknownKeys = true }
    }

    class Conflict(val code: String, val retryAfterSeconds: Long? = null) : RuntimeException(code)
    class Missing : RuntimeException()

    @Serializable
    data class Start(val castId: String, val result: FishingService.StartCastResult)

    @Serializable
    data class State(
        val castId: String,
        val phase: String,
        val hook: FishingService.HookResultDTO? = null,
        val result: FishingService.CastResultDTO? = null,
        val plan: FishingService.StartCastResult? = null,
    )

    private fun replayStart(user: ResultRow, receipt: ResultRow): FishingService.StartCastResult {
        val start = json.decodeFromString(FishingService.StartCastResult.serializer(), receipt[DurableFishingCasts.startJson])
        if (start.hasBite == null) return start
        val plan = fishing.activePlanTx(user)?.takeIf { it[BaitActiveCasts.castId] == receipt[DurableFishingCasts.castId] }
        return start.copy(remainingMillis = plan?.let { fishing.planTiming(it).second } ?: 0L)
    }

    fun start(userId: Long, operation: UUID, issuedAtMs: Long, artHint: Boolean, autoCast: Boolean = false): Start = transaction {
        val active = lockUser(userId)
        val now = clock.instant()
        // Preserve the existing fingerprint for clients without the optional auto-cast flag.
        val fingerprint = hash("$issuedAtMs:$artHint" + if (autoCast) ":auto" else "")
        val existing = DurableFishingCasts.select {
            (DurableFishingCasts.userId eq userId) and (DurableFishingCasts.operationKey eq operation)
        }.singleOrNull()
        if (existing != null) {
            requireRetained(existing, now)
            if (existing[DurableFishingCasts.startFingerprint] != fingerprint) throw Conflict("command_mismatch")
            fishing.settleEmptyTx(active)
            return@transaction Start(existing[DurableFishingCasts.castId].toString(), replayStart(active, existing))
        }
        val issued = Instant.ofEpochMilli(issuedAtMs)
        if (issued.isBefore(now.minus(START_WINDOW)) || issued.isAfter(now.plus(FUTURE_CLOCK_SKEW))) {
            throw Conflict("stale_command")
        }
        if (active[Users.isCasting]) {
            if (!fishing.resetStaleCasting(userId)) {
                val empty = fishing.activePlanTx(active)?.takeIf { it[BaitActiveCasts.biteAt] == null }
                if (empty != null) {
                    val ms = fishing.planTiming(empty).second
                    throw Conflict("cast_in_progress", ((ms + 999) / 1000).coerceAtLeast(1L))
                }
                val pendingAt = PendingCatches.select { PendingCatches.userId eq userId }
                    .singleOrNull()?.get(PendingCatches.createdAt)
                val touchedAt = pendingAt ?: active[Users.lastCastAt] ?: now
                val deadline = touchedAt.plus(FishingService.castingStaleWindow(active[Users.activeFishingCastId] != null))
                val remainingMs = Duration.between(now, deadline).toMillis().coerceAtLeast(1L)
                throw Conflict("cast_in_progress", (remainingMs + 999L) / 1000L)
            }
        }
        val castId = UUID.randomUUID()
        val result = fishing.startCastWithId(userId, artHint, castId, autoCast)
        DurableFishingCasts.insert {
            it[DurableFishingCasts.castId] = castId
            it[DurableFishingCasts.userId] = userId
            it[operationKey] = operation
            it[startFingerprint] = fingerprint
            it[startJson] = json.encodeToString(FishingService.StartCastResult.serializer(), result)
            it[startedAt] = now
            it[updatedAt] = now
        }
        Start(castId.toString(), result)
    }

    fun hook(userId: Long, castId: UUID, wait: Int, reaction: Double): FishingService.HookResultDTO = transaction {
        val user = lockUser(userId)
        val current = row(userId, castId)
        val fingerprint = hash("$wait:$reaction")
        if (current[DurableFishingCasts.finalJson] != null && current[DurableFishingCasts.hookJson] == null) {
            val terminal = json.decodeFromString(FishingService.CastResultDTO.serializer(), current[DurableFishingCasts.finalJson]!!)
            return@transaction FishingService.HookResultDTO(false, terminal.autoFish, outcome = terminal.outcome)
        }
        current[DurableFishingCasts.hookJson]?.let {
            if (current[DurableFishingCasts.hookFingerprint] != fingerprint) throw Conflict("command_mismatch")
            return@transaction json.decodeFromString(FishingService.HookResultDTO.serializer(), it)
        }
        checkActive(user, current)
        val result = fishing.hook(userId, wait, reaction, applyBeginnerProtection = false, castId = castId)
        DurableFishingCasts.update({ DurableFishingCasts.castId eq castId }) {
            it[hookFingerprint] = fingerprint
            it[hookJson] = json.encodeToString(FishingService.HookResultDTO.serializer(), result)
            it[updatedAt] = clock.instant()
        }
        result
    }

    fun finish(userId: Long, castId: UUID, wait: Int, reaction: Double, success: Boolean): FishingService.CastResultDTO = transaction {
        val user = lockUser(userId)
        val current = row(userId, castId)
        val fingerprint = hash("$wait:$reaction:$success")
        current[DurableFishingCasts.finalJson]?.let {
            if (current[DurableFishingCasts.finalFingerprint] != null && current[DurableFishingCasts.finalFingerprint] != fingerprint) throw Conflict("command_mismatch")
            return@transaction json.decodeFromString(FishingService.CastResultDTO.serializer(), it)
        }
        if (user[Users.activeFishingCastId] == castId && fishing.settleEmptyTx(user)) {
            return@transaction FishingService.CastResultDTO(false, outcome = "NO_BITE")
        }
        checkActive(user, current)
        val hook = current[DurableFishingCasts.hookJson]?.let { json.decodeFromString(FishingService.HookResultDTO.serializer(), it) }
        if (hook?.success != true) throw Conflict("cast_not_hooked")
        val result = fishing.cast(userId, wait, reaction, success, applyBeginnerProtection = false, castId = castId)
        DurableFishingCasts.update({ DurableFishingCasts.castId eq castId }) {
            it[finalFingerprint] = fingerprint
            it[finalJson] = json.encodeToString(FishingService.CastResultDTO.serializer(), result)
            it[updatedAt] = clock.instant()
        }
        result
    }

    fun state(userId: Long, castId: UUID): State = transaction {
        val user = lockUser(userId)
        val current = row(userId, castId)
        if (user[Users.activeFishingCastId] == castId && fishing.settleEmptyTx(user)) {
            return@transaction State(castId.toString(), "finalized", result = FishingService.CastResultDTO(false, outcome = "NO_BITE"))
        }
        val result = current[DurableFishingCasts.finalJson]?.let { json.decodeFromString(FishingService.CastResultDTO.serializer(), it) }
        val hook = current[DurableFishingCasts.hookJson]?.let { json.decodeFromString(FishingService.HookResultDTO.serializer(), it) }
        val active = user[Users.activeFishingCastId] == castId && user[Users.isCasting] &&
            current[DurableFishingCasts.updatedAt].isAfter(clock.instant().minus(ACTIVE_WINDOW))
        when {
            result != null -> State(castId.toString(), "finalized", result = result)
            hook?.success == false -> State(castId.toString(), "escaped", hook = hook)
            !active -> State(castId.toString(), "expired")
            hook != null -> State(castId.toString(), "hooked", hook = hook)
            else -> State(castId.toString(), "waiting", plan = replayStart(user, current).takeIf { it.hasBite != null })
        }
    }

    fun prune(): Int = transaction {
        DurableFishingCasts.deleteWhere { updatedAt less clock.instant().minus(RECEIPT_WINDOW) }
    }

    private fun lockUser(userId: Long): ResultRow =
        Users.select { Users.id eq userId }.forUpdate().singleOrNull() ?: throw Missing()

    private fun row(userId: Long, castId: UUID): ResultRow = DurableFishingCasts.select {
        (DurableFishingCasts.userId eq userId) and (DurableFishingCasts.castId eq castId)
    }.singleOrNull()?.also { requireRetained(it, clock.instant()) } ?: throw Missing()

    private fun requireRetained(row: ResultRow, now: Instant) {
        if (!row[DurableFishingCasts.updatedAt].isAfter(now.minus(RECEIPT_WINDOW))) throw Missing()
    }

    private fun checkActive(user: ResultRow, row: ResultRow) {
        if (!user[Users.isCasting] || user[Users.activeFishingCastId] != row[DurableFishingCasts.castId] ||
            !row[DurableFishingCasts.updatedAt].isAfter(clock.instant().minus(ACTIVE_WINDOW))
        ) throw Conflict("cast_expired")
    }

    private fun hash(value: String): String = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray()).joinToString("") { "%02x".format(it) }
}
