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

    @Test fun closedTestAutoFishingRequiresAnUnclaimedEventPrize() {
        DB.init(env.copy(baitTesterIds = setOf(777L, 778L)))
        val game = FishingService()
        val winner = game.ensureUserByTgId(777L)
        val other = game.ensureUserByTgId(778L)
        fun until(uid: Long) = transaction { Users.selectAll().where { Users.id eq uid }.single()[Users.autoFishUntil] }
        val events = SpecialEventService()
        val start = Instant.parse("2026-12-30T00:00:00Z")
        val none = SpecialEventPrizeConfig(0, "[]")
        val fish = transaction { FishDietProfiles.selectAll().first()[FishDietProfiles.fish].value }
        val event = events.createEvent("Остров Херон", "Heron Island", start, start.plusSeconds(345600),
            null, null, listOf(SpecialEventFishSpec(fish, 1.0)), none, none, none)
        fun award(pack: String, count: Int) = events.encodePrizeId(transaction {
            SpecialEventPrizes.insertAndGetId {
                it[eventId] = event
                it[userId] = winner
                it[category] = SpecialEventService.Category.TOTAL_WEIGHT.id
                it[rank] = 1
                it[packageId] = pack
                it[qty] = count
            }.value
        })
        game.buyPackage(winner, "autofish")
        game.buyPackage(winner, "autofish_week")
        val weeks = award("autofish_week", 2)
        assertFails { events.claimPrize(other, weeks, game) }
        assertNull(until(other))
        assertNull(until(winner))
        val zone = ZoneId.systemDefault()
        val before = ZonedDateTime.now(zone)
        events.claimPrize(winner, weeks, game)
        val first = assertNotNull(until(winner))
        assertTrue(first >= before.plusDays(14).toInstant().minusSeconds(1))
        assertTrue(first <= ZonedDateTime.now(zone).plusDays(14).toInstant().plusSeconds(1))
        assertFails { events.claimPrize(winner, weeks, game) }
        assertEquals(first, until(winner))
        events.claimPrize(winner, award("autofish", 1), game)
        assertEquals(first.atZone(zone).plusMonths(1).toInstant(), until(winner))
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

    @Test fun assortmentsKeepIdsPricesVolumesAndUpdateUnclaimedRewards() {
        DB.init(env.copy(baitFishingEnabled = false))
        val game = fishing()
        val uid = game.createUser()
        val before = stock(uid)
        val old = game.listShop("ru").flatMap { it.packs }.associate { it.id to requireNotNull(game.findPack(it.id)) }
        game.setDiscount("fresh_boost_s", 25, day, day.plusDays(1))
        val tournaments = TournamentService()
        val tournament = tournaments.createTournament("Кубок", "Cup", Instant.EPOCH, Instant.EPOCH.plusSeconds(60),
            null, null, "count", 1, """[{"pack":"salt_boost_s"}]""")
        val prizeId = transaction {
            UserPrizes.insertAndGetId {
                it[userId] = uid
                it[tournamentId] = tournament
                it[packageId] = "salt_boost_s"
                it[rank] = 1
            }.value
        }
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
        assertEquals("Freshwater Mix S", packs.getValue("fresh_boost_s").name)
        assertEquals("Морское ассорти L", game.findPack("salt_boost_l")?.name)
        assertEquals(25, packs.getValue("fresh_boost_s").price)
        assertEquals(35, packs.getValue("fresh_boost_s").originalPrice)
        ReferralService.claimAllRewards(uid, game)
        ReferralService.claimAllRewards(uid, game)
        val fresh = mapOf("live_minnow" to 3, "leech" to 2, "halibut_pellets" to 2,
            "krill_boilies" to 2, "crayfish" to 1)
        assertEquals(before + fresh, stock(uid))
        assertEquals("salt_boost_s", tournaments.pendingPrizes(uid).single().packageId)
        tournaments.claimPrize(uid, prizeId, game)
        assertFails { tournaments.claimPrize(uid, prizeId, game) }
        val salt = mapOf("sardine" to 3, "krill" to 2, "crab_meat" to 2,
            "octopus_tentacles" to 2, "scallop_meat" to 1)
        val total = (before + fresh + salt).toMutableMap()
        assertEquals(total, stock(uid))

        val ru = game.listShop("ru").flatMap { it.packs }.associateBy { it.id }
        val allCrafted = mutableSetOf<String>()
        for ((id, previous) in old) {
            val current = requireNotNull(game.findPack(id))
            assertEquals(previous.price, current.price)
            assertEquals(previous.coinPrice, current.coinPrice)
            if (previous.items.isEmpty()) continue
            assertEquals(previous.items.sumOf { it.second }, current.items.sumOf { it.second }, id)
            val contents = current.items.map { (name, qty) ->
                BaitCatalog.seed.baits.single { it.ru.name == name } to qty
            }
            assertEquals(contents.size, contents.distinctBy { it.first.code }.size)
            val basic = contents.filter { it.first.tier == "basic" }.associate { it.first.code to it.second }
            assertEquals(previous.items.filterNot { it.first.endsWith("+") }
                .associate { BaitResolver.legacy.getValue(it.first) to it.second }, basic, id)
            val crafted = contents.filter { it.first.tier == "crafted" }
            if ("_boost_" in id) {
                val counts = crafted.map { it.second }
                assertEquals(mapOf("s" to 5, "m" to 8, "l" to 12).getValue(id.takeLast(1)), counts.size)
                assertEquals(counts.sortedDescending(), counts)
                assertTrue(counts.first() > counts.last() && counts.last() > 0)
                allCrafted += crafted.map { it.first.code }
            } else if (id.startsWith("bundle_")) {
                assertEquals(mapOf("bundle_starter" to 2, "bundle_pro" to 6, "bundle_whale" to 8)
                    .getValue(id), crafted.size)
            }
            val en = packs.getValue(id)
            assertEquals(contents.map { (bait, qty) -> bait.en.name to qty }, en.items)
            assertEquals(current.items, ru.getValue(id).items)
            for (shown in listOf(en, ru.getValue(id))) {
                assertTrue(shown.desc.length <= 255, id)
                assertEquals(shown.items.joinToString(", ") { (name, qty) -> "$name × $qty" }, shown.desc)
            }
            for ((bait, qty) in contents) total[bait.code] = total.getOrDefault(bait.code, 0) + qty
            game.buyPackage(uid, id)
            assertEquals(total, stock(uid), id)
        }
        assertEquals(24, allCrafted.size)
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
        val purchased = mapOf("sardine" to 3, "krill" to 2, "crab_meat" to 2,
            "octopus_tentacles" to 2, "scallop_meat" to 1)
        assertEquals(purchased, stock(uid).filterKeys { it in purchased })
        assertEquals(6, ReferralService.pendingRewards(ref).size)
        ReferralService.claimAllRewards(ref, game)
        assertEquals(purchased.mapValues { 1 }, stock(ref).filterKeys { it in purchased })
        transaction {
            assertEquals(2L, Payments.selectAll().count())
            assertTrue(Users.selectAll().all { it[Users.autoFishUntil] != null })
        }
    }
}
