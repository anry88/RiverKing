package service

import app.AuthService
import app.TelegramLinkService
import app.TgWebAppAuth
import db.*
import kotlinx.coroutines.runBlocking
import org.jetbrains.exposed.sql.*
import org.jetbrains.exposed.sql.transactions.transaction
import support.testEnv
import support.BaitTestDatabase
import java.time.*
import java.util.concurrent.Callable
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.UUID
import kotlin.random.Random
import kotlin.test.*

class BaitFishingTest {
    @get:org.junit.Rule val database = BaitTestDatabase()
    private val env by lazy { database.configure(testEnv("bait-plan").copy(baitFishingEnabled = true)) }
    private var elapsed = 0L
    private val clock = object : Clock() {
        override fun instant(): Instant = Instant.parse("2026-11-01T00:00:00Z").plusMillis(elapsed)
        override fun getZone(): ZoneId = ZoneOffset.UTC
        override fun withZone(zone: ZoneId): Clock = fixed(instant(), zone)
    }
    private var roll = 0.999999
    private val fishing = FishingService(clock) {
        object : Random() {
            override fun nextBits(bitCount: Int) = error("unexpected draw")
            override fun nextDouble() = roll
            override fun nextInt(from: Int, until: Int) = 8
        }
    }
    private val api = DurableFishingService(fishing, clock)
    private var uid = 0L

    @BeforeTest fun setup() {
        DB.init(env)
        uid = fishing.createUser(tgId = 123456)
    }

    @AfterTest fun close() = DB.close()

    private fun stock() = transaction { InventoryLures.selectAll().sumOf { it[InventoryLures.qty] } }
    private fun start() = UUID.fromString(api.start(uid, UUID.randomUUID(), clock.millis(), true).castId)
    private fun auto() = transaction {
        Users.update({ Users.id eq uid }) { it[autoFishUntil] = clock.instant().plusSeconds(3600) }
    }

    private fun balances(player: Long = uid) = transaction { KeepnetService.inventoryTx(player).categories }

    private fun assertEmptyKeepnet() = transaction {
        assertTrue(KeepnetCatchCredits.selectAll().empty())
        assertTrue(KeepnetInventory.selectAll().empty())
    }

    private fun assertCredits(count: Int) = transaction {
        val credits = KeepnetCatchCredits.selectAll().toList()
        assertEquals(count, credits.size)
        val catches = Catches.selectAll().associateBy { it[Catches.id] }
        assertEquals(catches.keys, credits.map { it[KeepnetCatchCredits.catchId] }.toSet())
        val expected = mutableMapOf<String, Long>()
        for (credit in credits) {
            val caught = catches.getValue(credit[KeepnetCatchCredits.catchId])
            val category = FishDietProfiles.selectAll().where {
                (FishDietProfiles.fish eq caught[Catches.fishId]) and (FishDietProfiles.version eq BaitCatalog.VERSION)
            }.single()[FishDietProfiles.category]
            val amount = listOf("small", "medium", "large").indexOf(category.substringAfterLast('_')) + 1
            assertEquals(uid, credit[KeepnetCatchCredits.user].value)
            assertEquals(category, credit[KeepnetCatchCredits.category])
            assertEquals(amount, credit[KeepnetCatchCredits.units])
            assertEquals(caught[Catches.createdAt], credit[KeepnetCatchCredits.createdAt])
            expected[category] = expected.getOrDefault(category, 0L) + amount
        }
        val inventory = KeepnetService.inventoryTx(uid).categories
        assertEquals(12, inventory.size)
        assertEquals(expected, inventory.filter { it.units > 0 }.associate { it.category to it.units })
    }

    @Test fun previousAndroidRequiresUpdateOnlyForNewRules() {
        fun mandatory(enabled: Boolean, version: Int) =
            AndroidUpdateService(env.copy(baitFishingEnabled = enabled)).check(version, null, "direct", "ru").mandatory
        assertFalse(mandatory(false, 21))
        assertTrue(mandatory(true, 21))
        assertFalse(mandatory(true, 22))
    }

