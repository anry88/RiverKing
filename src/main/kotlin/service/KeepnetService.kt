package service

import db.*
import kotlinx.serialization.Serializable
import org.jetbrains.exposed.sql.*
import java.time.Instant

internal object KeepnetService {
    @Serializable
    data class Balance(
        val category: String,
        val water: String,
        val group: String,
        val size: String,
        val unitsPerCatch: Int,
        val units: Long,
        val fishCount: Long,
    ) {
        // Existing balances include change left from a previous recipe.
        val remainder get() = units % unitsPerCatch

        fun fishUsed(debit: Long) = fishCount - (units - debit) / unitsPerCatch
    }

    @Serializable
    data class Inventory(val categories: List<Balance>)

    fun inventoryTx(userId: Long): Inventory = Inventory(
        KeepnetCategories.leftJoin(
            KeepnetInventory,
            onColumn = { KeepnetCategories.code },
            otherColumn = { KeepnetInventory.category },
            additionalConstraint = { KeepnetInventory.user eq userId },
        ).selectAll()
            .orderBy(
                KeepnetCategories.water to SortOrder.ASC,
                KeepnetCategories.group to SortOrder.ASC,
                KeepnetCategories.units to SortOrder.ASC,
            )
            .map { row ->
                val units = row.getOrNull(KeepnetInventory.units) ?: 0L
                val perFish = row[KeepnetCategories.units]
                Balance(
                    row[KeepnetCategories.code], row[KeepnetCategories.water], row[KeepnetCategories.group],
                    row[KeepnetCategories.size], perFish, units, units / perFish,
                )
            },
    )

    // The caller holds the Users row lock through catch insertion and receipt finalization.
    fun creditCatchTx(userId: Long, catchId: Long, fishId: Long, plan: ResultRow, caughtAt: Instant) {
        check(plan[BaitActiveCasts.user].value == userId && plan[BaitActiveCasts.fish]?.value == fishId)
        val rules = plan[BaitActiveCasts.version]
        val profile = (FishDietProfiles innerJoin KeepnetCategories)
            .select(KeepnetCategories.code, KeepnetCategories.units)
            .where { (FishDietProfiles.version eq rules) and (FishDietProfiles.fish eq fishId) }.single()
        val key = profile[KeepnetCategories.code]
        val amount = profile[KeepnetCategories.units]
        KeepnetCatchCredits.insert {
            it[KeepnetCatchCredits.catchId] = catchId
            it[castId] = plan[BaitActiveCasts.castId]
            it[user] = userId
            it[version] = rules
            it[category] = key
            it[units] = amount
            it[createdAt] = caughtAt
        }
        with(KeepnetInventory) {
            val match = SqlExpressionBuilder.run { (user eq userId) and (category eq key) }
            val before = select(units).where { match }.singleOrNull()?.get(units)
            if (before == null) {
                insert {
                    it[user] = userId
                    it[category] = key
                    it[units] = amount.toLong()
                }
            } else {
                val after = Math.addExact(before, amount.toLong())
                check(update({ match }) { it[units] = after } == 1)
            }
        }
    }
}
