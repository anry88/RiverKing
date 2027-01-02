package stub

import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.*
import org.slf4j.LoggerFactory
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.UUID

/** Shared by one sequential worker. Only immutable batch rules survive an account switch. */
class RecipeCache(private val clock: Clock = Clock.systemUTC()) {
    private val log = LoggerFactory.getLogger("RecipeCache")
    private var refreshAt = Instant.MIN
    private var rules = emptyList<Recipe>()

    private data class Recipe(
        val code: String, val version: Long, val lure: Long, val output: Long, val coins: Long,
        val water: String, val units: Long, val group: String, val minimum: Long,
    ) {
        fun batches(balance: Long, owned: Long, stock: List<JsonObject>, limit: Long): Long {
            val sources = stock.filter { it.string("water") == water }
            // Cap each contribution before summing six potentially large Long balances.
            fun available(rows: List<JsonObject>) = rows.sumOf { it.long("units").coerceAtMost(units * limit) }
            val matching = if (minimum == 0L) limit else available(sources.filter { it.string("group") == group }) / minimum
            return minOf(limit, balance / coins, (Int.MAX_VALUE - owned) / output, available(sources) / units, matching)
        }
    }

    private fun parse(code: String, batch: JsonObject): Recipe {
        val r = Recipe(code, batch.long("version"), batch.long("lureId"), batch.long("quantity"), batch.long("coins"),
            batch.string("water"), batch.long("units"), batch.string("group"), batch.long("minimum"))
        require(r.coins > 0 && r.output > 0 && r.units in 1..Int.MAX_VALUE.toLong() && r.minimum in 0..r.units)
        return r
    }

    /** A cold start can use the requesting player's balances in the same response. Never cache those. */
    private suspend fun stock(api: GameApi): List<JsonObject>? {
        val now = clock.instant()
        if (now >= refreshAt) {
            refreshAt = now.plusSeconds(60)
            val workshop = api.get("/api/crafting/recipes").jsonObject
            val fresh = workshop.items("recipes").map { parse(it.string("code"), it.getValue("batch").jsonObject) }
            check(fresh.isNotEmpty())
            rules = fresh
            refreshAt = now.plus(Duration.ofHours(1))
            if ("categories" in workshop) return workshop.items("categories")
        }
        if (rules.isEmpty()) return null
        return api.get("/api/keepnet/inventory").jsonObject.items("categories")
    }

    data class Decision(val lures: List<JsonObject>, val canBuy: Boolean)

    suspend fun prepare(api: GameApi, profile: JsonObject, allowedCodes: Set<String>): Decision {
        val lures = profile.items("lures")
        val unchanged = Decision(lures, canBuy = false)
        val supplies = try {
            stock(api) ?: return unchanged
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // No reliable shortage information: fish with existing bait, never spend on a fallback pack.
            log.warn("Workshop unavailable: {}", e.javaClass.simpleName)
            return unchanged
        }
        val balance = profile.long("coins")
        val owned = lures.associate { it.long("id") to it.long("qty") }
        val limit = 1L + profile.long("id") % 3L
        val possible = rules.mapNotNull { rule ->
            if (rule.code !in allowedCodes) return@mapNotNull null
            val count = rule.batches(balance, owned[rule.lure] ?: 0L, supplies, limit)
            if (count > 0) rule to count else null
        }
        if (possible.isEmpty()) {
            val hasBasic = lures.any {
                it.long("qty") > 0 && it["kind"]?.jsonPrimitive?.content == "basic" &&
                    it["code"]?.jsonPrimitive?.contentOrNull in allowedCodes
            }
            return Decision(lures, canBuy = !hasBasic)
        }

        val (recipe, count) = possible.random()
        val receipt = try {
            api.post("/api/crafting/execute", buildJsonObject {
                put("version", recipe.version)
                put("lureId", recipe.lure)
                put("batches", count)
                put("operationId", UUID.randomUUID().toString())
            }).jsonObject
        } catch (e: ApiError) {
            when (e.code) {
                "recipe_changed", "recipe_not_found" -> {
                    rules = emptyList()
                    refreshAt = Instant.MIN
                }
                "insufficient_resources", "inventory_full" -> Unit
                else -> throw e
            }
            return unchanged
        }
        check(receipt.long("lureId") == recipe.lure && receipt.long("quantity") > 0)
        val updated = buildJsonObject {
            put("id", recipe.lure)
            put("code", recipe.code)
            put("kind", "crafted")
            put("qty", (owned[recipe.lure] ?: 0L) + receipt.long("quantity"))
        }
        return Decision(lures.filterNot { it.long("id") == recipe.lure } + updated, canBuy = false)
    }
}
