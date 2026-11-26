package com.pocketbotwin.core.designsystem

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TerminalLayoutTest {
    @Test fun railBreakpointsUseUsableWindowWidth() {
        assertEquals(56.dp, terminalRailWidth(320.dp))
        assertEquals(56.dp, terminalRailWidth(359.dp))
        assertEquals(68.dp, terminalRailWidth(360.dp))
        assertEquals(68.dp, terminalRailWidth(599.dp))
        assertEquals(80.dp, terminalRailWidth(600.dp))
        assertEquals(80.dp, terminalRailWidth(840.dp))
    }

    @Test fun largeTypeUsesFullWidthDrawer() {
        assertFalse(useTerminalDrawer(390.dp, 1f))
        assertFalse(useTerminalDrawer(390.dp, 1.3f))
        assertTrue(useTerminalDrawer(390.dp, 1.5f))
        assertTrue(useTerminalDrawer(840.dp, 2f))
    }

    @Test fun navigationOrderIsStable() {
        assertEquals(listOf("Home", "Calendar", "News", "Lists", "Notes", "Meeting", "Contacts", "Workout",
            "Breathing", "Health", "Shopping", "Translate", "Lights", "Transfer", "Password Manager", "Skills", "Settings"),
            TerminalDestination.entries.map { it.label })
        assertEquals((1..17).map { it.toString().padStart(2, '0') }, TerminalDestination.entries.map { it.code })
    }
}
