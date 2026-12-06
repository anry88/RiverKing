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
    submit: suspend (Command) -> Result,
): Result {
    var failures = 0
    var recovering = false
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
