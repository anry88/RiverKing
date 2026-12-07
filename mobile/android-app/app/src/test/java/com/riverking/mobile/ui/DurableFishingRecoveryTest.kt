package com.riverking.mobile.ui

import com.riverking.mobile.auth.CastRequestDto
import com.riverking.mobile.auth.CastResultDto
import com.riverking.mobile.auth.DurableFishingStateDto
import com.riverking.mobile.auth.PendingFishingFinish
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class DurableFishingRecoveryTest {
    private val castId = "350855af-6f0b-4886-8498-f898e5d67fb6"
    private val pending = PendingFishingFinish(12, castId, CastRequestDto(7, 0.42, true), 1000)
    private val savedCatch = CastResultDto(caught = true, coins = 15)

    @Test
    fun `finalized is read without replaying finish`() = runBlocking {
        val persisted = Json.encodeToString(PendingFishingFinish.serializer(), pending)
        val afterRestart = Json.decodeFromString(PendingFishingFinish.serializer(), persisted)
        val result = recoverFishingFinish(afterRestart, 12, 2000, load = { id ->
            assertEquals(castId, id)
            Json.parseToJsonElement("""{"castId":"$id","phase":"finalized","result":{"caught":true,"coins":15},"hook":null}""").let {
                Json { ignoreUnknownKeys = true }.decodeFromJsonElement(DurableFishingStateDto.serializer(), it)
            }
        }, finish = { error("Already saved; must never send a finish") })
        assertEquals(savedCatch, result)
    }

    @Test
    fun `only hooked replays the exact saved command after the state check`() = runBlocking {
        val operations = mutableListOf<String>()
        val result = recoverFishingFinish(pending, 12, 2000, load = { id ->
            operations += "GET"
            DurableFishingStateDto(id, "hooked")
        }, finish = { original ->
            operations += "POST"
            assertEquals(pending, original)
            savedCatch
        })
        assertEquals(listOf("GET", "POST"), operations)
        assertSame(savedCatch, result)
    }

    @Test
    fun `foreign and stale records cause no network calls`() = runBlocking {
        listOf(13L to 2000L, 12L to 86_402_000L).forEach { (owner, now) ->
            assertNull(recoverFishingFinish(pending, owner, now,
                load = { error("Unexpected state request") },
                finish = { error("Unexpected finish") }))
        }
    }

    @Test
    fun `expired or mismatched state never triggers finish`() = runBlocking {
        listOf(DurableFishingStateDto(castId, "expired"), DurableFishingStateDto("different", "hooked")).forEach { state ->
            assertNull(recoverFishingFinish(pending, 12, 2000,
                load = { state },
                finish = { error("Unexpected finish") }))
        }
    }
}
