package db

import app.Env
import org.jetbrains.exposed.sql.*
import org.jetbrains.exposed.sql.transactions.transaction
import service.FishingService
import service.SpecialEventFishSpec
import service.SpecialEventPrizeConfig
import service.SpecialEventService
import support.testEnv
import java.sql.DriverManager
import java.time.Instant
import java.util.UUID
import kotlin.test.*

class BaitCatalogMigrationTest {
    @AfterTest
    fun close() = DB.close()

    @Test
    fun sqliteUpgrade() = upgrade(testEnv("bait-upgrade"))

    @Test
    fun postgresUpgrade() {
        val rawPort = System.getenv("RIV31_TEST_PG_PORT")
        org.junit.Assume.assumeTrue("requires disposable local PostgreSQL", !rawPort.isNullOrBlank())
        val port = rawPort!!.toInt()
        val password = requireNotNull(System.getenv("RIV31_TEST_PG_PASSWORD"))
        val url = "jdbc:postgresql://127.0.0.1:$port/riv31_test"
        val schema = "test_" + UUID.randomUUID().toString().replace("-", "")
        DriverManager.getConnection(url, "postgres", password).use { conn ->
            conn.createStatement().use { stmt ->
                stmt.execute("CREATE SCHEMA $schema")
                try {
                    upgrade(testEnv("bait-pg").copy(dbUrl = "$url?currentSchema=$schema",
                        dbUser = "postgres", dbPass = password))
                } finally {
                    DB.close()
                    stmt.execute("DROP SCHEMA $schema CASCADE")
                }
            }
        }
    }

    private fun upgrade(env: Env) {
        DB.init(env)
        val fishing = FishingService()
        val user = fishing.createUser(tgId = 987654321)
        // Equal-rarity fish have no secondary ORDER BY. PostgreSQL can reorder them on seed updates.
        fun legacyGuide(): FishingService.GuideDTO {
            val result = fishing.guide("ru")
            return result.copy(
                locations = result.locations.map { loc -> loc.copy(fish = loc.fish.sortedBy { it.name }) },
                fish = result.fish.sortedBy { it.id },
                lures = result.lures.map { lure -> lure.copy(fish = lure.fish.sortedBy { it.name }) },
            )
        }
        val guide = legacyGuide()
        assertEquals(8, guide.lures.size)
        val inventory = transaction {
            val inventory = InventoryLures.selectAll().associate { it[InventoryLures.lureId] to it[InventoryLures.qty] }
            val oldFish = Fish.selectAll().first()[Fish.id]
            val pond = Locations.selectAll().where { Locations.name eq "Пруд" }.single()[Locations.id]
            PendingCatches.insert {
                it[userId] = user
                it[fishId] = oldFish
                it[locationId] = pond
                it[lureId] = inventory.keys.first()
                it[weight] = 1.2
                it[waitSeconds] = 9
                it[reactionTime] = 0.7
                it[autoCatch] = false
                it[createdAt] = Instant.now()
            }
            inventory
        }
        DB.close()
        // Recreate the schema of the previous binary before enabling the feature.
        DriverManager.getConnection(env.dbUrl, env.dbUser, env.dbPass).use { conn ->
            conn.createStatement().use { stmt ->
                if (env.dbUrl.startsWith("jdbc:sqlite:")) stmt.execute("DROP INDEX IF EXISTS lures_catalog_code")
                stmt.execute("ALTER TABLE Lures DROP COLUMN code")
                stmt.execute("ALTER TABLE Lures DROP COLUMN kind")
            }
        }
        val enabled = env.copy(baitCatalogEnabled = true)
        DB.init(enabled)
        val ids = transaction {
            assertEquals(12L, KeepnetCategories.selectAll().count())
            assertEquals(28L, BaitProfiles.selectAll().count())
            assertEquals(24L, BaitRecipes.selectAll().count())
            assertEquals(144L, BaitRecipeCategories.selectAll().count())
            assertEquals(288L, FishDietProfiles.selectAll().count())
            assertEquals(14L, LocationBiomes.selectAll().count())
            assertEquals(0L, KeepnetInventory.selectAll().count())
            assertEquals(0L, BaitActiveCasts.selectAll().count())
            val ids = Lures.selectAll().where { Lures.code.isNotNull() }.associate { it[Lures.code]!! to it[Lures.id] }
            assertEquals(28, ids.size)
            assertEquals(40, BaitRecipes.selectAll().where { BaitRecipes.output eq ids.getValue("live_minnow") }
                .single()[BaitRecipes.coins])
            val recipe = BaitRecipeCategories.selectAll().where { BaitRecipeCategories.output eq ids.getValue("ragworm") }.toList()
            assertEquals(6, recipe.size)
            assertEquals(3, recipe.count { it[BaitRecipeCategories.countsTowardMinimum] })
            assertTrue(recipe.all { it[BaitRecipeCategories.category].startsWith("fresh_") })
            KeepnetInventory.insert {
                it[KeepnetInventory.user] = user
                it[category] = "fresh_peaceful_small"
                it[units] = 13L
            }
            ids
        }
        DB.init(enabled)
        assertEquals(guide, legacyGuide())
        transaction {
            assertEquals(ids, Lures.selectAll().where { Lures.code.isNotNull() }.associate { it[Lures.code]!! to it[Lures.id] })
            assertEquals(13L, KeepnetInventory.selectAll().single()[KeepnetInventory.units])
            assertEquals(inventory, InventoryLures.selectAll().associate { it[InventoryLures.lureId] to it[InventoryLures.qty] })
            assertEquals(9, PendingCatches.selectAll().single()[PendingCatches.waitSeconds])
            assertEquals(1L, BaitRuleVersions.selectAll().count())
            if (env.dbUrl.startsWith("jdbc:sqlite:")) {
                exec("PRAGMA foreign_keys") { assertTrue(it.next() && it.getInt(1) == 1) }
                exec("PRAGMA foreign_key_check") { assertFalse(it.next()) }
            }
        }
        val start = Instant.parse("2026-12-28T00:00:00Z")
        val cast = UUID.randomUUID()
        val caster = fishing.createUser(tgId = 987654322)
        val pond = transaction { Locations.selectAll().where { Locations.name eq "Пруд" }.single()[Locations.id].value }
        val lure = ids.getValue("live_minnow").value
        transaction { BaitCastStore.record(cast, caster, pond, lure, start, BaitCastStore.NoBite) }
        DB.init(enabled)
        transaction {
            assertNull(BaitCastStore.visibleResult(cast, caster, start.plusMillis(29999)))
            assertNull(BaitCastStore.visibleResult(cast, user, start.plusSeconds(30)))
            assertEquals(BaitCastStore.NoBite, BaitCastStore.visibleResult(cast, caster, start.plusSeconds(30)))
            BaitActiveCasts.deleteAll()
            val hit = BaitCastStore.Bite(Fish.selectAll().first()[Fish.id].value, 1.75, 9)
            BaitCastStore.record(cast, caster, pond, lure, start, hit)
            assertNull(BaitCastStore.visibleResult(cast, caster, start.plusMillis(8999)))
            assertEquals(hit, BaitCastStore.visibleResult(cast, caster, start.plusSeconds(9)))
        }
        assertFailsWith<IllegalStateException> { transaction { BaitCatalog.rollbackBeforeLaunch() } }
        DB.init(env)
        assertFalse(DB.baitCatalogEnabled)
        assertEquals(guide, legacyGuide())
        transaction {
            BaitActiveCasts.deleteAll()
            KeepnetInventory.deleteAll()
            BaitCatalog.rollbackBeforeLaunch()
        }
        DB.init(env)
        assertEquals(guide, legacyGuide())
        transaction {
            assertEquals(8L, Lures.selectAll().count())
            assertEquals(9, PendingCatches.selectAll().single()[PendingCatches.waitSeconds])
        }
    }