    @Test fun emptyCastSurvivesRetriesAndRestart() {
        val before = stock()
        val op = UUID.randomUUID()
        val at = clock.millis()
        val cast = api.start(uid, op, at, true)
        assertEquals(false, cast.result.hasBite)
        assertEquals(30, cast.result.waitSeconds)
        assertNull(cast.result.catchArtHint)
        val id = UUID.fromString(cast.castId)
        roll = 0.0
        for (ms in listOf(0L, 5000L, 29999L)) {
            elapsed = ms
            if (ms == 5000L) {
                DB.close()
                DB.init(env)
                fishing.restoreCastingLuresOnStartup()
            }
            fishing.resetCasting(uid)
            fishing.settleDueCasts()
            val state = api.state(uid, id)
            assertEquals("waiting", state.phase)
            assertNull(state.result)
            assertEquals(30000L - ms, state.plan?.remainingMillis)
            assertEquals(cast.castId, api.start(uid, op, at, true).castId)
            assertFailsWith<DurableFishingService.Conflict> { start() }
            assertFailsWith<DurableFishingService.Conflict> { fishing.abandonCast(uid, id) }
            assertFailsWith<DurableFishingService.Conflict> { api.finish(uid, id, 30, 0.0, true) }
            assertEquals("cast_waiting", assertFailsWith<DurableFishingService.Conflict> {
                api.hook(uid, id, 30, 0.0)
            }.code)
            assertEquals(before - 1, stock())
        }
        elapsed = 30000
        assertEquals("NO_BITE", api.state(uid, id).result?.outcome)
        assertEquals("NO_BITE", api.finish(uid, id, 30, 0.0, true).outcome)
        assertEquals("NO_BITE", api.hook(uid, id, 30, 0.0).outcome)
        fishing.settleDueCasts()
        transaction {
            assertTrue(BaitActiveCasts.selectAll().empty())
            assertTrue(PendingCatches.selectAll().empty())
            assertTrue(Catches.selectAll().empty())
            assertFalse(Users.selectAll().single()[Users.isCasting])
        }
        assertEquals(before - 1, stock())
        assertEmptyKeepnet()
        assertNotEquals(id, start())
    }

    @Test fun autoAndBotsCannotSkipOrForceBite() = runBlocking {
        auto()
        val before = stock()
        val id = start()
        elapsed = 30000
        val bot = BotCastService(fishing, { error("client wait") }) {
            assertEquals(30000L, it)
            elapsed += it
            fishing.settleDueCasts()
        }
        assertEquals("NO_BITE", bot.cast(uid).outcome)
        assertEquals("NO_BITE", api.state(uid, id).result?.outcome)
        assertEquals(before - 2, stock())
        assertTrue(transaction { Catches.selectAll().empty() })
    }

    @Test fun simultaneousStartsAndTimeoutsUseOnePostgresReceipt() {
        org.junit.Assume.assumeTrue(env.dbUrl.startsWith("jdbc:postgresql:"))
        val pool = Executors.newFixedThreadPool(4)
        fun <T> race(action: (Int) -> T): List<T> {
            val gate = CyclicBarrier(4)
            return (1..4).map { index ->
                pool.submit(Callable {
                    gate.await(10, TimeUnit.SECONDS)
                    action(index)
                })
            }.map { it.get(30, TimeUnit.SECONDS) }
        }
        try {
            val before = stock()
            val op = UUID.randomUUID()
            val starts = race { api.start(uid, op, clock.millis(), true).castId }
            val id = UUID.fromString(starts.distinct().single())
            assertEquals(before - 1, stock())
            elapsed = 30000
            race { index ->
                when (index) {
                    1 -> fishing.settleDueCasts()
                    2 -> fishing.abandonCast(uid, id)
                    3 -> assertEquals("NO_BITE", api.state(uid, id).result?.outcome)
                    else -> assertEquals("NO_BITE", api.finish(uid, id, 30, 0.0, true).outcome)
                }
            }
            assertEquals(before - 1, stock())
            assertEquals("NO_BITE", api.state(uid, id).result?.outcome)
            assertEmptyKeepnet()
            roll = 0.0
            auto()
            val next = race { runCatching { start() }.getOrNull() }.filterNotNull().single()
            assertEquals(before - 2, stock())
            elapsed += 8000
            assertTrue(api.hook(uid, next, 8, 0.0).success)
            val results = race { api.finish(uid, next, 8, 0.0, true) }
            assertTrue(results.distinct().single().caught)
            assertCredits(1)
        } finally {
            pool.shutdownNow()
        }
    }

