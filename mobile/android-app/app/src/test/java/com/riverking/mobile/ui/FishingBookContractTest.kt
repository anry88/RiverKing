package com.riverking.mobile.ui

import com.riverking.mobile.auth.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class FishingBookContractTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Test fun legacyProfilesAndCastsKeepTheirOriginalContract() {
        assertFalse(json.decodeFromString<MeCapabilitiesDto>("{}").serverBites)
        val start = DurableStartRequestDto("test", 1L)
        assertFalse(json.encodeToString(start).contains("autoCast"))
    }

    @Test fun guideFiltersKeepServerOrderAndMatchSingularGroups() {
        val page = json.decodeFromString<BookPage>("""{"title":"Рыбы","intro":"","rows":[],
            "filters":[{"group":"Обычная","label":"Обычные"},{"group":"Редкая","label":"Редкие"}]}""")
        assertEquals(listOf("Обычные", "Редкие"), page.filters.map { it.label })
        assertEquals("Редкая", page.filters.last().group)
        assertTrue(json.decodeFromString<BookPage>("""{"title":"Fish","intro":"","rows":[]}""").filters.isEmpty())
    }

    @Test fun weakBaitsRemainSelectableAndOrdersUseQuotedBatches() {
        val page = json.decodeFromString<BookPage>("""{"title":"Baits","intro":"",
            "rows":[{"label":"🔴 Corn ×2","lureId":9,"effectiveness":"none"}]}""")
        assertNull(page.rows.single().target)
        assertEquals(9L, page.rows.single().lureId)
        val q = json.decodeFromString<BatchQuote>("""{"version":2,"lureId":12,"batches":3,"quantity":15,
            "availableBatches":3,"coins":36,"inputs":{"fresh_predator_large":30}}""")
        val order = CraftOrder(q.version, q.lureId, q.batches, "same-operation")
        assertEquals(3, order.batches)
        assertFalse(json.encodeToString(order).contains("inputs"))
    }
}
