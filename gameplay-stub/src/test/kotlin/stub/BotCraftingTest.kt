package stub

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.test.*

class BotCraftingTest {
    private class Time : Clock() {
        var now = Instant.EPOCH
        override fun instant() = now
        override fun getZone() = ZoneOffset.UTC
        override fun withZone(zone: ZoneId): Clock = fixed(now, zone)
    }

    private class Api : GameApi {
        var balance = 1000
        var fresh = 10
        var required = 10
        var basic = 1
        var event = false
        var forecast = """[{"code":"worm","name":"Worm","effectiveness":"moderate"},
            {"code":"stored","name":"Stored","effectiveness":"good"},
            {"code":"crafted","name":"Crafted","effectiveness":"good"},
            {"code":"red","name":"Red","effectiveness":"weak"}]"""
        var reject: String? = null
        val calls = mutableListOf<String>()
        val orders = mutableListOf<JsonObject>()
        private fun lures() = """[{"id":10,"code":"worm","kind":"basic","water":"salt","qty":$basic},
            {"id":20,"code":"stored","kind":"crafted","water":"fresh","qty":2},
            {"id":40,"code":"red","kind":"basic","qty":20},
            {"id":30,"code":"crafted","kind":"crafted","water":"salt","qty":0}]"""
        private fun stock() = """[{"water":"fresh","group":"predator","units":$required},
            {"water":"fresh","group":"peaceful","units":$fresh},{"water":"salt","group":"predator","units":1000}]"""

        override suspend fun get(path: String): JsonElement {
            calls += path
            return Json.parseToJsonElement(when (path) {
                "/api/club", "/api/quests" -> "{}"
                "/api/prizes", "/api/referrals/rewards", "/api/achievements" -> "[]"
                "/api/guide" -> """{"locations":[{"id":1,"baitForecasts":$forecast}]}"""
                "/api/guide/event-locations" -> """{"locations":[{"id":2,"baitForecasts":[] }],"nextOffset":10}"""
                "/api/guide/event-locations?offset=10" -> """{"locations":[{"id":3,"baitForecasts":[
                    {"code":"red","name":"Red","effectiveness":"moderate"}]}]}"""
                "/api/me" -> """{"capabilities":{"serverBites":true},"id":2,"currentLureId":20,"locationId":1,
                    "coins":$balance,"locations":[{"id":1,"unlocked":true},{"id":3,"isEvent":true,"unlocked":$event}],"lures":${lures()}}"""
                "/api/crafting/recipes" -> """{"categories":${stock()},"recipes":[
                    {"code":"crafted","batch":{"version":7,"lureId":30,"quantity":2,"coins":15,"units":10,
                    "water":"fresh","group":"predator","minimum":4,"availableBatches":0,"owned":2147483647}}]}"""
                "/api/keepnet/inventory" -> """{"categories":${stock()}}"""
                "/api/shop" -> """[{"packs":[{"id":"fresh_topup_s","coinPrice":360,"items":[{"name":"Worm","qty":10}]}]}]"""
                else -> error("Unexpected request $path")
            })
        }

        override suspend fun post(path: String, body: JsonObject?): JsonElement {
            calls += path
            return when (path) {
                "/api/location/3", "/api/lure/40", "/api/location/1", "/api/lure/30", "/api/lure/10" -> JsonNull
                "/api/crafting/execute" -> {
                    orders.add(requireNotNull(body))
                    reject?.let { throw ApiError(409, it) }
                    buildJsonObject { put("lureId", 30); put("quantity", body.long("batches") * 2) }
                }
                "/api/shop/fresh_topup_s/coins" -> {
                    basic = 10
                    Json.parseToJsonElement("""{"lures":${lures()}}""")
                }
                "/api/bot/cast" -> Json.parseToJsonElement("""{"caught":false,"outcome":"NO_BITE"}""")
                else -> error("Unexpected request $path")
            }
        }
    }

    @Test fun cacheSharesOnlyRulesAndRefreshesAfterOneHour() = runBlocking {
        val time = Time()
        val recipes = RecipeCache(time)
        val forecasts = BaitForecastCache(time)
        val first = Api()
        val second = Api().apply { required = 3 }
        val cycle = GameCycle(first, recipes, forecasts) { candidates ->
            assertEquals(setOf(10L, 20L, 30L), candidates.map { it.long("id") }.toSet())
            candidates.single { it.long("id") == 30L }
        }
        assertEquals(GameCycle.Result.NO_BITE, cycle.run())
        assertEquals(2L, first.orders.single().long("batches"))
        assertEquals(7L, first.orders.single().long("version"))
        assertEquals(1, first.calls.count { it == "/api/bot/cast" })
        time.now = time.now.plusSeconds(3599)
        GameCycle(second, recipes, forecasts).run()
        assertFalse("/api/guide" in second.calls)
        assertTrue(second.orders.isEmpty())
        assertFalse("/api/shop" in second.calls)
        assertFalse("/api/crafting/recipes" in second.calls)
        time.now = time.now.plusSeconds(1)
        first.balance = 15
        cycle.run()
        assertEquals(1L, first.orders.last().long("batches"))
        assertEquals(2, first.calls.count { it == "/api/guide" })
        assertEquals(2, first.calls.count { it == "/api/crafting/recipes" })
        assertEquals(2, first.orders.map { it.string("operationId") }.distinct().size)
    }

    @Test fun onlyBuyIfThereAreNoBasicsAndNothingCanBeCrafted() = runBlocking {
        val api = Api().apply { basic = 0 }
        val cycle = GameCycle(api) { it.first() }
        cycle.run()
        assertEquals(1, api.orders.size)
        assertFalse("/api/shop" in api.calls)
        api.required = 0
        cycle.run()
        assertEquals(1, api.calls.count { it.endsWith("/coins") })
        api.basic = 0
        api.balance = 0
        assertEquals(GameCycle.Result.NO_BITE, cycle.run())
        assertEquals(1, api.calls.count { it.endsWith("/coins") })
        assertEquals(3, api.calls.count { it == "/api/bot/cast" })
    }

    @Test fun staleVersionWaitsForTheNextCycleWithoutBuyingOrLooping() = runBlocking {
        val api = Api().apply { basic = 0; reject = "recipe_changed" }
        val cycle = GameCycle(api)
        assertEquals(GameCycle.Result.NO_BITE, cycle.run())
        assertEquals(1, api.orders.size)
        assertFalse("/api/shop" in api.calls)
        api.reject = null
        cycle.run()
        assertEquals(2, api.calls.count { it == "/api/crafting/recipes" })
        assertEquals(2, api.orders.size)
    }

    @Test fun eventUsesItsOwnForecastAfterMoving() = runBlocking {
        val api = Api()
        val cycle = GameCycle(api)
        cycle.run()
        api.event = true
        repeat(2) { assertEquals(GameCycle.Result.NO_BITE, cycle.run()) }
        assertEquals(1, api.calls.count { it == "/api/guide/event-locations" })
        assertEquals(2, api.calls.count { it == "/api/lure/40" })
        assertEquals(1, api.orders.size)
    }

    @Test fun noCompatibleInventoryRecipeOrPackSkipsTheCast() = runBlocking {
        val api = Api().apply {
            forecast = """[{"code":"worm","name":"Worm","effectiveness":"none"},
                {"code":"other","name":"Other","effectiveness":"good"}]"""
        }
        assertEquals(GameCycle.Result.NO_BAIT, GameCycle(api).run())
        assertTrue(api.orders.isEmpty())
        assertFalse(api.calls.any { it.endsWith("/coins") || it == "/api/bot/cast" })
    }
}