    @Test fun ownedRodAppliesToActualFishEvenWhenTheBaitDoesNotMatchItsWater() {
        val (rod, bait) = transaction {
            val rod = Rods.selectAll().where { Rods.code eq "dew" }.single()[Rods.id].value
            InventoryRods.insert {
                it[userId] = uid
                it[rodId] = rod
                it[qty] = 1
            }
            // The old sea lure now resolves to mussel meat. Target a non-predator in fresh water.
            val lure = Lures.selectAll().where { Lures.name eq "Морская мирная" }.single()
            val site = Locations.selectAll().where { Locations.name eq "Пруд" }.single()[Locations.id].value
            val resolver = BaitResolver(listOf(site))
            val rows = resolver.candidates(site, resolver.resolve(lure))
            val chances = BaitResolver.distribution(rows, true, 8)
            roll = 0.0
            val target = chances.entries.first { (id, p) ->
                if (resolver.fish.getValue(id)[Fish.predator]) {
                    roll += p
                    false
                } else true
            }
            roll += target.value / 2
            rod to lure[Lures.id].value
        }
        fishing.addLures(uid, listOf(bait to 1))
        fishing.setLure(uid, bait)
        fishing.setRod(uid, rod)
        start()
        elapsed = 8000
        assertEquals(0.5, fishing.locationEscapeChance(uid).rodBonusMultiplier)
    }

    @Test fun plannedFishAndWeightAreStableAndRewardedOnce() {
        roll = 0.0
        auto()
        val id = start()
        val stored = transaction { BaitActiveCasts.selectAll().single() }
        val plan = assertNotNull(api.state(uid, id).plan)
        assertEquals(true, plan.hasBite)
        assertEquals(8, plan.waitSeconds)
        assertNull(plan.catchArtHint)
        elapsed = 7999
        assertFailsWith<DurableFishingService.Conflict> { api.hook(uid, id, 30, 0.0) }
        elapsed++
        roll = 0.999999
        val hook = api.hook(uid, id, 30, 0.0)
        assertEquals(stored[BaitActiveCasts.fish]?.value, hook.hookedFish?.fishId)
        assertEquals(stored[BaitActiveCasts.weight], hook.hookedFish?.weight)
        assertEquals(8, transaction { PendingCatches.selectAll().single()[PendingCatches.waitSeconds] })
        assertEquals(hook, api.hook(uid, id, 30, 0.0))
        val result = api.finish(uid, id, 30, 0.0, true)
        assertEquals("CAUGHT", result.outcome)
        assertEquals(hook.hookedFish?.fishId, result.catch?.fishId)
        assertEquals(result, api.finish(uid, id, 30, 0.0, true))
        assertEquals(1L, transaction { Catches.selectAll().count() })
        DB.init(env)
        assertEquals(result, api.finish(uid, id, 30, 0.0, true))
        assertFailsWith<DurableFishingService.Conflict> { api.finish(uid, id, 30, 0.0, false) }
        assertCredits(1)
        assertEquals(id, transaction { KeepnetCatchCredits.selectAll().single()[KeepnetCatchCredits.castId] })
    }

    @Test fun manualAndBotCatchesPoolUnitsAndFailedLandingGivesNothing() = runBlocking {
        roll = 0.0
        fun manual(success: Boolean): FishingService.CastResultDTO {
            val id = UUID.fromString(fishing.startCast(uid).castId)
            elapsed += 8000
            assertTrue(fishing.hook(uid, 8, 0.0, castId = id).success)
            return fishing.cast(uid, 8, 0.0, success, applyBeginnerProtection = false, castId = id)
        }
        assertEquals("ESCAPED", manual(false).outcome)
        assertEmptyKeepnet()
        val landed = manual(true)
        assertTrue(landed.caught)
        assertCredits(1)
        val bot = BotCastService(fishing, { error("unexpected delay") }) { elapsed += it }
        val second = bot.cast(uid)
        assertTrue(second.caught)
        assertEquals(landed.catch?.fishId, second.catch?.fishId)
        assertCredits(2)
        assertEquals(1L, transaction { KeepnetInventory.selectAll().count() })
    }

    @Test fun failedCreditRollsBackCatchAndCanBeRetried() {
        roll = 0.0
        auto()
        val id = start()
        elapsed += 8000
        val fish = requireNotNull(api.hook(uid, id, 8, 0.0).hookedFish?.fishId)
        val coinsBefore = transaction {
            val key = FishDietProfiles.selectAll().where { FishDietProfiles.fish eq fish }.single()[FishDietProfiles.category]
            KeepnetInventory.insert {
                it[user] = uid
                it[category] = key
                it[units] = Long.MAX_VALUE
            }
            Users.selectAll().single()[Users.coins]
        }
        assertFailsWith<ArithmeticException> { api.finish(uid, id, 8, 0.0, true) }
        transaction {
            assertTrue(Catches.selectAll().empty())
            assertTrue(KeepnetCatchCredits.selectAll().empty())
            assertEquals(coinsBefore, Users.selectAll().single()[Users.coins])
            assertEquals(Long.MAX_VALUE, KeepnetInventory.selectAll().single()[KeepnetInventory.units])
            KeepnetInventory.update { it[units] = 0L }
        }
        assertTrue(api.finish(uid, id, 8, 0.0, true).caught)
        assertCredits(1)
    }

