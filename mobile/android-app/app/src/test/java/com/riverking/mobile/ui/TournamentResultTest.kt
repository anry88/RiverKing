package com.riverking.mobile.ui

import com.riverking.mobile.auth.TournamentDto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TournamentResultTest {
    private val count = TournamentDto(1, "Tournament", 0, 1, metric = "count", prizePlaces = 3)
    private val ru = riverStrings("ru")
    private val en = riverStrings("en")

    @Test
    fun countUsesWholeFishEvenWithSpeciesOrRarityFilter() {
        for (tournament in listOf(count, count.copy(fish = "Карась"), count.copy(fishRarity = "rare"))) {
            assertTrue(tournament.isCount)
            for (n in listOf(0, 1, 23)) {
                assertEquals("$n шт.", tournamentMetricValueLabel(ru, tournament, n.toDouble()))
                assertEquals("$n fish", tournamentMetricValueLabel(en, tournament, n.toDouble()))
            }
        }
    }

    @Test
    fun weightKeepsKilogramsAndPrecision() {
        for (metric in listOf("largest", "smallest", "max_weight", "min_weight", "total_weight")) {
            val tournament = count.copy(metric = metric)
            assertFalse(tournament.isCount)
            assertEquals("23.00 кг", tournamentMetricValueLabel(ru, tournament, 23.0))
            assertEquals("1.25 kg", tournamentMetricValueLabel(en, tournament, 1.25))
        }
    }
}
