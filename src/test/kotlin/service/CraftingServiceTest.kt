package service

import db.*
import org.jetbrains.exposed.sql.*
import org.jetbrains.exposed.sql.transactions.transaction
import support.BaitTestDatabase
import support.testEnv
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.*

class CraftingServiceTest {
    @get:org.junit.Rule val database = BaitTestDatabase()
    private val env by lazy { database.configure(testEnv("crafting").copy(baitFishingEnabled = true)) }
    private val fishing = FishingService()
    private val service = CraftingService()
    private var uid = 0L
    private var lure = 0L

    @BeforeTest fun setup() {
        DB.init(env)
        uid = fishing.createUser(language = "ru")
        lure = lureId("fish_boilies")
    }

    @AfterTest fun close() = DB.close()

    private fun lureId(code: String) = transaction {
        Lures.selectAll().where { Lures.code eq code }.single()[Lures.id].value
    }

    private fun seed(coins: Long, vararg balances: Pair<String, Long>) = transaction {
        Users.update({ Users.id eq uid }) { it[Users.coins] = coins }
        for ((key, value) in balances) {
            KeepnetInventory.insert {
                it[user] = uid
                it[category] = key
                it[units] = value
            }
        }
    }

    @Test fun `keepnet counts whole fish and only the workshop uses conversion and change`() {
        seed(18L, "fresh_peaceful_medium" to 2L, "fresh_peaceful_large" to 30L)
        val book = FishingBook(fishing, service)
        fun stock() = book.page(uid, "keep").rows.associateBy { it.image }
        val medium = "keepnet/fresh_peaceful_medium"
        val large = "keepnet/fresh_peaceful_large"
        assertEquals("Средняя 1", stock().getValue(medium).label)
        assertEquals("Крупная 10", stock().getValue(large).label)
        val plan = book.page(uid, "r.$lure")
        assertTrue(plan.intro.contains("Средняя = 2"))
        assertTrue(plan.rows.single { it.image == medium }.label.endsWith("−1 шт."))
        val debit = plan.rows.single { it.image == large }
        assertTrue(debit.label.endsWith("−3 шт."))
        assertEquals("Останется для следующего крафта — 1 ед.", debit.detail)
        service.execute(uid, request())
        assertEquals("Средняя 0", stock().getValue(medium).label)
        assertEquals("Крупная 7", stock().getValue(large).label)
        val next = book.page(uid, "r.$lure").rows.single { it.image == large }
        assertEquals("Из остатков — 1 ед.", next.detail)
        service.execute(uid, request())
        assertEquals("Крупная 4", stock().getValue(large).label)
    }

    private fun request(n: Int = 1) = CraftingService.Request(BaitCatalog.VERSION, lure, n, UUID.randomUUID().toString())
    private fun lures() = transaction {
        InventoryLures.selectAll().where { InventoryLures.userId eq uid }
            .associate { it[InventoryLures.lureId].value to it[InventoryLures.qty] }
    }
    private fun coins() = transaction { Users.selectAll().where { Users.id eq uid }.single()[Users.coins] }
    private fun reject(code: String, request: CraftingService.Request) =
        assertEquals(code, assertFailsWith<CraftingService.Rejected> { service.execute(uid, request) }.code)

    @Test fun savesOneSmallFishInsteadOfSplittingAMedium() {
        seed(6, "fresh_peaceful_small" to 9L, "fresh_peaceful_medium" to 2L)
        val cmd = request()
        val plan = service.preview(uid, cmd)
        assertEquals(mapOf("fresh_peaceful_small" to 8L, "fresh_peaceful_medium" to 2L), plan.inputs)
        val rows = FishingBook(fishing, service).page(uid, "r.$lure").rows
        assertTrue(rows.all { it.detail.isBlank() })
        assertEquals(plan.inputs, service.execute(uid, cmd).inputs)
        val left = transaction { KeepnetService.inventoryTx(uid).categories }
        assertEquals(1L, left.single { it.category == "fresh_peaceful_small" }.fishCount)
        assertTrue(left.all { it.remainder == 0L })
    }

    @Test fun usesBothGroupsLeftoversBeforeWholeFishAndKeepsOtherWater() {
        seed(6, "fresh_peaceful_small" to 10L, "fresh_peaceful_medium" to 1L,
            "fresh_predator_large" to 2L, "salt_predator_large" to 2L)
        val recipe = service.workshop(uid).recipes.single { it.batch.lureId == lure }
        val cmd = request()
        assertEquals(recipe.batch, service.preview(uid, cmd))
        assertEquals(mapOf("fresh_peaceful_small" to 7L, "fresh_peaceful_medium" to 1L,
            "fresh_predator_large" to 2L), recipe.batch.inputs)
        val card = FishingBook(fishing, service).page(uid, "r.$lure")
        assertEquals(listOf("Из остатков — 1 ед.", "Из остатков — 2 ед."), card.rows.map { it.detail }.filter { it.isNotBlank() })
        assertEquals(recipe.batch.inputs, service.execute(uid, cmd).inputs)
        val left = transaction { KeepnetService.inventoryTx(uid).categories }
        assertEquals(2L, left.single { it.category == "salt_predator_large" }.remainder)
        assertTrue(left.filter { it.water == "fresh" }.all { it.remainder == 0L })
    }

    @Test fun canExceedGroupMinimumToAvoidSplittingFish() {
        seed(6, "fresh_peaceful_medium" to 10L, "fresh_predator_large" to 6L)
        assertEquals(mapOf("fresh_peaceful_medium" to 10L), service.execute(uid, request()).inputs)
    }