    @Test fun linkKeepsOwnerAndDeletionCleansUpEvenWithRulesDisabled() {
        val original = uid
        uid = fishing.createUser()
        roll = 0.0
        auto()
        val id = start()
        elapsed += 8000
        assertTrue(api.hook(uid, id, 8, 0.0).success)
        DB.init(env.copy(baitFishingEnabled = false))
        assertTrue(api.finish(uid, id, 8, 0.0, true).caught)
        assertCredits(1)
        val before = balances()
        val links = TelegramLinkService(env, fishing, AuthService(env, fishing, clock), clock)
        fun link(tgId: Long): String {
            val started = links.startTelegramLink(uid)
            return links.completeFromTelegramCommand("link_" + started.sessionToken, TgWebAppAuth.TgUser(tgId)).code
        }
        assertEquals("telegram_already_bound", link(123456))
        assertTrue(balances(original).all { it.units == 0L })
        assertEquals("completed", link(456789))
        assertEquals(uid, fishing.ensureUserByTgId(456789))
        assertEquals(before, balances())
        AccountDeletionService().deleteAccount(uid)
        DB.init(env)
        assertEmptyKeepnet()
        assertEquals(original, transaction { Users.selectAll().single()[Users.id].value })
    }

    @Test fun technicalCancellationRefundsOnceButMissedHookDoesNot() {
        roll = 0.0
        val before = stock()
        val id = start()
        repeat(2) { fishing.cancelFailedPlan(uid, id) }
        assertEquals("CANCELLED", api.state(uid, id).result?.outcome)
        assertEquals(before, stock())
        val other = start()
        elapsed = 8000
        assertEquals("ESCAPED", api.hook(uid, other, 8, 6.0).outcome)
        assertEquals(before - 1, stock())
        assertEmptyKeepnet()
    }

    @Test fun guideExplainsOnlySpecializedRodBonuses() {
        val book = FishingBook(fishing, CraftingService(clock))
        for ((lang, bonus) in listOf("ru" to "Вдвое снижает базовый шанс сорваться", "en" to "Halves the base chance of escape")) {
            fishing.setLanguage(uid, lang)
            val rods = book.page(uid, "rods").rows
            assertFalse(rods.single { it.image == "rods/yellow_rod" }.detail.contains(bonus))
            val specialized = rods.filterNot { it.image == "rods/yellow_rod" }
            assertTrue(specialized.isNotEmpty() && specialized.all { it.detail.lines().last() == bonus })
        }
    }

    @Test fun watersMoveToArchiveAtTheEndAndExcludeFutureEvents() {
        fishing.setLanguage(uid, "ru")
        val book = FishingBook(fishing, CraftingService(clock)) { file -> file?.let { "https://test/event-assets/$it" } }
        val events = SpecialEventService(clock)
        val prizes = SpecialEventPrizeConfig(0, "[]")
        val fishId = fishing.guide("ru").fish.first().id
        val start = clock.instant().plusSeconds(1)
        events.createEvent("Залив", "Bay", start, start.plusSeconds(1), "bay.png", null,
            listOf(SpecialEventFishSpec(fishId, 1.0)), prizes, prizes, prizes)
        val before = book.page(uid, "waters")
        assertEquals(listOf("Текущие", "Архив событий"), before.filters.map { it.label })
        assertTrue(before.rows.none { it.label == "Залив" })
        assertTrue(before.rows.all { it.group == before.filters.first().group })
        elapsed = 1000
        val active = book.page(uid, "waters")
        assertEquals(before.rows.size + 1, active.rows.size)
        assertEquals("Текущие", active.rows.single { it.label == "Залив" }.group)
        assertEquals("https://test/event-assets/bay.png", active.rows.single { it.label == "Залив" }.locationImageUrl)
        elapsed = 2000
        val ended = book.page(uid, "waters")
        assertEquals(before.rows, ended.rows.filter { it.group == "Текущие" })
        assertEquals("https://test/event-assets/bay.png", ended.rows.single { it.label == "Залив" }.locationImageUrl)
        assertEquals("Залив", ended.rows.single { it.group == "Архив событий" }.label)
    }

