package service

import db.*
import kotlinx.serialization.Serializable
import org.jetbrains.exposed.sql.*
import org.jetbrains.exposed.sql.SqlExpressionBuilder.minus
import org.jetbrains.exposed.sql.transactions.transaction
import java.time.Clock
import java.util.UUID

internal class CraftingService(private val clock: Clock = Clock.systemUTC()) {
    @Serializable
    data class Request(val version: Int, val lureId: Long, val batches: Int, val operationId: String? = null)

    @Serializable
    data class Target(val fishId: Long, val name: String, val rarity: String, val role: String)

    @Serializable
    data class Quote(
        val version: Int, val lureId: Long, val batches: Int, val quantity: Long, val coins: Long,
        val water: String, val group: String, val units: Long, val minimum: Long,
        val owned: Int, val availableBatches: Int, val inputs: Map<String, Long>,
        val missingCoins: Long, val missingUnits: Long, val missingGroupUnits: Long, val missingCapacity: Long,
    )

    @Serializable
    data class Recipe(val code: String, val name: String, val hint: String, val targets: List<Target>, val batch: Quote)

    @Serializable
    data class Workshop(
        val version: Int, val coins: Long, val categories: List<KeepnetService.Balance>, val recipes: List<Recipe>,
    )

    @Serializable
    data class Receipt(
        val craftId: Long, val operationId: String, val version: Int, val lureId: Long, val batches: Int,
        val quantity: Int, val coins: Long, val inputs: Map<String, Long>,
    )

    class Rejected(val code: String, val quote: Quote? = null) : RuntimeException(code)

    private data class Stock(
        val coins: Long, val categories: List<KeepnetService.Balance>, val lures: Map<Long, Int>,
    )

    private fun lockPlayer(userId: Long): ResultRow {
        check(DB.baitFishingEnabled)
        return Users.selectAll().where { Users.id eq userId }.forUpdate().single()
    }

    private fun stock(player: ResultRow): Stock {
        val uid = player[Users.id].value
        return Stock(
            player[Users.coins], KeepnetService.inventoryTx(uid).categories,
            InventoryLures.selectAll().where { InventoryLures.userId eq uid }
                .associate { it[InventoryLures.lureId].value to it[InventoryLures.qty] },
        )
    }

    private data class Rule(
        val lureId: Long, val quantity: Int, val price: Int, val units: Int, val minimum: Int,
        val eligible: Map<String, Boolean>,
    ) {
        fun quote(stock: Stock, batches: Int): Quote {
            val sources = stock.categories.filter { it.category in eligible }
            val water = sources.map { it.water }.distinct().single()
            val required = sources.filter { eligible.getValue(it.category) }
            val group = if (required.isEmpty()) "any" else required.map { it.group }.distinct().single()
            check(sources.size == 6 && (required.isEmpty() || required.size == 3))
            check(quantity > 0 && price > 0 && units > 3L * quantity && minimum in 0..units)
            check(minimum == 0 || required.isNotEmpty())
            val owned = stock.lures[lureId] ?: 0
            check(owned >= 0 && stock.coins >= 0 && sources.all { it.units >= 0 })
            val capacity = Int.MAX_VALUE - owned
            val count = batches.toLong()
            val cost = price * count
            val total = units * count
            val reserved = minimum * count
            val output = quantity * count

            // Six Long balances may overflow their sum. No request can use more than Int.MAX_VALUE batches.
            val limit = units.toLong() * Int.MAX_VALUE
            fun available(rows: List<KeepnetService.Balance>) =
                rows.fold(0L) { sum, row -> sum + minOf(row.units, limit - sum) }
            val all = available(sources)
            val matching = available(required)
            val max = minOf(
                stock.coins / price, all / units, (capacity / quantity).toLong(),
                if (minimum > 0) matching / minimum else Long.MAX_VALUE,
            ).toInt()
            val inputs = sortedMapOf<String, Long>()
            if (matching >= reserved && all >= total) {
                // RIV-30: reserve the required group, then use the other group before any surplus.
                fun take(rows: List<KeepnetService.Balance>, amount: Long): Long {
                    var remaining = amount
                    for (row in rows) {
                        val used = inputs[row.category] ?: 0L
                        val debit = minOf(remaining, row.units - used)
                        if (debit > 0) inputs[row.category] = used + debit
                        remaining -= debit
                        if (remaining == 0L) break
                    }
                    return remaining
                }
                val first = if (group == "any") "peaceful" else group
                val preferred = sources.filter { it.group == first }
                check(take(preferred, reserved) == 0L)
                val rest = take(sources.filter { it.group != first }, total - reserved)
                check(take(preferred, rest) == 0L)
            }
            return Quote(
                BaitCatalog.VERSION, lureId, batches, output, cost, water, group, total, reserved, owned, max, inputs,
                (cost - stock.coins).coerceAtLeast(0), (total - all).coerceAtLeast(0),
                (reserved - matching).coerceAtLeast(0), (output - capacity).coerceAtLeast(0),
            )
        }
    }

    private fun rules(lureId: Long? = null): List<Rule> {
        val categories = BaitRecipeCategories.selectAll().where { BaitRecipeCategories.version eq BaitCatalog.VERSION }
            .apply { if (lureId != null) andWhere { BaitRecipeCategories.output eq lureId } }
            .groupBy { it[BaitRecipeCategories.output].value }
        return (BaitRecipes innerJoin Lures).selectAll().where {
            (BaitRecipes.version eq BaitCatalog.VERSION) and (Lures.kind eq "crafted")
        }.apply { if (lureId != null) andWhere { BaitRecipes.output eq lureId } }
            .orderBy(BaitRecipes.output).map { row ->
                val id = row[BaitRecipes.output].value
                Rule(id, row[BaitRecipes.quantity], row[BaitRecipes.coins], row[BaitRecipes.units], row[BaitRecipes.minimum],
                    categories.getValue(id).associate {
                        it[BaitRecipeCategories.category] to it[BaitRecipeCategories.countsTowardMinimum]
                    })
            }
    }

