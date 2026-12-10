package com.riverking.mobile.ui

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive

/** Call only for a v2 command already bound to a stable operation/cast ID. */
internal suspend fun <Command, Result> repeatFishingCommand(
    command: Command,
    isTransient: (Exception) -> Boolean,
    onRecovery: (Boolean) -> Unit,
    pause: suspend (Long) -> Unit = { delay(it) },
    activeCastDelay: suspend (Exception) -> Long? = { null },
    submit: suspend (Command) -> Result,
): Result {
    var failures = 0
    var recovering = false
    var activeWaitBudgetMs = 125_000L
    try {
        while (true) {
            currentCoroutineContext().ensureActive()
            try {
                val result = submit(command)
                currentCoroutineContext().ensureActive()
                return result
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                val blocked = activeCastDelay(error)
                if (blocked != null) {
                    if (blocked !in 1L..activeWaitBudgetMs) throw error
                    activeWaitBudgetMs -= blocked
                    // The user's new cast has not started. Keep the exact original command
                    // until the server can accept it; never cancel or overwrite an active cast.
                    if (!recovering) {
                        recovering = true
                        onRecovery(true)
                    }
                    pause(blocked)
                    continue
                }
                if (!isTransient(error)) throw error
                currentCoroutineContext().ensureActive()
                if (failures < 3) failures++
                if (failures >= 2 && !recovering) {
                    recovering = true
                    onRecovery(true)
                }
                pause(when (failures) { 1 -> 350L; 2 -> 950L; else -> 15_000L })
            }
        }
    } finally {
        if (recovering) onRecovery(false)
    }
}