    @Test fun historicalFishWithoutDietStillHasACatalogCard() {
        fishing.setLanguage(uid, "ru")
        val events = SpecialEventService(clock)
        val prizes = SpecialEventPrizeConfig(0, "[]")
        val common = fishing.guide("ru").fish.first { it.locationIds.isNotEmpty() }
        val event = events.createEvent("Залив", "Bay", clock.instant().minusSeconds(7200),
            clock.instant().minusSeconds(3600), null, null, listOf(SpecialEventFishSpec(common.id, 1.0)),
            prizes, prizes, prizes)
        val old = transaction {
            val species = Fish.insertAndGetId {
                it[name] = "Архивная рыба"
                it[rarity] = "rare"
                it[meanKg] = 1.0
                it[varKg] = 0.1
            }
            SpecialEventFish.insert {
                it[eventId] = event
                it[fishId] = species
                it[weight] = 1.0
            }
            species.value
        }
        val book = FishingBook(fishing, CraftingService(clock))
        val list = book.page(uid, "fish").rows
        assertEquals(listOf("Залив"), list.single { it.target == "f.$old" }.eventWaters)
        assertEquals("Залив", book.page(uid, "f.$old").rows.single().label)
        assertEquals(1, list.count { it.target == "f.${common.id}" })
    }

    @Test fun trophyEventCreditsCraftedCatchButNeverEmptyBasicCast() {
        val trophy = transaction {
            val club = Clubs.insertAndGetId {
                it[name] = "Bait Club"
                it[presidentId] = uid
                it[createdAt] = clock.instant()
            }
            ClubMembers.insert {
                it[clubId] = club
                it[userId] = uid
                it[role] = ClubService.ROLE_PRESIDENT
                it[joinedAt] = clock.instant()
            }
            Fish.selectAll().where { Fish.rarity eq "legendary" }.first()[Fish.id].value
        }
        val events = SpecialEventService(clock)
        val prizes = SpecialEventPrizeConfig(0, "[]")
        val event = events.createEvent("Остров Херон", "Heron Island", clock.instant().minusSeconds(3600),
            clock.instant().plusSeconds(3600), null, null, listOf(SpecialEventFishSpec(trophy, 1.0)), prizes, prizes, prizes)
        val site = requireNotNull(events.eventLocationId(event))
        fishing.setLocation(uid, site)
        val book = FishingBook(fishing, CraftingService(clock))
        val eventCard = book.page(uid, "w.$site")
        assertEquals("none", eventCard.rows.single { it.target == "b.sweet_corn" }.effectiveness)
        assertEquals("f.$trophy", book.page(uid, "w.$site.fish").rows.single().target)
        assertEquals(28, eventCard.rows.size)
        assertTrue(eventCard.rows.all {
            it.target?.startsWith("b.") == true && it.detail.isEmpty() && it.image == "baits/${it.target.removePrefix("b.")}"
        })
        assertTrue(eventCard.rows.single { it.target == "b.sweet_corn" }.label.startsWith("🔴"))
        assertTrue(book.page(uid, "pick").rows.any { it.lureId != null && it.effectiveness == "none" && it.image == "baits/sweet_corn" })
        val corn = book.page(uid, "b.sweet_corn")
        assertEquals(corn, book.page(uid, "b.sweet_corn.$site"))
        assertTrue(corn.rows.single { it.target == "w.$site" }.label.startsWith("🔴"))
        assertTrue(corn.rows.all { it.target?.startsWith("w.") == true })
        val normal = fishing.locations(uid).first { !it.isEvent && it.unlocked }
        fishing.setLocation(uid, normal.id)
        assertEquals(corn, book.page(uid, "b.sweet_corn"))
        fishing.setLocation(uid, site)
        val info = fishing.eventGuideLocations("en").locations.single().baitForecasts.single { it.code == "sweet_corn" }
        assertEquals("none", info.effectiveness)
        assertTrue(info.catchableFishIds.isEmpty())
        assertNotNull(info.advice)
        roll = 0.0
        val before = stock()
        val id = start()
        assertEquals(false, api.state(uid, id).plan?.hasBite)
        elapsed = 30000
        fishing.setLocation(uid, site)
        assertEquals("NO_BITE", api.state(uid, id).result?.outcome)
        assertEquals(before - 1, stock())
        assertEmptyKeepnet()
        val crafted = transaction { Lures.selectAll().where { Lures.code eq "live_minnow" }.single()[Lures.id].value }
        fishing.addLures(uid, listOf(crafted to 2))
        fishing.setLure(uid, crafted)
        auto()
        val next = start()
        elapsed += 8000
        assertTrue(api.hook(uid, next, 8, 0.0).success)
        val result = api.finish(uid, next, 8, 0.0, true)
        assertEquals(trophy, result.catch?.fishId)
        assertEquals(result, api.finish(uid, next, 8, 0.0, true))
        assertCredits(1)
        transaction {
            assertEquals(1, SpecialEventUserProgress.selectAll().single()[SpecialEventUserProgress.totalCount])
            assertEquals(1L, SpecialEventCatches.selectAll().count())
        }
    }

