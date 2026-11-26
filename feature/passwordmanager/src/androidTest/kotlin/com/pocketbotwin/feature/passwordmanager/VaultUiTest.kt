package com.pocketbotwin.feature.passwordmanager
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import com.pocketbotwin.core.designsystem.PocketTheme
import com.pocketbotwin.core.model.*
import org.junit.*

class VaultUiTest {
    @get:Rule val compose = createComposeRule()
    private val entry = VaultSummary("sample", "Example Mail", "example.invalid", "Test account")
    @Test fun searchAndDetailRevealCopyHide() {
        var query by mutableStateOf("")
        var detail by mutableStateOf(false)
        var copied: String? = null
        compose.setContent { PocketTheme {
            if (!detail) PasswordManagerScreen(listOf(entry), failure = null, configured = true,
                onSelect = { detail = true }, query = query, onQuery = { query = it })
            else VaultDetailScreen(VaultUiState(selected = entry, credential = remember { VaultCredential(entry.id, "test@example.invalid", "fake-only-password") }),
                { detail = false }, {}, { copied = it })
        } }
        compose.onNodeWithText("Search websites & apps").performTextInput("EXAMPLE")
        compose.onNodeWithText("Example Mail").performScrollTo().performClick()
        compose.onNodeWithText("fake-only-password").assertDoesNotExist()
        compose.onNodeWithText("Show password").performScrollTo().performClick()
        compose.onNodeWithText("fake-only-password").assertExists()
        compose.onNodeWithText("Copy password").performScrollTo().performClick()
        compose.runOnIdle { Assert.assertEquals("fake-only-password", copied) }
        compose.onNodeWithText("Hide password").performScrollTo().performClick()
        compose.onNodeWithText("fake-only-password").assertDoesNotExist()
        compose.onNodeWithText("Back to passwords").performScrollTo().performClick()
        compose.onNodeWithText("Search websites & apps").assertTextContains("EXAMPLE")
    }
    @Test fun allThemesAndLargeChineseLabelsKeepListUsable() {
        var theme by mutableStateOf(ThemeMode.LIGHT)
        compose.setContent {
            val density = LocalDensity.current.density
            CompositionLocalProvider(LocalDensity provides Density(density, 1.8f)) {
                PocketTheme(preferences = Preferences(theme = theme, navigationLabelLanguage = NavigationLabelLanguage.CHINESE_SIMPLIFIED)) {
                    PasswordManagerScreen(listOf(entry), failure = null, configured = true)
                }
            }
        }
        for (mode in listOf(ThemeMode.LIGHT, ThemeMode.DARK, ThemeMode.EVA_UNIT_01, ThemeMode.EVA_UNIT_02, ThemeMode.EVA_UNIT_03)) {
            compose.runOnIdle { theme = mode }
            compose.onNodeWithText("Example Mail").performScrollTo().assertIsDisplayed()
        }
    }
    @Test fun productionWithoutBackendShowsNoFixtures() {
        compose.setContent { PocketTheme { PasswordManagerScreen() } }
        compose.onNodeWithText("Your logins, in one place").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Example Mail").assertDoesNotExist()
        compose.onNodeWithText("Show password").assertDoesNotExist()
    }
}
