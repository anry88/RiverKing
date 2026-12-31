package service

import service.KeepnetService.Balance

/** All six categories are from the water required by the recipe. */
internal object CraftingInputs {
    private data class Portion(val small: Long, val medium: Long, val large: Long, val change: Int)

    private class Group(rows: List<Balance>, limit: Long) {
        val sizes = rows.sortedBy { it.unitsPerCatch }
        private val small = sizes[0].fishCount.coerceAtMost(limit)
        private val medium = sizes[1].fishCount.coerceAtMost(limit / 2 + 1)
        private val large = sizes[2].fishCount.coerceAtMost(limit / 3 + 1)
        val capacity = sizes.fold(0L) { sum, row -> sum + minOf(row.fishCount * row.unitsPerCatch, limit - sum) }

        // The next attainable sum is at most one large fish away. Keep any
        // unused part in its original category by charging only the exact debit.
        fun portion(amount: Long): Portion {
            for (change in 0..2) {
                val target = amount + change
                val mostSmall = minOf(small, target)
                // Consecutive attainable totals of twos and threes differ by at most three.
                for (ones in mostSmall downTo maxOf(0, mostSmall - 2)) {
                    val rest = target - ones
                    var threes = (rest - 2 * medium + 2).coerceAtLeast(0) / 3
                    if ((rest - threes) % 2 != 0L) threes++
                    if (threes > large || 3 * threes > rest) continue
                    val excess = change.toLong()
                    return if (threes > 0) Portion(ones, rest - 3 * threes, 3 * threes - excess, change)
                    else Portion(ones, rest - excess, 0, change)
                }
            }
            error("Insufficient whole fish")
        }
    }

    fun plan(sources: List<Balance>, group: String, minimum: Long, total: Long): Map<String, Long> {
        val inputs = sortedMapOf<String, Long>()
        val first = if (group == "any") "peaceful" else group
        val required = Group(sources.filter { it.group == first }, total)
        val other = Group(sources.filter { it.group != first }, total)
        fun takeChange(rows: List<Balance>, limit: Long): Long {
            var left = limit
            for (row in rows) {
                val debit = minOf(left, row.remainder)
                if (debit > 0) inputs[row.category] = debit
                left -= debit
            }
            return limit - left
        }
        val used = takeChange(required.sizes, total)
        val need = maxOf(0, minimum - used)
        val remaining = total - used - takeChange(other.sizes, total - used - need)
        val low = maxOf(need, remaining - other.capacity)
        val high = minOf(remaining, required.capacity)

        // Six units can be exchanged between groups without changing the remainder.
        // Without a block of six of any one size there can be at most 5 + 4 + 3
        // units. Allow two more for a partial fish. Larger splits cannot improve
        // on the first 15, even for MAX. Ties keep the old group preference.
        var split = low
        var leastChange = Int.MAX_VALUE
        for (amount in low..minOf(high, low + 14)) {
            val change = required.portion(amount).change + other.portion(remaining - amount).change
            if (change < leastChange) {
                split = amount
                leastChange = change
                if (change == 0) break
            }
        }
        fun charge(source: Group, part: Portion) {
            val amounts = longArrayOf(part.small, part.medium, part.large)
            source.sizes.forEachIndexed { index, row ->
                val debit = amounts[index]
                if (debit > 0) inputs[row.category] = (inputs[row.category] ?: 0L) + debit
            }
        }
        charge(required, required.portion(split))
        charge(other, other.portion(remaining - split))
        return inputs
    }
}
