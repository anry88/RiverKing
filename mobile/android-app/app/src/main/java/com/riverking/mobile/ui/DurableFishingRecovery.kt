package com.riverking.mobile.ui

import com.riverking.mobile.auth.CastResultDto
import com.riverking.mobile.auth.DurableFishingStateDto
import com.riverking.mobile.auth.PendingFishingFinish
import java.util.UUID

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
