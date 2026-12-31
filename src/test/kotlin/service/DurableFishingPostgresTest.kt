package service

import db.Catches
import db.DB
import db.Users
import org.jetbrains.exposed.sql.*
import org.jetbrains.exposed.sql.transactions.transaction
import org.junit.Assume.assumeTrue
import support.testEnv
import java.time.Instant
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.*

class DurableFishingPostgresTest {
    @Test
    fun `a lost finish reply and process restart replay one settled catch`() {
        val jdbc = System.getenv("RIV58_TEST_JDBC").orEmpty()
        assumeTrue("requires fresh local PostgreSQL QA database", jdbc.isNotBlank())
        require(Regex("jdbc:postgresql://127\\.0\\.0\\.1:[0-9]+/rk_riv58_qa").matches(jdbc))
        val env = testEnv("riv58-durable").copy(
            dbUrl = jdbc, dbUser = "rkqa", dbPass = checkNotNull(System.getenv("RIV58_TEST_PASSWORD")),
            dbMaxPoolSize = 8,
        )
        DB.init(env)
        val executor = Executors.newFixedThreadPool(6)
        try {
            var fishing = FishingService()
            var sessions = DurableFishingService(fishing)
            val user = fishing.ensureUserByTgId(8_437_601L)
            val other = fishing.ensureUserByTgId(8_437_602L)
            val beforeLures = fishing.listLures(user).sumOf { it.qty }
            val beforeCoins = transaction {
                Users.update({ Users.id eq user }) { it[autoFishUntil] = Instant.now().plusSeconds(600) }
                Users.select { Users.id eq user }.single()[Users.coins]
            }
            val operation = UUID.randomUUID()
            val issued = Instant.now().toEpochMilli()
            val start = sessions.start(user, operation, issued, true)
            val castId = UUID.fromString(start.castId)
            assertEquals(start, sessions.start(user, operation, issued, true))
            assertEquals(beforeLures - 1, fishing.listLures(user).sumOf { it.qty })
            assertFailsWith<DurableFishingService.Conflict> { sessions.start(user, operation, issued, false) }
            assertFailsWith<DurableFishingService.Missing> { sessions.state(other, castId) }
            assertEquals("waiting", sessions.state(user, castId).phase)
            fishing.resetCasting(user) // a legacy bot error cannot reset this session
            assertFailsWith<IllegalArgumentException> { fishing.hook(user, 9, 0.2) }
            // The visible start was accepted. Restart while waiting, then hook.
            DB.close()
            DB.init(env)
            fishing = FishingService()
            sessions = DurableFishingService(fishing)
            fishing.restoreCastingLuresOnStartup()
            assertEquals("waiting", sessions.state(user, castId).phase)
            val hook = sessions.hook(user, castId, 9, 0.2)
            assertTrue(hook.success)
            assertEquals(hook, sessions.hook(user, castId, 9, 0.2))
            assertFailsWith<DurableFishingService.Conflict> { sessions.hook(user, castId, 10, 0.2) }
            assertEquals("hooked", sessions.state(user, castId).phase)
            assertEquals(hook, sessions.state(user, castId).hook)
            val nextOperation = UUID.randomUUID()
            val nextIssued = Instant.now().toEpochMilli()
            val occupied = assertFailsWith<DurableFishingService.Conflict> {
                sessions.start(user, nextOperation, nextIssued, true)
            }
            assertEquals("cast_in_progress", occupied.code)
            assertTrue(requireNotNull(occupied.retryAfterSeconds) in 1L..120L)
            assertEquals(beforeLures - 1, fishing.listLures(user).sumOf { it.qty })
            class SimulatedRollback : RuntimeException()
            assertFailsWith<SimulatedRollback> {
                transaction {
                    assertTrue(sessions.finish(user, castId, 9, 0.2, true).caught)
                    throw SimulatedRollback()
                }
            }
            assertEquals("hooked", sessions.state(user, castId).phase)
            transaction {
                assertEquals(0L, Catches.select { Catches.userId eq user }.count())
                assertEquals(beforeCoins, Users.select { Users.id eq user }.single()[Users.coins])
            }
            // Treat all six replies as lost; the result must exist durably.
            val barrier = CyclicBarrier(6)
            val race = (1..6).map {
                executor.submit(Callable {
                    barrier.await(10, TimeUnit.SECONDS)
                    sessions.finish(user, castId, 9, 0.2, true)
                })
            }.map { it.get(20, TimeUnit.SECONDS) }
            assertTrue(race.all { it.caught && it == race.first() })
            DB.close()
            DB.init(env)
            fishing = FishingService()
            sessions = DurableFishingService(fishing)
            fishing.restoreCastingLuresOnStartup()
            val final = sessions.state(user, castId)
            assertEquals("finalized", final.phase)
            assertEquals(race.first(), final.result)
            assertEquals(race.first(), sessions.finish(user, castId, 9, 0.2, true))
            assertFailsWith<DurableFishingService.Conflict> { sessions.finish(user, castId, 9, 0.2, false) }
            assertFailsWith<DurableFishingService.Missing> { sessions.finish(other, castId, 9, 0.2, true) }
            assertEquals(beforeLures - 1, fishing.listLures(user).sumOf { it.qty })
            transaction {
                assertEquals(1L, Catches.select { Catches.userId eq user }.count())
                // A single catch can also complete a quest. Each reward must be paid exactly once.
                val result = race.first()
                val earned = result.coins.toLong() + result.questUpdates.sumOf { it.rewardCoins.toLong() }
                assertEquals(beforeCoins + earned, Users.select { Users.id eq user }.single()[Users.coins])
            }
            val next = sessions.start(user, nextOperation, nextIssued, true)
            assertNotEquals(start.castId, next.castId)
            assertEquals(next, sessions.start(user, nextOperation, nextIssued, true))
            assertEquals(beforeLures - 2, fishing.listLures(user).sumOf { it.qty })
        } finally {
            executor.shutdownNow()
            DB.close()
        }
    }
}
