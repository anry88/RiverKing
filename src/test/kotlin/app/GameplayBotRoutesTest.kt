package app

import db.*
import io.ktor.client.request.*
import io.ktor.client.statement.bodyAsText
import io.ktor.http.*
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.install
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.plugins.doublereceive.DoubleReceive
import io.ktor.server.testing.testApplication
import kotlinx.serialization.json.*
import org.jetbrains.exposed.sql.*
import org.jetbrains.exposed.sql.transactions.transaction
import service.*
import support.testEnv
import util.Metrics
import kotlin.test.*

class GameplayBotRoutesTest {
    @get:org.junit.Rule val baitDatabase = support.BaitTestDatabase()

    @Test
    fun oneRecipeListServesFiftyIndependentBotCycles() = testApplication {
        val env = baitDatabase.configure(testEnv("bot-catalog")).copy(devMode = false, baitFishingEnabled = true)
        var elapsed = 0L
        val start = java.time.Instant.now()
        val clock = object : java.time.Clock() {
            override fun instant() = start.plusMillis(elapsed)
            override fun getZone() = java.time.ZoneOffset.UTC
            override fun withZone(zone: java.time.ZoneId): java.time.Clock = fixed(instant(), zone)
        }
        val fishing = FishingService(clock) {
            object : kotlin.random.Random() {
                override fun nextBits(bitCount: Int) = error("unexpected draw")
                override fun nextInt(from: Int, until: Int) = 8
                override fun nextDouble() = 0.999999
            }
        }
        val waits = mutableListOf<Long>()
        application {
            install(ContentNegotiation) { json(Json { ignoreUnknownKeys = true }) }
            install(DoubleReceive)
            installSessions(env)
            DB.init(env)
            apiRoutes(env, botCasts = BotCastService(fishing, awaitBite = { waits.add(it); elapsed += it }))
            adminApiRoutes(env)
        }
        val response = client.post("/api/admin/gameplay-bots/sessions") {
            header("X-RiverKing-App-Version-Code", "22")
            bearerAuth(env.adminApiToken)
        }
        assertEquals(HttpStatusCode.OK, response.status)
        val file = java.nio.file.Files.createTempFile("riverking-recipe-test", ".json")
        try {
            java.nio.file.Files.writeString(file, response.bodyAsText())
            val store = stub.SessionStore(file)
            val ids = store.accounts().map { it.userId }
            assertEquals(50, ids.size)
            transaction {
                Users.update { it[coins] = 2000L; it[lastDailyAt] = start }
                for (uid in ids.take(20)) KeepnetInventory.insert {
                    it[user] = uid
                    it[category] = "fresh_predator_large"
                    it[units] = 60L
                }
                // Ten bots can craft without any basic bait, ten others need to buy a pack.
                InventoryLures.update({ InventoryLures.userId inList (ids.take(10) + ids.takeLast(10)) }) { it[qty] = 0 }
                Users.update({ Users.id inList (ids.take(10) + ids.takeLast(10)) }) { it[currentLureId] = null }
            }
            val calls = mutableMapOf<String, Int>()
            val outcomes = mutableListOf<stub.GameCycle.Result>()
            stub.GameServer("http://localhost", store, client).use { server ->
                server.initialize()
                val cache = stub.RecipeCache(clock)
                val forecasts = stub.BaitForecastCache(clock)
                for (uid in ids) {
                    val api = server.forAccount(uid)
                    val counted = object : stub.GameApi {
                        override suspend fun get(path: String): JsonElement {
                            calls[path] = calls.getOrDefault(path, 0) + 1
                            return api.get(path)
                        }
                        override suspend fun post(path: String, body: JsonObject?): JsonElement {
                            calls[path] = calls.getOrDefault(path, 0) + 1
                            return api.post(path, body)
                        }
                    }
                    outcomes += stub.GameCycle(counted, cache, forecasts).run()
                }
            }
            assertEquals(1, calls["/api/crafting/recipes"])
            assertEquals(49, calls["/api/keepnet/inventory"])
            assertEquals(20, calls["/api/crafting/execute"])
            assertEquals(10, calls.filterKeys { it.endsWith("/coins") }.values.sum())
            assertNull(calls["/api/crafting/preview"])
            assertEquals(2, calls["/api/guide"]) // One forecast per shop language.
            assertEquals(50, calls["/api/bot/cast"])
            assertEquals(50, waits.size)
            assertTrue(outcomes.all { it == stub.GameCycle.Result.NO_BITE || it == stub.GameCycle.Result.CAUGHT ||
                it == stub.GameCycle.Result.ESCAPED })
            assertTrue(outcomes.contains(stub.GameCycle.Result.NO_BITE))
            outcomes.forEachIndexed { i, result -> if (result == stub.GameCycle.Result.NO_BITE) assertEquals(30000L, waits[i]) }
            transaction {
                val records = BaitCraftLog.selectAll().toList()
                assertEquals(ids.take(20).toSet(), records.map { it[BaitCraftLog.user].value }.toSet())
                assertTrue(records.all { it[BaitCraftLog.batches] in 1..3 })
                assertTrue(Users.selectAll().all { it[Users.coins] >= 0 && !it[Users.isCasting] })
                assertTrue(InventoryLures.selectAll().all { it[InventoryLures.qty] >= 0 })
                assertTrue(KeepnetInventory.selectAll().all { it[KeepnetInventory.units] >= 0 })
                assertTrue(Payments.selectAll().empty())
                println("RIV-38 cycles=${outcomes.size} calls=${calls.values.sum()} recipes=${calls["/api/crafting/recipes"]} " +
                    "orders=${records.size} crafted=${records.sumOf { it[BaitCraftLog.quantity] }} " +
                    "craftCoins=${records.sumOf { it[BaitCraftLog.coins] }} outcomes=${outcomes.groupingBy { it }.eachCount()} waitMs=$elapsed")
            }
        } finally {
            java.nio.file.Files.deleteIfExists(file)
        }
    }

