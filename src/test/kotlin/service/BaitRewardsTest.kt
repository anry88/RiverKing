package service

import db.*
import kotlinx.coroutines.runBlocking
import org.jetbrains.exposed.sql.*
import org.jetbrains.exposed.sql.transactions.transaction
import support.BaitTestDatabase
import support.testEnv
import java.time.*
import kotlin.test.*

class BaitRewardsTest {
    @get:org.junit.Rule val database = BaitTestDatabase()
    private val env by lazy { database.configure(testEnv("bait-rewards").copy(baitFishingEnabled = true)) }
    private val day = LocalDate.of(2026, 12, 10)
    private fun fishing(date: LocalDate = day) =
        FishingService(Clock.fixed(date.atTime(12, 0).toInstant(ZoneOffset.UTC), ZoneOffset.UTC))

    @AfterTest fun close() = DB.close()

    private fun stock(uid: Long) = transaction {
        (InventoryLures innerJoin Lures).selectAll().where { InventoryLures.userId eq uid }
            .associate { (it[Lures.code] ?: it[Lures.name]) to it[InventoryLures.qty] }
    }

    @Test fun dailyMatchesBothSchedulesAndUsesCatalogRowsForAllBotProfiles() {
        DB.init(env)
        val game = fishing()
        val bots = GameplayBotAccounts.provision(game)
        assertEquals(50, bots.distinct().size)
        for (uid in bots) {
            assertEquals(mapOf("sweet_corn" to 10, "earthworm" to 5), stock(uid))
            assertEquals(1, game.giveDailyBaits(uid)?.third)
            assertEquals(mapOf("sweet_corn" to 18, "earthworm" to 9), stock(uid))
        }
        for (salt in listOf(false, true)) {
            val uid = game.createUser()
            if (salt) transaction { Users.update({ Users.id eq uid }) { it[totalCaughtKg] = 1_000_000.0 } }
            val schedule = game.dailyRewardSchedule(uid)
            assertEquals(7, schedule.size)
            assertEquals(if (salt) 8 else 4, schedule.last().size)
            val expected = stock(uid).toMutableMap()
            for (i in 0..7) {
                val service = fishing(day.plusDays(i.toLong()))
                for (item in schedule[minOf(i, 6)]) {
                    val code = BaitCatalog.seed.baits.single { it.ru.name == item.name }.code
                    expected[code] = expected.getOrDefault(code, 0) + item.qty
                }
                assertEquals(i + 1, service.giveDailyBaits(uid)?.third)
                assertNull(service.giveDailyBaits(uid))
                assertEquals(expected, stock(uid))
            }
        }
    }

    @Test fun existingPackageIdsKeepPricesCountsDiscountsAndPendingRewards() {
        DB.init(env.copy(baitFishingEnabled = false))
        val game = fishing()
        val uid = game.createUser()
        val before = stock(uid)
        val old = game.listShop("ru").flatMap { it.packs }.associate { it.id to requireNotNull(game.findPack(it.id)) }
        game.setDiscount("fresh_boost_s", 25, day, day.plusDays(1))
        transaction {
            ReferralRewards.insert {
                it[userId] = uid
                it[packageId] = "fresh_boost_s"
                it[qty] = 1
            }
        }
        DB.init(env)
        assertEquals(before, stock(uid))
        val packs = game.listShop("en").flatMap { it.packs }.associateBy { it.id }
        assertEquals(old.keys, packs.keys)
        assertEquals("Boilies and Minnows S", packs.getValue("fresh_boost_s").name)
        assertEquals("Гребешок и кальмар L", game.findPack("salt_boost_l")?.name)
        assertEquals(25, packs.getValue("fresh_boost_s").price)
        assertEquals(35, packs.getValue("fresh_boost_s").originalPrice)
        ReferralService.claimAllRewards(uid, game)
        ReferralService.claimAllRewards(uid, game)
        val expected = before + mapOf("fish_boilies" to 5, "live_minnow" to 5)
        assertEquals(expected, stock(uid))
        val total = expected.toMutableMap()
        for ((id, previous) in old) {
            val current = requireNotNull(game.findPack(id))
            assertEquals(previous.price, current.price)
            assertEquals(previous.coinPrice, current.coinPrice)
            if (previous.items.isEmpty()) continue
            val shown = packs.getValue(id)
            val contents = previous.items.map { (name, qty) ->
                val code = BaitResolver.legacy.getValue(name)
                total[code] = total.getOrDefault(code, 0) + qty
                BaitCatalog.seed.baits.single { it.code == code }.en.name to qty
            }
            assertEquals(contents, shown.items)
            assertTrue(contents.all { (name, qty) -> "$name × $qty" in shown.desc })
            game.buyPackage(uid, id)
            assertEquals(total, stock(uid))
        }
        assertFails { game.buyPackage(uid, "unknown_offer") }
        assertEquals(total, stock(uid))
    }

    @Test fun verifiedPlayGrantAndReferralUseNewInventoryOnce() = runBlocking {
        DB.init(env)
        val game = fishing()
        val ref = game.createUser()
        val uid = game.createUser()
        transaction { Users.update({ Users.id eq uid }) { it[referredBy] = ref } }
        val play = PlayPurchaseService(game, object : PlayPurchaseVerifier {
            override suspend fun verifyPurchase(purchaseToken: String) = PlayPurchaseVerificationResult.Purchased(
                VerifiedPlayPurchase(listOf(VerifiedPlayLineItem(purchaseToken, 1, null, null)),
                    "test-$purchaseToken", uid.toString(), null, true)
            )
        })
        for (id in listOf("salt_boost_s", "autofish")) {
            assertIs<PlayPurchaseService.CompletionResult.Success>(play.completePurchase(uid, id, id))
            assertIs<PlayPurchaseService.CompletionResult.Duplicate>(play.completePurchase(uid, id, id))
        }
        assertEquals(4, stock(uid)["scallop_meat"])
        assertEquals(6, stock(uid)["squid_strips"])
        assertEquals(3, ReferralService.pendingRewards(ref).size)
        ReferralService.claimAllRewards(ref, game)
        assertEquals(1, stock(ref)["scallop_meat"])
        assertEquals(2, stock(ref)["squid_strips"])
        transaction {
            assertEquals(2L, Payments.selectAll().count())
            assertTrue(Users.selectAll().all { it[Users.autoFishUntil] != null })
        }
    }
}