    @Test fun depletedBaitRequiresExplicitSelectionWithBasicAndCraftedStock() {
        auto()
        val crafted = transaction {
            val current = Users.selectAll().single()[Users.currentLureId]
            InventoryLures.update({ InventoryLures.lureId eq current!! }) { it[qty] = 1 }
            Lures.selectAll().where { Lures.kind eq "crafted" }.first()[Lures.id].value
        }
        fishing.addLures(uid, listOf(crafted to 4))
        val before = stock()
        val cast = api.start(uid, UUID.randomUUID(), clock.millis(), true).result
        assertTrue(cast.lureChanged)
        assertNull(cast.currentLureId)
        assertTrue(fishing.listLures(uid).count { it.qty > 0 } >= 2)
        assertNull(transaction { Users.selectAll().single()[Users.currentLureId] })
        elapsed += 30000
        assertEquals("NO_BITE", api.state(uid, UUID.fromString(cast.castId)).result?.outcome)
        assertFailsWith<IllegalStateException> { fishing.startCast(uid) }
        assertEquals(before - 1, stock())
        fishing.setLure(uid, crafted)
        val next = fishing.startCast(uid)
        assertEquals(crafted, next.currentLureId)
        assertFalse(next.lureChanged)
    }

    @Test fun plannedBitesGiveOneSecondBeforeTheFiveSecondPenalty() {
        for (seconds in listOf(0.0, 0.5, 1.0)) assertEquals(1.0, fishing.reactionMultiplier(seconds, true))
        assertEquals(0.8, fishing.reactionMultiplier(2.0, true))
        assertEquals(0.2, fishing.reactionMultiplier(5.0, true), 1e-12)
        assertEquals(0.0, fishing.reactionMultiplier(6.0, true))
        assertEquals(0.0, fishing.reactionMultiplier(5.0, false))
        roll = 0.0
        val id = start()
        elapsed = 8000
        assertTrue(api.hook(uid, id, 8, 1.0).success)
    }

    @Test fun plannedBotCastAndManualHookUseTheSameLocationOdds() {
        transaction {
            val sites = Locations.selectAll().associate { it[Locations.name] to it[Locations.id].value }
            val resolver = BaitResolver(listOf(sites.getValue("Пруд"), sites.getValue("Открытый океан")))
            fun catches(site: String, basic: Boolean): Double {
                val id = sites.getValue(site)
                val best = resolver.lures.filter { it.basic == basic }.maxOf { resolver.forecast(id, it).values.sum() }
                return 100 * best * (1 - fishing.baseEscapeChance(id))
            }
            assertEquals(90.1, catches("Пруд", true), 0.1)
            assertEquals(93.6, catches("Пруд", false), 0.1)
            assertEquals(70.3, catches("Открытый океан", true), 0.1)
            assertEquals(73.1, catches("Открытый океан", false), 0.1)
        }
        val escape = fishing.locationEscapeChance(uid)
        assertEquals(0.0, escape.botPenalty(planned = true))
        assertEquals(0.10, escape.botPenalty(planned = false))
        assertEquals(0.0, BaitResolver.recoveredMissShare(0.24))
        assertEquals(0.05, BaitResolver.recoveredMissShare(0.50) * 0.50)
        assertEquals(0.57, BaitResolver.recoveredMissShare(0.65))
    }

