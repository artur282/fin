package com.artur282.fin.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class FinTabTest {

    @Test
    fun spanishBarLabelShortensOnlyMoves() {
        assertEquals("Movs", barLabel(FinTab.MOVES, "es"))
        assertEquals("Moves", barLabel(FinTab.MOVES, "en"))
        FinTab.entries.filter { it != FinTab.MOVES }.forEach { tab ->
            assertEquals(tab.label, barLabel(tab, "es"))
            assertEquals(tab.label, barLabel(tab, "en"))
        }
    }
}
