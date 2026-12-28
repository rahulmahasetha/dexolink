package com.macdroid.ui

import com.macdroid.core.ClipboardSyncMode
import org.junit.Assert.assertEquals
import org.junit.Test

class SettingsSummaryTest {

    @Test
    fun connectionLineNamesTheMac() {
        assertEquals("No Mac paired yet", SettingsSummary.connection(0, emptyList()))
        assertEquals("Not connected", SettingsSummary.connection(1, emptyList()))
        assertEquals("Connected to Studio", SettingsSummary.connection(1, listOf("Studio")))
        assertEquals("Connected to 2 Macs", SettingsSummary.connection(3, listOf("Studio", "Air")))
    }

    @Test
    fun devicesLineCountsPairedAndOnline() {
        assertEquals("No Mac paired", SettingsSummary.devices(0, 0))
        assertEquals("1 Mac paired, online", SettingsSummary.devices(1, 1))
        assertEquals("1 Mac paired, offline", SettingsSummary.devices(1, 0))
        assertEquals("3 Macs paired, 2 online", SettingsSummary.devices(3, 2))
    }

    @Test
    fun clipboardLineFollowsTheDirection() {
        assertEquals("Two-way, syncs from any app", SettingsSummary.clipboard(ClipboardSyncMode.TWO_WAY, true))
        assertEquals("Phone to Mac, while DexoLink is open", SettingsSummary.clipboard(ClipboardSyncMode.ANDROID_TO_MAC, false))
        // Copying in other apps only matters when the phone sends its copies.
        assertEquals("Mac to phone", SettingsSummary.clipboard(ClipboardSyncMode.MAC_TO_ANDROID, true))
        assertEquals("Sync is off", SettingsSummary.clipboard(ClipboardSyncMode.DISABLED, true))
    }

    @Test
    fun filesLine() {
        assertEquals("Receiving on, accepted automatically", SettingsSummary.files(receiving = true, autoAccept = true))
        assertEquals("Receiving on, asks you first", SettingsSummary.files(receiving = true, autoAccept = false))
        assertEquals("Receiving off", SettingsSummary.files(receiving = false, autoAccept = true))
    }

    @Test
    fun notificationsLineReportsMissingAccess() {
        assertEquals("Not shared", SettingsSummary.notifications(shared = false, canForward = true, hasAccess = true))
        assertEquals("Shared with your Mac", SettingsSummary.notifications(shared = true, canForward = true, hasAccess = true))
        assertEquals("Needs notification access", SettingsSummary.notifications(shared = true, canForward = true, hasAccess = false))
        assertEquals("Mac alerts shown on this phone", SettingsSummary.notifications(shared = true, canForward = false, hasAccess = false))
    }

    @Test
    fun screenLineNeverHidesWhatTheMacCanDo() {
        assertEquals("Mac can't see or control this phone", SettingsSummary.screen(view = false, control = false, camera = false))
        assertEquals("Mac can see this phone", SettingsSummary.screen(view = true, control = false, camera = false))
        assertEquals("Mac can use this phone's camera", SettingsSummary.screen(view = false, control = false, camera = true))
        assertEquals("Mac can see and control this phone, and use its camera", SettingsSummary.screen(view = true, control = true, camera = true))
    }
}
