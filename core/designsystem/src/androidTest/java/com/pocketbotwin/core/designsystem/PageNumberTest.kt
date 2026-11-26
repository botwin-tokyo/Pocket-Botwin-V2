package com.pocketbotwin.core.designsystem

import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import org.junit.Rule
import org.junit.Test

class PageNumberTest {
    @get:Rule val compose = createComposeRule()

    @Test fun railSelectionNumbersEveryPageHeader() {
        compose.setContent {
            var selected by remember { mutableStateOf(TerminalDestination.Home) }
            val density = Density(LocalDensity.current.density, 1f)
            CompositionLocalProvider(LocalDensity provides density) {
                PocketTheme {
                    TerminalScaffold(selected, { selected = it }) { SectionHeader(selected.label) }
                }
            }
        }
        for (destination in TerminalDestination.entries) {
            val item = compose.onNodeWithTag("nav-${destination.name.lowercase()}")
            if (destination != TerminalDestination.Settings) item.performScrollTo()
            item.performClick()
            compose.onNodeWithText(destination.code).assertIsDisplayed()
        }
    }

    @Test fun drawerSelectionMatchesCurrentPageNumber() {
        compose.setContent {
            var selected by remember { mutableStateOf(TerminalDestination.Home) }
            val density = Density(LocalDensity.current.density, 2f)
            CompositionLocalProvider(LocalDensity provides density) {
                PocketTheme {
                    TerminalScaffold(selected, { selected = it }) { SectionHeader(selected.label) }
                }
            }
        }
        compose.onNodeWithContentDescription("Open navigation menu").performClick()
        compose.onNodeWithText("17  Settings", substring = true).performClick()
        compose.onNodeWithText("17  Settings").assertIsDisplayed()
        compose.onNodeWithText("17").assertIsDisplayed()
    }
}
