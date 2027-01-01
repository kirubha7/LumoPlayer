package com.pettagam.player.util

import java.util.Locale

/** 75000 -> "1:15", 3723000 -> "1:02:03". */
fun formatDuration(ms: Long): String {
    val totalSeconds = (if (ms < 0L) 0L else ms) / 1000L
    val hours = totalSeconds / 3600L
    val minutes = (totalSeconds % 3600L) / 60L
    val seconds = totalSeconds % 60L
    return if (hours > 0L) {
        String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds)
    } else {
        String.format(Locale.US, "%d:%02d", minutes, seconds)
    }
}
