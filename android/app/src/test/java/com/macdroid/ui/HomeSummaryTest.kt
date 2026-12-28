package com.macdroid.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HomeSummaryTest {

    @Test
    fun timeLeftUsesTheLargestUsefulUnit() {
        assertNull(HomeSummary.timeLeft(0))
        assertEquals("12 s left", HomeSummary.timeLeft(12))
        assertEquals("1 min left", HomeSummary.timeLeft(60))
        assertEquals("3 min left", HomeSummary.timeLeft(121))
        assertEquals("1 h left", HomeSummary.timeLeft(3600))
        assertEquals("2 h 5 min left", HomeSummary.timeLeft(7500))
    }

    @Test
    fun linkLabelFollowsTheConnection() {
        assertEquals("12 ms", HomeSummary.linkLabel(connected = true, connecting = false, hasPairedMac = true, latencyMs = 12))
        assertEquals("On", HomeSummary.linkLabel(connected = true, connecting = false, hasPairedMac = true, latencyMs = null))
        assertEquals("Linking", HomeSummary.linkLabel(connected = false, connecting = true, hasPairedMac = true, latencyMs = 12))
        assertEquals("Off", HomeSummary.linkLabel(connected = false, connecting = false, hasPairedMac = true, latencyMs = 12))
        assertEquals("No link", HomeSummary.linkLabel(connected = false, connecting = false, hasPairedMac = false, latencyMs = null))
    }
}
