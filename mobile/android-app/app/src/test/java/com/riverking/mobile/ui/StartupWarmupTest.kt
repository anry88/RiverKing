package com.riverking.mobile.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class StartupWarmupTest {
    @Test
    fun `first cast warm-up skips secondary leaderboards`() {
        // RIV-54: LeadersScreen loads ratings on entry, so a startup ratings
        // fetch only competes with the first cast. Keep the startup set to
        // badge/prize surfaces and fail if a secondary board creeps back in.
        assertEquals(
            listOf(
                WarmupSurface.GUIDE,
                WarmupSurface.SHOP,
                WarmupSurface.REFERRALS,
                WarmupSurface.CLUB,
                WarmupSurface.TOURNAMENTS,
            ),
            startupWarmupSurfaces(showReferrals = true),
        )
    }

    @Test
    fun `referrals stay out when the panel is unavailable`() {
        assertEquals(
            listOf(
                WarmupSurface.GUIDE,
                WarmupSurface.SHOP,
                WarmupSurface.CLUB,
                WarmupSurface.TOURNAMENTS,
            ),
            startupWarmupSurfaces(showReferrals = false),
        )
    }
}
