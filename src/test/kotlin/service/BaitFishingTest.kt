package service

import db.*
import kotlinx.coroutines.runBlocking
import org.jetbrains.exposed.sql.*
import org.jetbrains.exposed.sql.transactions.transaction
import support.testEnv
import java.sql.DriverManager
import java.time.*
import java.util.concurrent.Callable
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.UUID
import kotlin.random.Random
import kotlin.test.*

class BaitFishingTest {
    private val env = testEnv("bait-plan").copy(baitFishingEnabled = true)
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
        val port = System.getenv("RIV31_TEST_PG_PORT")?.toIntOrNull()
        org.junit.Assume.assumeNotNull(port)
        val url = "jdbc:postgresql://127.0.0.1:$port/riv31_test"
        val password = requireNotNull(System.getenv("RIV31_TEST_PG_PASSWORD"))
        val schema = "bait_" + UUID.randomUUID().toString().replace("-", "")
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
        DriverManager.getConnection(url, "postgres", password).use { connection ->
            connection.createStatement().use { stmt ->
                stmt.execute("CREATE SCHEMA $schema")
                try {
                    DB.init(env.copy(dbUrl = "$url?currentSchema=$schema", dbUser = "postgres",
                        dbPass = password, dbMaxPoolSize = 6))
                    uid = fishing.createUser(tgId = 120089)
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
                    assertEquals(1, race { runCatching { start() }.isSuccess }.count { it })
                    assertEquals(before - 2, stock())
                } finally {
                    pool.shutdownNow()
                    DB.close()
                    stmt.execute("DROP SCHEMA $schema CASCADE")
                }
            }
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
    }

    @Test fun eventWithOnlyTrophiesAcceptsBasicBaitWithZeroChance() {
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
    }

    @Test fun neverAutoSelectCrafted() {
        val crafted = transaction {
            val current = Users.selectAll().single()[Users.currentLureId]
            InventoryLures.update { it[qty] = 0 }
            InventoryLures.update({ InventoryLures.lureId eq current!! }) { it[qty] = 1 }
            Lures.selectAll().where { Lures.kind eq "crafted" }.first()[Lures.id].value
        }
        fishing.addLures(uid, listOf(crafted to 4))
        val cast = fishing.startCast(uid)
        assertNull(cast.currentLureId)
        assertEquals(4, stock())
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
        assertEquals(21, locations.size)
        assertEquals(288, guide.fish.size)
        assertEquals(28, guide.lures.size)
        val forecasts = rows.filter { it.second != "@event" }
        assertEquals(588, forecasts.size)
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