    @Test
    fun validateSeed() {
        val seed = BaitCatalog.seed
        val b = seed.baits.first { it.recipe != null }
        fun invalid(replacement: CatalogBait) = assertFailsWith<IllegalArgumentException> {
            seed.copy(baits = seed.baits - b + replacement).validate()
        }
        invalid(b.copy(recipe = b.recipe!!.copy(coins = 0)))
        invalid(b.copy(recipe = b.recipe.copy(units = b.recipe.output * 3)))
        invalid(b.copy(allowed = listOf("rare")))
        invalid(b.copy(en = b.en.copy(guide = "")))
        invalid(b.copy(code = seed.baits.first().code))
    }

    @Test
    fun eventRequiresCatalogFish() {
        DB.init(testEnv("bait-event").copy(baitCatalogEnabled = true))
        val unknown = transaction {
            Fish.insertAndGetId {
                it[name] = "Test-only species"
                it[rarity] = "rare"
                it[meanKg] = 1.0
                it[varKg] = 0.1
            }.value
        }
        val prizes = SpecialEventPrizeConfig(0, "[]")
        val events = SpecialEventService()
        fun create(id: Long) = events.createEvent("Остров Херон", "Heron Island", Instant.EPOCH,
            Instant.EPOCH.plusSeconds(86400), null, null, listOf(SpecialEventFishSpec(id, 1.0)),
            prizes, prizes, prizes)
        assertEquals("invalid_fish", assertFailsWith<SpecialEventService.SpecialEventException> { create(unknown) }.code)
        val trophy = transaction { Fish.selectAll().where { Fish.rarity eq "legendary" }.first()[Fish.id].value }
        val event = create(trophy)
        transaction {
            assertEquals(1L, SpecialEvents.selectAll().count())
            val location = Locations.selectAll().where { Locations.specialEventId eq event }.single()[Locations.id]
            val corn = Lures.selectAll().where { Lures.code eq "sweet_corn" }.single()[Lures.id].value
            val live = Lures.selectAll().where { Lures.code eq "live_minnow" }.single()[Lures.id].value
            fun pool(site: Long, lureId: Long): List<BaitCatalog.Candidate> {
                val resolver = service.BaitResolver(listOf(site))
                return resolver.candidates(site, resolver.lures.single { it.id == lureId })
            }
            assertTrue(pool(location.value, corn).isEmpty())
            assertEquals(trophy, pool(location.value, live).single().fishId)
            val pond = Locations.selectAll().where { Locations.name eq "Пруд" }.single()[Locations.id]
            val recommendations = pool(pond.value, corn).filter { it.recommended }
            assertTrue(recommendations.isNotEmpty())
            assertTrue(recommendations.all { it.rarity in listOf("common", "uncommon", "rare") })
            assertContains(LocationBiomes.selectAll().where { LocationBiomes.location eq location }.single()[LocationBiomes.tags], "reef")
        }
    }
}
