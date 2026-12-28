package com.macdroid.ui

/** Short texts shown on the Home screen. */
object HomeSummary {

    /** Time left in words, or null when it can't be estimated yet. */
    fun timeLeft(seconds: Long): String? = when {
        seconds <= 0L -> null
        seconds < 60L -> "$seconds s left"
        seconds < 3600L -> "${(seconds + 59L) / 60L} min left"
        else -> {
            val hours = seconds / 3600L
            val minutes = (seconds % 3600L) / 60L
            if (minutes == 0L) "$hours h left" else "$hours h $minutes min left"
        }
    }

    /** Label in the middle of the line that joins the phone and the Mac. */
    fun linkLabel(connected: Boolean, connecting: Boolean, hasPairedMac: Boolean, latencyMs: Long?): String = when {
        connected -> latencyMs?.let { "$it ms" } ?: "On"
        connecting -> "Linking"
        hasPairedMac -> "Off"
        else -> "No link"
    }
}
