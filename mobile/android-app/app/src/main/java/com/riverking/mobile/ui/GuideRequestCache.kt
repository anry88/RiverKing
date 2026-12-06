package com.riverking.mobile.ui

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/**
 * Per player and language. Catalog and ratings share the same response, while
 * achievements and quests can continue refreshing independently of this cache.
 */
internal class GuideRequestCache<T>(
    private val scope: CoroutineScope,
    private val fetch: suspend () -> T,
    private val maxAge: Duration = 1.minutes,
    private val markNow: () -> TimeMark = { TimeSource.Monotonic.markNow() },
) {
    private data class Entry<T>(val value: T, val savedAt: TimeMark)

    private val lock = Any()
    private var cached: Entry<T>? = null
    private var inFlight: Deferred<Result<T>>? = null

    suspend fun load(): T {
        val request = synchronized(lock) {
            cached?.takeIf { it.savedAt.elapsedNow() < maxAge }?.let { return it.value }
            inFlight ?: scope.async(start = CoroutineStart.LAZY) {
                try {
                    val value = fetch()
                    synchronized(lock) { cached = Entry(value, markNow()) }
                    Result.success(value)
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    Result.failure(error)
                } finally {
                    synchronized(lock) { inFlight = null }
                }
            }.also { inFlight = it }
        }
        return request.await().getOrThrow()
    }
}