    @Test fun lotusLakeIsFifthInProgressionAndInTheClosedTestBook() {
        val names = listOf("Озеро", "Озеро лотосов", "Водохранилище")
        val sites = fishing.locations(uid)
        assertEquals(15, sites.size)
        assertEquals(names, sites.slice(3..5).map { it.name })
        assertEquals(130.0, sites[4].unlockKg)
        val id = sites[4].id
        transaction {
            assertEquals(1.95, Locations.selectAll().where { Locations.id eq id }.single()[Locations.sizeMultiplier])
            assertEquals(listOf(3.0, 3.5, 4.0), sites.slice(3..5).map { Locations.balanceTiers()[it.id] })
            assertEquals(0.0595, fishing.baseEscapeChance(id), 1e-12)
            Locations.update({ Locations.specialEventId.isNull() }) { it[unlockKg] = 0.0 }
        }
        assertEquals(names, fishing.locations(uid).slice(3..5).map { it.name })
        val guide = fishing.guide("en")
        assertEquals(listOf("Lake", "Lotus Lake", "Reservoir"), guide.locations.slice(3..5).map { it.name })
        val lotus = guide.locations[4]
        assertFalse(lotus.isEvent)
        assertEquals(47, lotus.fish.size)
        assertEquals(2, lotus.fish.count { it.rarity == "legendary" })
        val goldfishIds = transaction {
            Fish.selectAll().where { Fish.name like "Рыбка золотая (%)" }.map { it[Fish.id].value }.toSet()
        }
        val collection = guide.fish.filter { it.id in goldfishIds }
        assertTrue(collection.all { it.locations == listOf("Lotus Lake") && it.rarity == "mythic" })
        assertEquals(21, collection.size)
        assertTrue(collection.all { it.lures.size == 4 })
        val book = FishingBook(fishing, CraftingService(clock))
        val destinations = sites.map { "w." + it.id }
        assertEquals(destinations, book.page(uid, "waters").rows.map { it.target })
        assertEquals(destinations, book.page(uid, "b.maggot").rows.map { it.target })
        assertEquals(28, book.page(uid, "w.$id").rows.size)
        val residents = book.page(uid, "w.$id.fish").rows
        assertEquals(47, residents.size)
        assertEquals(guide.fish.filter { id in it.locationIds }.map { "f." + it.id }.toSet(), residents.map { it.target }.toSet())
        assertFailsWith<CraftingService.Rejected> { book.page(uid, "w.$id.fish.extra") }
        val card = book.page(uid, "f." + collection.first().id)
        assertEquals(setOf("b.fishmeal_dough", "b.spirulina_pellets", "w.$id"), card.rows.map { it.target }.toSet())
    }

    private fun recordCatch(site: Long, fish: Long, kg: Double) = transaction {
        Catches.insert {
            it[userId] = uid
            it[fishId] = fish
            it[locationId] = site
            it[weight] = kg
            it[createdAt] = clock.instant()
        }
    }

    @Test fun waterFishMarksOnlyThePlayersCatchesAtThatSite() {
        val other = fishing.createUser(tgId = 869231)
        val book = FishingBook(fishing, CraftingService(clock))
        val waters = fishing.guide("ru").locations
        val lake = waters.single { it.name == "Озеро" }.id
        val lotus = waters.single { it.name == "Озеро лотосов" }.id
        val pike = transaction { Fish.selectAll().where { Fish.name eq "Щука" }.single()[Fish.id].value }
        fun pikeAt(player: Long, site: Long) = book.page(player, "w.$site.fish").rows.single { it.target == "f.$pike" }
        recordCatch(lake, pike, 1.2)
        assertEquals(true, pikeAt(uid, lake).caughtHere)
        assertEquals(false, pikeAt(uid, lotus).caughtHere)
        repeat(2) { recordCatch(lotus, pike, 1.2) }
        val rows = book.page(uid, "w.$lotus.fish").rows
        assertEquals("f.$pike", rows.single { it.caughtHere == true }.target)
        assertEquals(46, rows.count { it.caughtHere == false })
        assertEquals(false, pikeAt(other, lotus).caughtHere)
        assertTrue(book.page(uid, "fish").rows.all { it.caughtHere == null })
        assertTrue(book.page(uid, "w.$lotus").rows.all { it.caughtHere == null })
        assertEquals(1.0, AchievementService.list(uid, "ru").single { it.code == "lotus_lake_all_fish" }.progress)
    }

    @Test fun lotusExplorerAndGoldfishCollectorCountDistinctFishAndPayOnce() {
        val site = fishing.locations(uid)[4].id
        val fish = transaction {
            (LocationFishWeights innerJoin Fish).selectAll().where { LocationFishWeights.locationId eq site }
                .associate { it[Fish.id].value to it[Fish.name] }
        }
        val goldfish = fish.filterValues { it.startsWith("Рыбка золотая (") }.keys
        val awards = AchievementService.list(uid, "ru")
        val codes = awards.map { it.code }
        val i = codes.indexOf("lake_all_fish")
        assertEquals(listOf("lake_all_fish", "lotus_lake_all_fish", "reservoir_all_fish"), codes.slice(i..i+2))
        assertEquals("goldfish_collector", codes[codes.indexOf("koi_collector") + 1])
        fun award(code: String) = AchievementService.list(uid, "ru").single { it.code == code }
        val collector = "goldfish_collector"
        val explorer = "lotus_lake_all_fish"
        recordCatch(site, goldfish.first(), 0.1)
        for ((index, id) in goldfish.withIndex()) {
            recordCatch(site, id, 0.1)
            val unlocks = AchievementService.updateOnCatch(uid, id, site)
            assertEquals(index + 1 in listOf(1, 4, 11, 21), unlocks.any { it.code == collector })
        }
        assertEquals(21.0, award(collector).progress)
        assertEquals(0.0, award("koi_collector").progress)
        assertEquals(21.0, award(explorer).progress)
        assertEquals(47, award(explorer).target)
        assertEquals(4, AchievementService.claim(uid, collector)?.rewards?.size)
        assertNull(AchievementService.claim(uid, collector))
        (fish.keys - goldfish).forEach { recordCatch(site, it, 1.0) }
        assertEquals(4, award(explorer).levelIndex)
        assertEquals("fresh_boost_l", AchievementService.claim(uid, explorer)?.rewards?.last()?.pack)
        assertNull(AchievementService.claim(uid, explorer))
    }

