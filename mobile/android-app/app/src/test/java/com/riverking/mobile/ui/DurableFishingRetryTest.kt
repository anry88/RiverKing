package com.riverking.mobile.ui

import com.riverking.mobile.auth.CastRequestDto
import com.riverking.mobile.auth.DurableStartRequestDto
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class DurableFishingRetryTest {
    @Test
    fun `short outage retries original start quietly with stable key and timestamp`() = runBlocking {
        val command = DurableStartRequestDto("350855af-6f0b-4886-8498-f898e5d67fb6", 1752200000000)
        val attempts = mutableListOf<DurableStartRequestDto>()
        val indicator = mutableListOf<Boolean>()
        val delays = mutableListOf<Long>()
        val result = repeatFishingCommand(command, { it is IOException }, { indicator.add(it) }, { delays.add(it) }) {
            attempts += it
            if (attempts.size == 1) throw IOException("simulated loss")
            "same server cast"
        }
        assertEquals("same server cast", result)
        assertEquals(listOf(350L), delays)
        assertEquals(2, attempts.size)
        assertTrue(attempts.all { it === command })
        assertTrue(indicator.isEmpty())
    }

    @Test
    fun `two lost replies keep original finish parameters and only a quiet indicator`() = runBlocking {
        val id = "2f375a44-b498-4a44-bd20-08e9a921c6bc"
        val command = CastRequestDto(8, 0.77, true)
        val attempts = mutableListOf<Pair<String, CastRequestDto>>()
        val indicator = mutableListOf<Boolean>()
        val delays = mutableListOf<Long>()
        val result = repeatFishingCommand(command, { it is IOException }, { indicator.add(it) }, { delays.add(it) }) {
            attempts += id to it
            if (attempts.size < 3) throw IOException("simulated loss")
            911
        }
        assertEquals(911, result)
        assertEquals(listOf(350L, 950L), delays)
        assertEquals(listOf(true, false), indicator)
        assertEquals(3, attempts.size)
        assertTrue(attempts.all { it.first == id && it.second === command })
    }

    @Test
    fun `definitive error and cancellation are never replayed`() = runBlocking {
        for (failure in listOf(IllegalStateException("conflict"), CancellationException())) {
            var attempts = 0
            try {
                repeatFishingCommand("same", { it is IOException }, { fail("unexpected indicator") }, { fail("unexpected delay") }) {
                    attempts++
                    throw failure
                }
            } catch (error: Exception) {
                assertSame(failure, error)
            }
            assertEquals(1, attempts)
        }
    }
}
