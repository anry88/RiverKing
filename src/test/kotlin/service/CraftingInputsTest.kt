package service

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import service.KeepnetService.Balance

class CraftingInputsTest {
    private fun group(name: String, amounts: List<Long>) = amounts.mapIndexed { index, units ->
        val size = index + 1
        Balance("${name}_$size", "fresh", name, size.toString(), size, units, units / size)
    }

    @Test fun matchesExhaustiveWholeFishSelection() {
        val random = Random(111)
        // Independent reference: enumerate all whole-fish combinations per group,
        // then try every eligible split of the entire order between groups.
        fun possible(rows: List<Balance>): List<Long> {
            var sums = setOf(rows.sumOf { it.remainder })
            for (row in rows) sums = sums.flatMap { sum ->
                (0L..row.fishCount).map { sum + it * row.unitsPerCatch }
            }.toSet()
            return sums.sorted()
        }
        repeat(1000) {
            fun stock() = List(3) { random.nextLong(0, 25) }
            val required = group("peaceful", stock())
            val other = group("predator", stock())
            val a = possible(required)
            val b = possible(other)
            val total = random.nextLong(1, a.last() + b.last() + 1)
            val minimum = random.nextLong(0, minOf(total, a.last()) + 1)
            val inputs = CraftingInputs.plan(required + other, if (minimum == 0L) "any" else "peaceful", minimum, total)
            fun debit(row: Balance) = inputs[row.category] ?: 0L
            val paid = required.sumOf(::debit)
            assertTrue(paid >= minimum)
            assertEquals(total, inputs.values.sum())
            assertTrue((required + other).all { debit(it) in 0..it.units })
            val old = (required + other).sumOf { minOf(it.remainder, debit(it)) }
            assertEquals(minOf(total, a.first() + minOf(b.first(), total - minimum)), old)
            val least = (maxOf(minimum, total - b.last())..minOf(total, a.last())).minOf { amount ->
                a.first { it >= amount } + b.first { it >= total - amount } - total
            }
            val left = (required + other).sumOf { (it.units - debit(it)) % it.unitsPerCatch }
            assertEquals(least, left, "Order $total, minimum $minimum, $required, $other, $inputs")
        }
    }

    @Test fun largeOrdersDoNotOverflowOrIterateOverBatches() {
        val rows = listOf("peaceful", "predator").flatMap { group(it, List(3) { Long.MAX_VALUE }) }
        val total = 30L * Int.MAX_VALUE
        val inputs = CraftingInputs.plan(rows, "predator", 18L * Int.MAX_VALUE, total)
        assertEquals(total, inputs.values.sum())
        assertEquals(18L * Int.MAX_VALUE, inputs.filterKeys { it.startsWith("predator") }.values.sum())
        assertTrue(rows.all { (it.units - (inputs[it.category] ?: 0L)) % it.unitsPerCatch == 0L })
    }
}
