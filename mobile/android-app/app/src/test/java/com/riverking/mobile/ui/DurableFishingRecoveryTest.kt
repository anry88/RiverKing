package com.riverking.mobile.ui

import com.riverking.mobile.auth.StartCastResultDto
import com.riverking.mobile.auth.CastRequestDto
import com.riverking.mobile.auth.CastResultDto
import com.riverking.mobile.auth.DurableFishingStateDto
import com.riverking.mobile.auth.PendingFishingFinish
import com.riverking.mobile.auth.HookRequestDto
import com.riverking.mobile.auth.HookResultDto
import com.riverking.mobile.auth.MeResponseDto
import java.io.IOException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class DurableFishingRecoveryTest {
    @Test fun `planned bites hold the full countdown for the first second`() {
        assertEquals(5000L, hookTimeLeftMillis(1000L, true))
        assertEquals(4999L, hookTimeLeftMillis(1001L, true))
        assertEquals(1000L, hookTimeLeftMillis(5000L, true))
        assertEquals(0L, hookTimeLeftMillis(6000L, true))
        assertEquals(0L, hookTimeLeftMillis(5000L, false))
    }

    private val castId = "350855af-6f0b-4886-8498-f898e5d67fb6"
    private val pending = PendingFishingFinish(12, castId, CastRequestDto(7, 0.42, true), 1000)
    @Test
    fun `server plan waits for the whole empty cast or the remainder and signals only bites`() = runBlocking {
        val json = Json { ignoreUnknownKeys = true }
        val empty = json.decodeFromString<StartCastResultDto>(
            """{"castId":"$castId","currentLureId":1,"hasBite":false,"waitSeconds":30}""",
        )
        val resumed = json.decodeFromString<DurableFishingStateDto>(
            """{"castId":"$castId","phase":"waiting","plan":{"hasBite":false,"waitSeconds":30,"remainingMillis":1}}""",
        )
        suspend fun checkTimer(plan: StartCastResultDto, duration: Long, expected: Boolean) {
            var now = 0L
            val result = awaitCastSignal(plan, plan.waitSeconds ?: 5, { now }, { now += it }) {
                assertEquals(duration - now, it)
            }
            assertEquals(duration, now)
            assertEquals(expected, result)
        }
        checkTimer(empty, 30000, false)
        checkTimer(requireNotNull(resumed.plan), 1, false)
        checkTimer(empty.copy(hasBite = true, waitSeconds = 21), 21000, true)
        checkTimer(StartCastResultDto(), 5000, true)
    }

    private val savedCatch = CastResultDto(caught = true, coins = 15)

    @Test
    fun `release profile uses recovery capability when the backend supports it`() {
        val json = Json { ignoreUnknownKeys = true }
        val older = json.decodeFromString<MeResponseDto>("""{"id":12,"needsNickname":false}""")
        val current = json.decodeFromString<MeResponseDto>(
            """{"id":12,"needsNickname":false,"capabilities":{"play":true,"recoverFishing":true}}""",
        )
        assertFalse(older.capabilities.recoverFishing)
        assertTrue(current.capabilities.recoverFishing)
    }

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
    @Test
    fun `disconnect after committed hook reads original receipt before starting challenge`() = runBlocking {
        val command = HookRequestDto(7, 0.42)
        val hook = HookResultDto(success = true, autoFish = true)
        val operations = mutableListOf<String>()
        val submit = reconcileFishingCommand<HookRequestDto, HookResultDto>(castId, "waiting", { it.hook },
            load = { id ->
                assertEquals(castId, id)
                operations += "GET"
                DurableFishingStateDto(id, "hooked", hook = hook)
            },
            send = {
                assertEquals(command, it)
                operations += "HOOK"
                throw IOException("lost reply after commit")
            },
        )
        val recovered = repeatFishingCommand(command, { it is IOException }, {}, {}, submit = submit)
        assertSame(hook, recovered)
        assertEquals(listOf("HOOK", "GET"), operations)
    }

    @Test
    fun `disconnect before finishing queries phase and replays exactly the user's command`() = runBlocking {
        val operations = mutableListOf<String>()
        val submit = reconcileFishingCommand<CastRequestDto, CastResultDto>(castId, "hooked", { it.result },
            load = { id ->
                operations += "GET"
                DurableFishingStateDto(id, "hooked")
            },
            send = {
                assertSame(pending.command, it)
                operations += "FINISH"
                if (operations.size == 1) throw IOException("lost before commit")
                savedCatch
            },
        )
        val recovered = repeatFishingCommand(pending.command, { it is IOException }, {}, {}, submit = submit)
        assertSame(savedCatch, recovered)
        assertEquals(listOf("FINISH", "GET", "FINISH"), operations)
    }

    @Test
    fun `committed finish is read once and never posted again on reconnect`() = runBlocking {
        var writes = 0
        val submit = reconcileFishingCommand<CastRequestDto, CastResultDto>(castId, "hooked", { it.result },
            load = { id -> DurableFishingStateDto(id, "finalized", savedCatch) },
            send = {
                writes++
                throw IOException("lost reply after finish")
            },
        )
        assertSame(savedCatch, repeatFishingCommand(pending.command, { it is IOException }, {}, {}, submit = submit))
        assertEquals(1, writes)
    }
}
