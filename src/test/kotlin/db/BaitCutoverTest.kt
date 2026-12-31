package db

import app.Env
import kotlinx.coroutines.runBlocking
import org.jetbrains.exposed.sql.*
import org.jetbrains.exposed.sql.transactions.TransactionManager
import org.jetbrains.exposed.sql.transactions.transaction
import service.*
import support.BaitTestDatabase
import support.testEnv
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID
import kotlin.random.Random
import kotlin.test.*

class BaitCutoverTest {
    @get:org.junit.Rule val database = BaitTestDatabase()
    @AfterTest fun close() = DB.close()

    private fun postgres(): Env {
        org.junit.Assume.assumeTrue(!System.getenv("RIV31_TEST_PG_PORT").isNullOrBlank())
        return database.configure(testEnv("bait-cutover").copy(baitFishingEnabled = false, baitCatalogEnabled = false))
    }

    private fun migrate(env: Env, reviewed: String? = null): BaitCutover.Report {
        val db = Database.connect(env.dbUrl, driver = "org.postgresql.Driver", user = env.dbUser, password = env.dbPass)
        return try {
            BaitCutover.run(db, env.dbUrl.substringBefore('?').substringAfterLast('/'), reviewed)
        } finally {
            TransactionManager.closeAndUnregister(db)
        }
    }

    @Test fun rejectsUnfinishedCastsAndOverflowWithoutChangingStock() {
        val env = postgres().copy(baitCatalogEnabled = true)
        DB.init(env)
        val game = FishingService()
        val uid = game.createUser()
        val selected = transaction { Users.selectAll().single()[Users.currentLureId]!!.value }
        val target = transaction { Lures.selectAll().where { Lures.code eq "sweet_corn" }.single()[Lures.id].value }
        val original = game.listLures(uid)
        transaction {
            PendingCatches.insert {
                it[userId] = uid
                it[fishId] = Fish.selectAll().first()[Fish.id]
                it[locationId] = Locations.selectAll().first()[Locations.id]
                it[lureId] = selected
                it[weight] = 1.2
                it[waitSeconds] = 8
                it[reactionTime] = 0.5
                it[autoCatch] = true
                it[createdAt] = Instant.now()
            }
        }
        val db = requireNotNull(TransactionManager.defaultDatabase)
        fun attempt() = BaitCutover.run(db, "riv31_test")
        assertFailsWith<IllegalStateException> { attempt() }
        transaction {
            assertEquals(selected, PendingCatches.selectAll().single()[PendingCatches.lureId].value)
            PendingCatches.deleteAll()
            Users.update { it[isCasting] = true; it[castLureId] = selected }
        }
        assertFailsWith<IllegalStateException> { attempt() }
        transaction {
            assertEquals(selected, Users.selectAll().single()[Users.castLureId]?.value)
            Users.update { it[isCasting] = false; it[castLureId] = null }
        }
        assertEquals(original, game.listLures(uid))
        game.addLures(uid, listOf(target to Int.MAX_VALUE))
        assertFailsWith<IllegalStateException> { attempt() }
        transaction { InventoryLures.update({ InventoryLures.lureId eq target }) { it[qty] = 3 } }
        val dry = attempt()
        assertFailsWith<IllegalStateException> { BaitCutover.run(db, "riv31_test", "0".repeat(64)) }
        assertEquals(3, game.listLures(uid).single { it.id == target }.qty)
        BaitCutover.run(db, "riv31_test", dry.before.digest)
        assertEquals(13, game.listLures(uid).single { it.id == target }.qty)
        assertTrue(game.listLures(uid).none { it.id == selected })
    }

