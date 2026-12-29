package com.riverking.mobile.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LureChangeAutoCastTest {
    @Test
    fun `using the last bait stops auto-cast when the selection clears`() {
        assertFalse(autoCastAfterLureChange(previousLureId = 1L, newLureId = null, autoCastEnabled = true))
    }

    @Test
    fun `changing the lure stops auto-cast until explicitly re-enabled`() {
        assertFalse(autoCastAfterLureChange(previousLureId = 1L, newLureId = 2L, autoCastEnabled = true))
    }

    @Test
    fun `reselecting the current lure keeps auto-cast running`() {
        assertTrue(autoCastAfterLureChange(previousLureId = 2L, newLureId = 2L, autoCastEnabled = true))
    }

    @Test
    fun `changing the lure while auto-cast is off stays off`() {
        assertFalse(autoCastAfterLureChange(previousLureId = 1L, newLureId = 2L, autoCastEnabled = false))
    }

    @Test
    fun `a profile without a previous lure stops auto-cast on selection`() {
        assertFalse(autoCastAfterLureChange(previousLureId = null, newLureId = 1L, autoCastEnabled = true))
    }
}