    @Test fun travelerPlatinumRequiresFifteenAndKeepsExistingClaims() {
        val site = fishing.locations(uid).first().id
        val fish = transaction { Fish.selectAll().first()[Fish.id].value }
        recordCatch(site, fish, 4999.0)
        fun traveler() = AchievementService.list(uid, "ru").single { it.code == "traveler" }
        assertEquals(14.0, traveler().progress)
        assertEquals(3, traveler().levelIndex)
        assertEquals(15, traveler().target)
        val achievement = transaction { Achievements.selectAll().where { Achievements.code eq "traveler" }.single()[Achievements.id] }
        transaction {
            AchievementProgress.update({ (AchievementProgress.userId eq uid) and (AchievementProgress.achievementId eq achievement) }) {
                it[level] = 4
                it[claimedLevel] = 3
            }
        }
        assertEquals(4, traveler().levelIndex)
        assertEquals(1, AchievementService.claim(uid, "traveler")?.rewards?.size)
        recordCatch(site, fish, 1.0)
        assertTrue(AchievementService.updateOnCatch(uid, fish, site).none { it.code == "traveler" })
        assertEquals(15.0, traveler().progress)
        assertFalse(traveler().claimable)
        assertNull(AchievementService.claim(uid, "traveler"))
    }

    @Test fun forecastsMatchEverySpeciesInApprovedModel() {
        val codes = transaction { FishDietProfiles.selectAll().associate { it[FishDietProfiles.code] to it[FishDietProfiles.fish].value } }
        val rows = javaClass.getResourceAsStream("/bait-forecasts.tsv")!!.bufferedReader().readLines().map {
            val (site, code, values) = it.split('\t')
            Triple(site, code, values.split(',').filter(String::isNotEmpty).associate { entry ->
                codes.getValue(entry.substringBefore(':')) to entry.substringAfter(':').toDouble()
            })
        }
        val prizes = SpecialEventPrizeConfig(0, "[]")
        val events = SpecialEventService(clock)
        rows.filter { it.second == "@event" }.forEachIndexed { i, (site, _, fish) ->
            val start = Instant.EPOCH.plusSeconds(i * 172800L)
            events.createEvent(site, site, start, start.plusSeconds(86400), null, null,
                fish.map { SpecialEventFishSpec(it.key, it.value) }, prizes, prizes, prizes)
        }
        val guide = fishing.guide("ru")
        val locations = (guide.locations + fishing.eventGuideLocations("ru").locations).associateBy { it.name }
        assertEquals(22, locations.size)
        assertEquals(309, guide.fish.size)
        assertEquals(28, guide.lures.size)
        val forecasts = rows.filter { it.second != "@event" }
        assertEquals(616, forecasts.size)
        transaction {
            val resolver = BaitResolver(locations.values.map { it.id })
            val covered = mutableSetOf<String>()
            for ((site, code, expected) in forecasts) {
                val location = locations.getValue(site)
                val lure = resolver.lures.single { it.code == code }
                val actual = resolver.forecast(location.id, lure)
                val info = location.baitForecasts.single { it.code == code }
                assertEquals(expected.keys, actual.keys, "$site $code")
                assertEquals(actual.keys.toList(), info.catchableFishIds)
                assertEquals(BaitResolver.quality(actual.values.sum()), info.effectiveness)
                for ((id, p) in expected) {
                    assertEquals(p, actual.getValue(id), 1e-10, "$site $code $id")
                    val rarity = resolver.fish.getValue(id)[Fish.rarity]
                    covered += rarity
                    if (lure.basic) assertTrue(rarity in setOf("common", "uncommon", "rare"))
                }
                if (site == "Открытый океан" && code == "sweet_corn") {
                    assertTrue(actual.values.sum() in 0.04..0.06)
                    assertNotNull(info.advice)
                }
            }
            assertEquals(6, covered.size)
        }
        val pond = locations.getValue("Пруд")
        val current = transaction { Users.selectAll().single()[Users.currentLureId]!!.value }
        assertEquals(pond.baitForecasts.single { it.code == "sweet_corn" }, fishing.forecast(uid, pond.id, current, "ru"))
    }
}