    /** Optional real pg_dump/pg_restore exercise, scoped to the disposable container started by the script. */
    @Test fun rehearseOnRestoredPostgresCopy() = runBlocking {
        val container = System.getenv("RIV39_TEST_CONTAINER")
        org.junit.Assume.assumeTrue(container != null)
        require(container != null && container.matches(Regex("[0-9a-f]{64}")))
        val env = postgres()
        val suffix = UUID.randomUUID().toString().replace("-", "")
        val archive = "/tmp/riv39-$suffix.dump"
        fun pg(vararg command: String) {
            val proc = ProcessBuilder("docker", "exec", container, *command).inheritIO().start()
            check(proc.waitFor() == 0) { "Failed: ${command.first()}" }
        }
        fun restore(label: String): Env {
            val name = "riv39_${label}_$suffix"
            pg("createdb", "-U", "postgres", name)
            pg("pg_restore", "--exit-on-error", "--single-transaction", "-U", "postgres", "-d", name, archive)
            return env.copy(dbUrl = env.dbUrl.replace("/riv31_test?", "/$name?"))
        }

        DB.init(env)
        val game = FishingService()
        val uid = game.createUser(tgId = 310039)
        val other = game.createUser()
        val legacy = transaction { Lures.selectAll().associate { it[Lures.name] to it[Lures.id].value } }
        val plus = legacy.getValue("Морская хищная+")
        game.addLures(uid, legacy.values.mapIndexed { index, id -> id to (index + 10) })
        game.setLure(uid, plus)
        val tournaments = TournamentService()
        val cup = tournaments.createTournament("Кубок", "Cup", Instant.EPOCH, Instant.EPOCH.plusSeconds(60),
            null, null, "count", 1, """[{"pack":"fresh_boost_s"}]""")
        val expiry = Instant.parse("2035-01-01T00:00:00Z")
        val prize = transaction {
            Users.update({ Users.id eq uid }) { it[coins] = 923L; it[autoFishUntil] = expiry; it[totalCaughtKg] = 2.5 }
            Catches.insert {
                it[userId] = uid
                it[fishId] = Fish.selectAll().first()[Fish.id]
                it[locationId] = Locations.selectAll().first()[Locations.id]
                it[weight] = 2.5
                it[coins] = 5
                it[createdAt] = Instant.EPOCH
            }
            for (done in listOf(true, false)) ReferralRewards.insert {
                it[userId] = uid; it[lureId] = plus; it[qty] = 7; it[claimed] = done
            }
            UserPrizes.insertAndGetId {
                it[userId] = uid; it[tournamentId] = cup; it[packageId] = "fresh_boost_s"; it[rank] = 1
            }.value
        }
        var pending = true
        val play = PlayPurchaseService(game, object : PlayPurchaseVerifier {
            override suspend fun verifyPurchase(purchaseToken: String): PlayPurchaseVerificationResult {
                if (pending && purchaseToken == "pending") return PlayPurchaseVerificationResult.Pending
                return PlayPurchaseVerificationResult.Purchased(VerifiedPlayPurchase(
                    listOf(VerifiedPlayLineItem("salt_boost_s", 1, null, null)), "order-$purchaseToken", uid.toString(), null, true))
            }
        })
        assertIs<PlayPurchaseService.CompletionResult.Success>(play.completePurchase(uid, "salt_boost_s", "paid"))
        assertEquals(PlayPurchaseService.CompletionResult.Failure("purchase_pending"), play.completePurchase(uid, "salt_boost_s", "pending"))
        val old = listOf(uid, other).associateWith { game.listLures(it).associate { item -> item.name to item.qty } }
        transaction {
            // The production snapshot predates Lotus Lake and its 21 varieties.
            exec("DELETE FROM locationfishweights WHERE location_id IN (SELECT id FROM locations WHERE name = 'Озеро лотосов')")
            exec("DELETE FROM locations WHERE name = 'Озеро лотосов'")
            exec("DELETE FROM fish WHERE name LIKE 'Рыбка золотая (%'")
            assertEquals(14L, Locations.selectAll().count())
            assertEquals(288L, Fish.selectAll().count())
            exec("ALTER TABLE lures DROP COLUMN code")
            exec("ALTER TABLE lures DROP COLUMN kind")
        }
        DB.close()
        pg("pg_dump", "-Fc", "-U", "postgres", "-d", "riv31_test", "-n", env.dbUrl.substringAfter("currentSchema="), "-f", archive)
        val copy = restore("candidate")
        val dry = migrate(copy)
        java.sql.DriverManager.getConnection(copy.dbUrl, copy.dbUser, copy.dbPass).use { c ->
            c.createStatement().use { s ->
                s.executeQuery("""SELECT to_regclass('bait_profiles') IS NULL AND (SELECT count(*) FROM fish) = 288
                    AND (SELECT count(*) FROM locations) = 14 AND NOT EXISTS
                    (SELECT FROM information_schema.columns WHERE table_schema=current_schema()
                    AND table_name='lures' AND column_name='kind')""").use { assertTrue(it.next() && it.getBoolean(1)) }
            }
        }
        assertEquals(2, dry.before.accounts.toInt())
        assertEquals(8, dry.after.types.size)
        assertEquals(1, dry.referrals)
        assertEquals(dry.before, dry.after)
        val applied = migrate(copy, dry.before.digest)
        assertEquals(dry, applied)
        java.sql.DriverManager.getConnection(copy.dbUrl, copy.dbUser, copy.dbPass).use { c ->
            c.createStatement().use { s ->
                s.executeQuery("""SELECT count(*) FROM locationfishweights w JOIN locations l ON l.id=w.location_id
                    WHERE l.name='Озеро лотосов' AND l.unlock_kg=130""").use { assertTrue(it.next() && it.getInt(1) == 47) }
            }
        }
        val repeated = migrate(copy, dry.before.digest)
        assertEquals(0, repeated.stacks + repeated.selected + repeated.referrals)
        val rollback = restore("rollback")
        assertEquals(dry, migrate(rollback))
        DB.init(rollback)
        for ((id, expected) in old) assertEquals(expected, game.listLures(id).associate { it.name to it.qty })
        DB.close()
        println("RIV-39 restored backup, dry run, apply, retry, rollback: $applied")

        val live = copy.copy(baitFishingEnabled = true)
        DB.init(live)
        fun stock(id: Long) = game.listLures(id).associate { requireNotNull(it.localized("en").code) to it.qty }
        for ((id, expected) in old) assertEquals(expected.mapKeys { BaitResolver.legacy.getValue(it.key) }, stock(id))
        val chosen = transaction {
            val user = Users.selectAll().where { Users.id eq uid }.single()
            assertEquals(923L, user[Users.coins])
            assertEquals(expiry, user[Users.autoFishUntil])
            assertEquals(2.5, user[Users.totalCaughtKg])
            assertEquals(1L, Catches.selectAll().count())
            assertEquals(1L, Payments.selectAll().count())
            assertEquals("salt_boost_s", Payments.selectAll().single()[Payments.packageId])
            assertEquals(plus, ReferralRewards.selectAll().where { ReferralRewards.claimed eq true }.single()[ReferralRewards.lureId]?.value)
            assertTrue(KeepnetService.inventoryTx(uid).categories.all { it.units == 0L })
            user[Users.currentLureId]!!.value
        }
        assertEquals("squid_strips", game.listLures(uid).single { it.id == chosen }.localized("en").code)
        val before = stock(uid)
        assertIs<PlayPurchaseService.CompletionResult.Duplicate>(play.completePurchase(uid, "salt_boost_s", "paid"))
        assertEquals(before, stock(uid))
        ReferralService.claimAllRewards(uid, game)
        ReferralService.claimAllRewards(uid, game)
        assertEquals(before.getValue("squid_strips") + 7, stock(uid)["squid_strips"])
        tournaments.claimPrize(uid, prize, game)
        assertFails { tournaments.claimPrize(uid, prize, game) }
        pending = false
        assertIs<PlayPurchaseService.CompletionResult.Success>(play.completePurchase(uid, "salt_boost_s", "pending"))
        assertIs<PlayPurchaseService.CompletionResult.Duplicate>(play.completePurchase(uid, "salt_boost_s", "pending"))
        assertEquals(before.values.sum() + 27, stock(uid).values.sum())
        val stars = PayService.PaymentInfo("", "stars-retry", 35, "XTR")
        val prior = stock(other).values.sum()
        assertNotNull(PayService.grantOnce(other, "fresh_boost_s", stars, game))
        assertNull(PayService.grantOnce(other, "fresh_boost_s", stars, game))
        assertEquals(prior + 10, stock(other).values.sum())
        verifyNewCatches(live, uid)
    }

