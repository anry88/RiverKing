package com.riverking.mobile.ui

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TestTimeSource

class GuideRequestCacheTest {
    @Test
    fun `catalog ratings and repeated warmup make one network request`() = runBlocking {
        var calls = 0
        val response = CompletableDeferred<String>()
        val cache = GuideRequestCache(this, { calls++; response.await() })
        val catalog = async(start = CoroutineStart.UNDISPATCHED) { cache.load() }
        val ratings = async(start = CoroutineStart.UNDISPATCHED) { cache.load() }

        response.complete("fish")
        assertEquals("fish", catalog.await())
        assertEquals("fish", ratings.await())
        assertEquals("fish", cache.load())
        assertEquals(1, calls)
    }

    @Test
    fun `concurrent failure is shared and does not poison later load`() = runBlocking {
        var calls = 0
        val response = CompletableDeferred<Unit>()
        val cache = GuideRequestCache(this, {
            if (++calls == 1) {
                response.await()
                error("test network failure")
            }
            "retry succeeded"
        })
        val catalog = async(start = CoroutineStart.UNDISPATCHED) { runCatching { cache.load() } }
        val ratings = async(start = CoroutineStart.UNDISPATCHED) { runCatching { cache.load() } }

        response.complete(Unit)
        assertEquals("test network failure", catalog.await().exceptionOrNull()?.message)
        assertEquals("test network failure", ratings.await().exceptionOrNull()?.message)
        assertEquals(1, calls)
        assertEquals("retry succeeded", cache.load())
        assertEquals(2, calls)
    }

    @Test
    fun `cache expires and different player or language scope does not reuse it`() = runBlocking {
        var calls = 0
        val clock = TestTimeSource()
        val cache = GuideRequestCache(this, { ++calls }, markNow = clock::markNow)
        assertEquals(1, cache.load())
        clock += 59.seconds
        assertEquals(1, cache.load())
        clock += 1.seconds
        assertEquals(2, cache.load())

        val newAccountOrLanguage = GuideRequestCache(this, { ++calls }, maxAge = 1.minutes)
        assertEquals(3, newAccountOrLanguage.load())
    }
}