    @Test fun batchWithoutBasicBaitHasExactReceiptAndSurvivesRestart() {
        val other = lureId("live_minnow")
        transaction { InventoryLures.deleteAll() }
        fishing.addLures(uid, listOf(other to 7))
        seed(12, "fresh_peaceful_small" to 5L, "fresh_peaceful_large" to 15L,
            "fresh_predator_medium" to 12L, "salt_predator_large" to 40L)
        val cmd = request(2)
        val quote = service.preview(uid, cmd)
        assertEquals(2, quote.availableBatches)
        assertEquals(6L, quote.quantity)
        assertEquals(12L, quote.coins)
        assertEquals(20L, quote.units)
        assertEquals(12L, quote.minimum)
        assertEquals(mapOf("fresh_peaceful_small" to 3L, "fresh_peaceful_large" to 9L,
            "fresh_predator_medium" to 8L), quote.inputs)
        assertEquals(12L, coins())
        assertEquals(mapOf(other to 7), lures())
        assertTrue(transaction { BaitCraftLog.selectAll().empty() })
        class Rollback : RuntimeException()
        assertFailsWith<Rollback> { transaction { service.execute(uid, cmd); throw Rollback() } }
        assertEquals(quote, service.preview(uid, cmd))
        val receipt = service.execute(uid, cmd)
        assertEquals(quote.inputs, receipt.inputs)
        assertEquals(6, receipt.quantity)
        assertEquals(0L, coins())
        assertEquals(mapOf(other to 7, lure to 6), lures())
        DB.init(env)
        assertEquals(receipt, service.execute(uid, cmd))
        reject("operation_conflict", cmd.copy(batches = 1))
        reject("operation_conflict", cmd.copy(lureId = other))
        transaction {
            val amounts = KeepnetService.inventoryTx(uid).categories.associate { it.category to it.units }
            assertEquals(2L, amounts["fresh_peaceful_small"])
            assertEquals(6L, amounts["fresh_peaceful_large"])
            assertEquals(4L, amounts["fresh_predator_medium"])
            assertEquals(40L, amounts["salt_predator_large"])
            assertEquals(1L, BaitCraftLog.selectAll().count())
            assertEquals(3L, BaitCraftInputs.selectAll().count())
        }
        AccountDeletionService().deleteAccount(uid)
        transaction {
            assertTrue(BaitCraftLog.selectAll().empty())
            assertTrue(BaitCraftInputs.selectAll().empty())
        }
    }

    @Test fun shortagesStaleVersionAndCapacityCannotConsumeAnything() {
        seed(5, "fresh_peaceful_small" to 4L, "fresh_predator_medium" to 4L, "salt_peaceful_large" to Long.MAX_VALUE)
        val cmd = request()
        val before = lures()
        val q = service.preview(uid, cmd)
        assertEquals(0, q.availableBatches)
        assertEquals(1L, q.missingCoins)
        assertEquals(2L, q.missingGroupUnits)
        assertEquals(2L, q.missingUnits)
        assertTrue(q.inputs.isEmpty())
        reject("insufficient_resources", cmd)
        reject("invalid_request", cmd.copy(batches = 0))
        reject("invalid_request", cmd.copy(batches = -1))
        reject("invalid_request", cmd.copy(operationId = "bad"))
        reject("recipe_changed", cmd.copy(version = 0))
        reject("recipe_not_found", cmd.copy(lureId = lureId("sweet_corn")))
        reject("inventory_full", cmd.copy(batches = Int.MAX_VALUE))
        assertEquals(before, lures())
        assertEquals(5L, coins())
        transaction {
            KeepnetInventory.update { it[units] = Long.MAX_VALUE }
            Users.update { it[coins] = Long.MAX_VALUE }
        }
        fishing.addLures(uid, listOf(lure to Int.MAX_VALUE - 2))
        reject("inventory_full", cmd)
        assertEquals(Long.MAX_VALUE, coins())
        assertEquals(Int.MAX_VALUE - 2, lures()[lure])
        assertTrue(transaction { BaitCraftLog.selectAll().empty() })
    }

    @Test fun concurrentRetriesAndCompetingWalletAndCastCommandsSerialize() {
        org.junit.Assume.assumeTrue(env.dbUrl.startsWith("jdbc:postgresql:"))
        val pool = Executors.newFixedThreadPool(4)
        fun <T> race(n: Int, action: (Int) -> T): List<T> {
            val gate = CyclicBarrier(n)
            return (0 until n).map { i ->
                pool.submit(Callable { gate.await(10, TimeUnit.SECONDS); action(i) })
            }.map { it.get(20, TimeUnit.SECONDS) }
        }
        try {
            seed(372, "fresh_peaceful_medium" to 30L)
            val cmd = request()
            assertEquals(1, race(4) { service.execute(uid, cmd) }.distinct().size)
            assertEquals(3, lures()[lure])
            assertEquals(366L, coins())
            fishing.setLure(uid, lure)
            race(2) { if (it == 0) service.execute(uid, request()) else fishing.startCast(uid) }
            assertEquals(5, lures()[lure])
            assertEquals(360L, coins())
            val winners = race(2) {
                try {
                    if (it == 0) service.execute(uid, request()) else fishing.buyPackageWithCoins(uid, "fresh_topup_s")
                    true
                } catch (e: CraftingService.Rejected) {
                    assertEquals("insufficient_resources", e.code)
                    false
                } catch (_: FishingService.NotEnoughCoinsException) {
                    false
                }
            }
            assertEquals(1, winners.count { it })
            assertEquals(if (winners.first()) 354L else 0L, coins())
            val crafts = if (winners.first()) 3L else 2L
            transaction {
                assertEquals(crafts, BaitCraftLog.selectAll().count())
                assertEquals(30L - 10L * crafts, KeepnetInventory.selectAll().single()[KeepnetInventory.units])
            }
        } finally {
            pool.shutdownNow()
        }
    }
}