    fun workshop(userId: Long): Workshop = transaction {
        val player = lockPlayer(userId)
        val stock = stock(player)
        val lang = player[Users.language]
        val profiles = (BaitProfiles innerJoin Lures).selectAll().where { BaitProfiles.version eq BaitCatalog.VERSION }
            .associateBy { it[BaitProfiles.lure].value }
        val targets = (FishBaitPreferences innerJoin Fish).selectAll().where {
            (FishBaitPreferences.version eq BaitCatalog.VERSION) and
                (FishBaitPreferences.role inList listOf("preferred", "alternatives"))
        }.orderBy(FishBaitPreferences.strength to SortOrder.DESC, Fish.id to SortOrder.ASC)
            .groupBy({ it[FishBaitPreferences.lure].value }) {
                Target(it[Fish.id].value, I18n.fish(it[Fish.name], lang), it[Fish.rarity], it[FishBaitPreferences.role])
            }
        Workshop(BaitCatalog.VERSION, stock.coins, stock.categories, rules().map { rule ->
            val profile = profiles.getValue(rule.lureId)
            Recipe(
                requireNotNull(profile[Lures.code]),
                profile[if (lang == "en") BaitProfiles.nameEn else BaitProfiles.nameRu],
                profile[if (lang == "en") BaitProfiles.hintEn else BaitProfiles.hintRu],
                targets[rule.lureId].orEmpty(), rule.quote(stock, 1),
            )
        })
    }

    private fun quote(request: Request, stock: Stock): Quote {
        if (request.version != BaitCatalog.VERSION) throw Rejected("recipe_changed")
        if (request.batches <= 0 || request.lureId <= 0) throw Rejected("invalid_request")
        val rule = rules(request.lureId).singleOrNull() ?: throw Rejected("recipe_not_found")
        return rule.quote(stock, request.batches)
    }

    fun preview(userId: Long, request: Request): Quote = transaction {
        quote(request, stock(lockPlayer(userId)))
    }

    fun execute(userId: Long, request: Request): Receipt = transaction {
        val raw = request.operationId ?: throw Rejected("invalid_request")
        if (raw.length != 36) throw Rejected("invalid_request")
        val op = runCatching { UUID.fromString(raw) }.getOrNull()
            ?.takeIf { it.toString().equals(raw, ignoreCase = true) } ?: throw Rejected("invalid_request")
        val player = lockPlayer(userId)
        // Look up committed operations before checking the current version or remaining inventory.
        val previous = BaitCraftLog.selectAll().where {
            (BaitCraftLog.user eq userId) and (BaitCraftLog.operation eq op)
        }.singleOrNull()
        if (previous != null) {
            if (previous[BaitCraftLog.version] != request.version || previous[BaitCraftLog.output].value != request.lureId ||
                previous[BaitCraftLog.batches] != request.batches) throw Rejected("operation_conflict")
            val id = previous[BaitCraftLog.id].value
            val inputs = BaitCraftInputs.selectAll().where { BaitCraftInputs.craft eq id }
                .associate { it[BaitCraftInputs.category] to it[BaitCraftInputs.units] }.toSortedMap()
            return@transaction Receipt(id, op.toString(), request.version, request.lureId, request.batches,
                previous[BaitCraftLog.quantity], previous[BaitCraftLog.coins], inputs)
        }
        val stock = stock(player)
        val plan = quote(request, stock)
        if (plan.missingCapacity > 0) throw Rejected("inventory_full", plan)
        if (plan.batches > plan.availableBatches) throw Rejected("insufficient_resources", plan)
        val output = Math.toIntExact(plan.quantity)
        check(plan.inputs.values.sum() == plan.units && plan.units > 3L * output)
        val id = BaitCraftLog.insertAndGetId {
            it[user] = userId
            it[operation] = op
            it[version] = plan.version
            it[BaitCraftLog.output] = plan.lureId
            it[batches] = plan.batches
            it[quantity] = output
            it[coins] = plan.coins
            it[createdAt] = clock.instant()
        }
        for ((key, amount) in plan.inputs) {
            check(KeepnetInventory.update({
                (KeepnetInventory.user eq userId) and (KeepnetInventory.category eq key) and
                    (KeepnetInventory.units greaterEq amount)
            }) { it[units] = units - amount } == 1)
            BaitCraftInputs.insert {
                it[craft] = id
                it[category] = key
                it[units] = amount
            }
        }
        check(Users.update({ (Users.id eq userId) and (Users.coins greaterEq plan.coins) }) {
            it[coins] = coins - plan.coins
        } == 1)
        if (plan.lureId in stock.lures) {
            check(InventoryLures.update({
                (InventoryLures.userId eq userId) and (InventoryLures.lureId eq plan.lureId) and
                    (InventoryLures.qty eq plan.owned)
            }) { it[qty] = Math.addExact(plan.owned, output) } == 1)
        } else {
            InventoryLures.insert {
                it[InventoryLures.userId] = userId
                it[lureId] = plan.lureId
                it[qty] = output
            }
        }
        Receipt(id.value, op.toString(), plan.version, plan.lureId, plan.batches, output, plan.coins, plan.inputs)
    }
}
