package com.riverking.mobile.ui

import com.riverking.mobile.auth.CastResultDto
import com.riverking.mobile.auth.DurableFishingStateDto
import com.riverking.mobile.auth.PendingFishingFinish
import com.riverking.mobile.auth.StartCastResultDto
import kotlinx.coroutines.delay
import java.util.UUID

internal class MissingDurableCast : IllegalStateException()

internal fun PendingFishingFinish.canRecover(ownerId: Long, now: Long): Boolean =
    this.ownerId == ownerId &&
        savedAt > 0L && savedAt <= now && now - savedAt < 86_400_000L &&
        runCatching { UUID.fromString(castId).toString() == castId }.getOrDefault(false) &&
        command.wait >= 0 && command.reaction >= 0.0 && command.reaction.isFinite()

internal suspend fun recoverFishingFinish(
    pending: PendingFishingFinish,
    ownerId: Long,
    now: Long,
    load: suspend (String) -> DurableFishingStateDto,
    finish: suspend (PendingFishingFinish) -> CastResultDto,
): CastResultDto? {
    if (!pending.canRecover(ownerId, now)) return null
    val saved = load(pending.castId)
    if (saved.castId != pending.castId) return null
    return when (saved.phase) {
        "finalized" -> saved.result
        "hooked" -> finish(pending)
        else -> null
    }
}

/** One in-flight action: check the authoritative receipt after any lost reply. */
internal fun <Command, Result : Any> reconcileFishingCommand(
    castId: String,
    writablePhase: String,
    resolved: (DurableFishingStateDto) -> Result?,
    load: suspend (String) -> DurableFishingStateDto,
    send: suspend (Command) -> Result,
): suspend (Command) -> Result {
    var attempted = false
    return { command ->
        val saved = if (attempted) load(castId) else null
        if (saved != null && saved.castId != castId) throw MissingDurableCast()
        val receipt = saved?.let(resolved)
        if (receipt != null) {
            receipt
        } else {
            if (saved != null && saved.phase != writablePhase) throw MissingDurableCast()
            attempted = true
            send(command)
        }
    }
}

/** Run only the remaining local timer after a reconnect. Never poll the server for a bite. */
internal suspend fun awaitCastSignal(
    plan: StartCastResultDto,
    waitSeconds: Int,
    now: () -> Long = android.os.SystemClock::elapsedRealtime,
    pause: suspend (Long) -> Unit = { delay(it) },
    onRemaining: (Long) -> Unit,
): Boolean {
    val deadline = now() + (plan.remainingMillis ?: waitSeconds * 1_000L)
    while (true) {
        val remaining = (deadline - now()).coerceAtLeast(0L)
        onRemaining(remaining)
        if (remaining == 0L) return plan.hasBite != false
        pause(minOf(100L, remaining))
    }
}
