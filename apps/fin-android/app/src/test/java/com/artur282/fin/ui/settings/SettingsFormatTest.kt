package com.artur282.fin.ui.settings

import com.artur282.fin.data.update.UpdatePhase
import org.junit.Assert.assertEquals
import org.junit.Test

class SettingsFormatTest {

    @Test
    fun formatBytesUsesByteKilobyteAndMegabyteBoundaries() {
        assertEquals("0 B", formatBytes(0L))
        assertEquals("512 B", formatBytes(512L))
        assertEquals("1023 B", formatBytes(1023L))
        assertEquals("1 KB", formatBytes(1024L))
        assertEquals("2 KB", formatBytes(2048L))
        assertEquals("1.0 MB", formatBytes(1024L * 1024L))
        assertEquals("1.5 MB", formatBytes(1024L * 1024L + 512L * 1024L))
        assertEquals("10.0 MB", formatBytes(10L * 1024L * 1024L))
    }

    @Test
    fun updatePhaseLabelCoversEveryPhase() {
        assertEquals("Not checked", updatePhaseLabel(UpdatePhase.IDLE))
        assertEquals("Checking", updatePhaseLabel(UpdatePhase.CHECKING))
        assertEquals("Up to date", updatePhaseLabel(UpdatePhase.UP_TO_DATE))
        assertEquals("Update available", updatePhaseLabel(UpdatePhase.AVAILABLE))
        assertEquals("Downloading", updatePhaseLabel(UpdatePhase.DOWNLOADING))
        assertEquals("Ready to install", updatePhaseLabel(UpdatePhase.READY))
        assertEquals("Error", updatePhaseLabel(UpdatePhase.ERROR))
    }
}
