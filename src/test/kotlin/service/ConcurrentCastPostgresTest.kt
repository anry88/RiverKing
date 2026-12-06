package service

import db.DB
import java.util.concurrent.Callable
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Assume.assumeTrue
import support.testEnv

class ConcurrentCastPostgresTest {
    @Test
    fun `concurrent starts for one player consume exactly one lure`() {
        val jdbc = System.getenv("RIV58_TEST_JDBC").orEmpty()
        assumeTrue("requires fresh local PostgreSQL QA database", jdbc.isNotBlank())
        require(Regex("jdbc:postgresql://127\\.0\\.0\\.1:[0-9]+/rk_riv58_qa").matches(jdbc)) {
            "Use only the disposable loopback QA database"
        }
        DB.init(testEnv("riv58-postgres").copy(
            dbUrl = jdbc,
            dbUser = "rkqa",
            dbPass = checkNotNull(System.getenv("RIV58_TEST_PASSWORD")),
            dbMaxPoolSize = 8,
        ))
        val executor = Executors.newFixedThreadPool(8)
        try {
            val game = FishingService()
            repeat(8) { attempt ->
                val user = game.ensureUserByTgId(8_001_000L + attempt)
                val before = game.listLures(user).sumOf { it.qty }
                assertTrue(before >= 2)
                val barrier = CyclicBarrier(8)
                val results = (1..8).map {
                    executor.submit(Callable {
                        barrier.await(10, TimeUnit.SECONDS)
                        runCatching { game.startCast(user) }
                    })
                }.map { it.get(20, TimeUnit.SECONDS) }
                assertEquals(1, results.count { it.isSuccess }, "burst $attempt")
                assertTrue(results.filter { it.isFailure }.all { it.exceptionOrNull()?.message == "casting" })
                assertEquals(before - 1, game.listLures(user).sumOf { it.qty }, "burst $attempt")
            }
        } finally {
            executor.shutdownNow()
            DB.close()
        }
    }
}
