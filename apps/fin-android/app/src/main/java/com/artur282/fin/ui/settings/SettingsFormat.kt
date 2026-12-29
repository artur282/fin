package com.artur282.fin.ui.settings

import com.artur282.fin.data.update.UpdatePhase
import java.util.Locale

/** Label shown in the Updates card for the current update phase. */
internal fun updatePhaseLabel(phase: UpdatePhase): String = when (phase) {
    UpdatePhase.IDLE -> "Not checked"
    UpdatePhase.CHECKING -> "Checking"
    UpdatePhase.UP_TO_DATE -> "Up to date"
    UpdatePhase.AVAILABLE -> "Update available"
    UpdatePhase.DOWNLOADING -> "Downloading"
    UpdatePhase.READY -> "Ready to install"
    UpdatePhase.ERROR -> "Error"
}

/** Human-readable byte count for update downloads. */
internal fun formatBytes(bytes: Long): String = when {
    bytes >= 1024L * 1024L -> String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
    bytes >= 1024L -> String.format(Locale.US, "%.0f KB", bytes / 1024.0)
    else -> "$bytes B"
}