    @Test
    fun onlyProvisionedBotSessionsCanPerformServerSideCast() = testApplication {
        val env = testEnv("bot-http-routes").copy(devMode = false)
        val fishing = FishingService()
        application {
            install(ContentNegotiation) { json(Json { ignoreUnknownKeys = true }) }
            install(DoubleReceive)
            installSessions(env)
            DB.init(env)
            apiRoutes(env, botCasts = BotCastService(fishing, waitSeconds = { 5 }, awaitBite = {}))
            adminApiRoutes(env)
        }
        suspend fun provision(token: String) = client.post("/api/admin/gameplay-bots/sessions") {
            header("X-RiverKing-App-Version-Code", "14")
            bearerAuth(token)
        }
        assertEquals(HttpStatusCode.Unauthorized, provision("not-admin").status)
        val response = provision(env.adminApiToken)
        assertEquals(HttpStatusCode.OK, response.status)
        val accounts = Json.parseToJsonElement(response.bodyAsText()).jsonArray
        assertEquals(50, accounts.size)
        val ids = accounts.map { it.jsonObject["userId"]!!.jsonPrimitive.long }
        assertEquals(ids, Json.parseToJsonElement(provision(env.adminApiToken).bodyAsText()).jsonArray
            .map { it.jsonObject["userId"]!!.jsonPrimitive.long })
        transaction {
            assertEquals(50L, Users.selectAll().count())
            assertEquals(25L, Users.select { Users.language eq "ru" }.count())
            assertEquals(25L, Users.select { Users.language eq "en" }.count())
            assertTrue(Users.selectAll().all { it[Users.registrationSource] == "bot" })
        }
        val fakeBot = fishing.createUser(registrationSource = "bot")
        val fakeToken = AuthService(env, fishing).issueTokens(fakeBot).accessToken
        suspend fun cast(token: String? = null) = client.post("/api/bot/cast") {
            header("X-RiverKing-App-Version-Code", "14")
            header("X-RiverKing-App-Platform", "bot") // Spoofed client headers grant no privilege.
            header(HttpHeaders.UserAgent, "RiverKing-Gameplay-Bot")
            if (token != null) bearerAuth(token)
        }
        assertEquals(HttpStatusCode.Unauthorized, cast().status)
        assertEquals(HttpStatusCode.Unauthorized, cast(env.adminApiToken).status)
        assertEquals(HttpStatusCode.Forbidden, cast(fakeToken).status)
        val token = accounts.first().jsonObject["accessToken"]!!.jsonPrimitive.content
        val caught = cast(token)
        assertEquals(HttpStatusCode.OK, caught.status)
        assertTrue(Json.parseToJsonElement(caught.bodyAsText()).jsonObject["caught"]!!.jsonPrimitive.boolean)
        transaction {
            assertEquals(1L, Catches.select { Catches.userId eq ids.first() }.count())
            Users.update({ Users.id eq ids.first() }) { it[registrationSource] = "direct" }
        }
        assertEquals(HttpStatusCode.Forbidden, cast(token).status)
        // Exercise the actual standalone HTTP client against the real server routes and DTOs.
        val file = java.nio.file.Files.createTempFile("riverking-bot-sessions-", ".json")
        try {
            java.nio.file.Files.writeString(file, accounts.toString())
            val store = stub.SessionStore(file)
            stub.GameServer("http://localhost", store, client).use { game ->
                game.initialize()
                stub.BotNicknames.synchronize(game, store)
                assertEquals(25, stub.BotNicknames.russian.size)
                assertEquals(25, stub.BotNicknames.english.size)
                assertEquals(50, store.accounts().map { it.nickname }.distinct().size)
                for (account in store.accounts()) {
                    assertEquals(stub.BotNicknames.forSlot(account.slot), fishing.displayName(account.userId))
                }
                val nicknameMetric = Metrics.dump().lineSequence().first {
                    it.startsWith("api_call_total") && it.contains("path=\"/api/nickname\"")
                }
                stub.BotNicknames.synchronize(game, store)
                assertTrue(Metrics.dump().lineSequence().any { it == nicknameMetric }, "Unchanged names must not be written again")
                assertEquals(stub.GameCycle.Result.CAUGHT, stub.GameCycle(game.forAccount(ids[1])).run())
                // Unlock the test profile, then cross the actual fresh/salt boundary through HTTP.
                val uid = ids[1]
                transaction { Users.update({ Users.id eq uid }) { it[totalCaughtKg] = 1_000_000.0 } }
                val regular = fishing.locations(uid).filterNot { it.isEvent }
                val saltLocations = transaction {
                    (LocationFishWeights innerJoin Fish).selectAll()
                        .groupBy { it[LocationFishWeights.locationId].value }
                        .filterValues { fish -> fish.all { it[Fish.water] == "salt" } }.keys
                }
                val saltIndex = regular.indexOfFirst { it.id in saltLocations }
                assertTrue(saltIndex > 0)
                val saltLocation = regular[saltIndex].id
                val saltLure = transaction {
                    val fish = (LocationFishWeights innerJoin Fish).select {
                        (LocationFishWeights.locationId eq saltLocation) and (Fish.water eq "salt")
                    }.first()
                    Lures.select { (Lures.water eq "salt") and (Lures.predator eq fish[Fish.predator]) }.first()[Lures.id].value
                }
                fishing.addLures(uid, listOf(saltLure to 3))
                fishing.setLocation(uid, regular[saltIndex - 1].id)
                fishing.setLure(uid, fishing.listLures(uid).first { it.water == "fresh" && it.qty > 0 }.id)
                assertEquals(stub.GameCycle.Result.CAUGHT, stub.GameCycle(game.forAccount(uid)).run())
                fun currentWater() = transaction {
                    val lure = Users.select { Users.id eq uid }.single()[Users.currentLureId]!!.value
                    Lures.select { Lures.id eq lure }.single()[Lures.water]
                }
                assertEquals("salt", currentWater())
                fishing.setLocation(uid, regular.last().id)
                assertEquals(stub.GameCycle.Result.CAUGHT, stub.GameCycle(game.forAccount(uid)).run())
                assertEquals("fresh", currentWater())
            }
            transaction { assertEquals(3L, Catches.select { Catches.userId eq ids[1] }.count()) }
        } finally {
            java.nio.file.Files.deleteIfExists(file)
        }
        assertTrue(Metrics.dump().contains("bot_cast_total{caught=\"true\"}"))
        assertTrue(Metrics.dump().contains("path=\"/api/bot/cast\""))
    }
}
