package com.macdroid.ui

import com.macdroid.core.ClipboardSyncMode

/** The category pages behind the Settings home. */
enum class SettingsPage(val title: String) {
    DEVICES("Devices"),
    CLIPBOARD("Clipboard"),
    FILES("Files"),
    NOTIFICATIONS("Notifications"),
    SCREEN("Screen, camera and control"),
    GENERAL("General"),
    ABOUT("Security and about")
}

/** One-line status texts shown under each category on the Settings home. */
object SettingsSummary {

    fun connection(pairedCount: Int, connectedNames: List<String>): String = when {
        connectedNames.size > 1 -> "Connected to ${connectedNames.size} Macs"
        connectedNames.size == 1 -> "Connected to ${connectedNames[0]}"
        pairedCount > 0 -> "Not connected"
        else -> "No Mac paired yet"
    }

    fun devices(pairedCount: Int, connectedCount: Int): String {
        if (pairedCount == 0) return "No Mac paired"
        val macs = if (pairedCount == 1) "1 Mac paired" else "$pairedCount Macs paired"
        return when {
            connectedCount == 0 -> "$macs, offline"
            pairedCount == 1 -> "$macs, online"
            else -> "$macs, $connectedCount online"
        }
    }

    fun clipboardTitle(mode: ClipboardSyncMode): String = when (mode) {
        ClipboardSyncMode.TWO_WAY -> "Two-way"
        ClipboardSyncMode.ANDROID_TO_MAC -> "Phone to Mac"
        ClipboardSyncMode.MAC_TO_ANDROID -> "Mac to phone"
        ClipboardSyncMode.DISABLED -> "Off"
    }

    fun clipboard(mode: ClipboardSyncMode, syncsFromOtherApps: Boolean): String = when (mode) {
        ClipboardSyncMode.DISABLED -> "Sync is off"
        ClipboardSyncMode.MAC_TO_ANDROID -> clipboardTitle(mode)
        else -> clipboardTitle(mode) + if (syncsFromOtherApps) ", syncs from any app" else ", while DexoLink is open"
    }

    fun files(receiving: Boolean, autoAccept: Boolean): String = when {
        !receiving -> "Receiving off"
        autoAccept -> "Receiving on, accepted automatically"
        else -> "Receiving on, asks you first"
    }

    fun notifications(shared: Boolean, canForward: Boolean, hasAccess: Boolean): String = when {
        !shared -> "Not shared"
        !canForward -> "Mac alerts shown on this phone"
        !hasAccess -> "Needs notification access"
        else -> "Shared with your Mac"
    }

    fun screen(view: Boolean, control: Boolean, camera: Boolean): String {
        val allowed = listOfNotNull(
            "see".takeIf { view },
            "control".takeIf { control }
        )
        val phone = if (allowed.isEmpty()) null else "${allowed.joinToString(" and ")} this phone"
        return when {
            phone != null && camera -> "Mac can $phone, and use its camera"
            phone != null -> "Mac can $phone"
            camera -> "Mac can use this phone's camera"
            else -> "Mac can't see or control this phone"
        }
    }
}