    private fun verifyNewCatches(env: Env, uid: Long) {
        var now = Instant.parse("2030-02-01T00:00:00Z")
        val clock = object : Clock() {
            override fun instant() = now
            override fun getZone() = ZoneOffset.UTC
            override fun withZone(zone: java.time.ZoneId): Clock = fixed(now, zone)
        }
        var roll = 0.999999
        val fishing = FishingService(clock) {
            object : Random() {
                override fun nextBits(bitCount: Int) = error("unexpected random draw")
                override fun nextInt(from: Int, until: Int) = 8
                override fun nextDouble() = roll
            }
        }
        val api = DurableFishingService(fishing, clock)
        val corn = transaction { Lures.selectAll().where { Lures.code eq "sweet_corn" }.single()[Lures.id].value }
        fishing.setLure(uid, corn)
        val cast = api.start(uid, UUID.randomUUID(), clock.millis(), true)
        assertEquals(false, cast.result.hasBite)
        val id = UUID.fromString(cast.castId)
        now = now.plusMillis(29999)
        DB.close()
        DB.init(env)
        fishing.restoreCastingLuresOnStartup()
        assertEquals(1L, api.state(uid, id).plan?.remainingMillis)
        assertFailsWith<IllegalStateException> { BaitCutover.run(requireNotNull(TransactionManager.defaultDatabase),
            env.dbUrl.substringBefore('?').substringAfterLast('/')) }
        now = now.plusMillis(1)
        assertEquals("NO_BITE", api.state(uid, id).result?.outcome)
        assertTrue(transaction { KeepnetCatchCredits.selectAll().empty() })
        roll = 0.0
        val crafting = CraftingService(clock)
        repeat(10) {
            val next = UUID.fromString(api.start(uid, UUID.randomUUID(), clock.millis(), true).castId)
            now = now.plusSeconds(8)
            assertTrue(api.hook(uid, next, 8, 0.0).success)
            assertTrue(api.finish(uid, next, 8, 0.0, true).caught)
        }
        assertEquals(10L, transaction { KeepnetCatchCredits.selectAll().count() })
        val batch = crafting.workshop(uid).recipes.first { it.batch.availableBatches > 0 }.batch
        val order = CraftingService.Request(batch.version, batch.lureId, 1, UUID.randomUUID().toString())
        assertEquals(crafting.execute(uid, order), crafting.execute(uid, order))
        assertEquals(1L, transaction { BaitCraftLog.selectAll().count() })
    }
}
