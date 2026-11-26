package com.pocketbotwin.feature.skills

import androidx.compose.runtime.*
import androidx.compose.foundation.layout.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.test.platform.app.InstrumentationRegistry
import com.pocketbotwin.core.designsystem.PocketTheme
import com.pocketbotwin.core.model.*
import java.io.File
import org.junit.*

class SkillsUiTest {
    @get:Rule val compose = createComposeRule()
    private val profile = ConnectionProfile(ConnectionId("fixture"), "Local Hermes", ConnectionMode.HERMES, EndpointIdentity("https://example.invalid"), ModelConfig("hermes-api-v1"), SecretRef("fixture"))
    private val source = SkillCatalogSource.from(profile)
    private val entries = listOf(AgentSkill("research", "Research notes", "Find reliable sources and organize findings into clear notes.", "Research"), AgentSkill("writing", "Writing assistant", "Draft and revise clear prose with examples.", "Writing"), AgentSkill("uncategorized", "Quick helper", "A skill without a category."))
    private fun state() = SkillCatalogState(source, SkillCatalogSnapshot(source, System.currentTimeMillis(), entries))
    @Test fun searchDetailBackAndSourceSelectionDoNotRefresh() {
        var requests = 0; var selected: String? = null
        compose.setContent { PocketTheme { SkillsScreen(state(), listOf(profile), null, "Local Hermes", { selected = it }, { requests++ }, {}) } }
        compose.onNodeWithTag("skills_search").performScrollTo().performTextInput("reliable")
        compose.onNodeWithText("Research notes").performScrollTo().performClick()
        compose.onNodeWithTag("skill_description").assertTextEquals(entries.first().description)
        compose.onNodeWithTag("skills_back").performClick()
        compose.onNodeWithTag("skills_search").performScrollTo().assertTextContains("reliable")
        compose.onNodeWithTag("skills_source").performClick()
        compose.onAllNodesWithText("Local Hermes").onLast().performClick()
        Assert.assertEquals(profile.id.value, selected)
        Assert.assertEquals(0, requests)
    }
    @Test fun emptyOfflineAndRemovedDetailRemainHonest() {
        var state by mutableStateOf(state())
        compose.setContent { PocketTheme { SkillsScreen(state, listOf(profile), null, "Local Hermes", {}, {}, {}) } }
        compose.onNodeWithText("Research notes").performScrollTo().performClick()
        compose.runOnIdle { state = state.copy(snapshot = state.snapshot!!.copy(entries = emptyList())) }
        compose.onNodeWithText("Skill no longer in this catalog").assertIsDisplayed()
        compose.onNodeWithTag("skills_back").performClick()
        compose.onNodeWithText("This agent returned an empty skills catalog.").performScrollTo().assertIsDisplayed()
        compose.runOnIdle { state = state.copy(snapshot = null, error = SkillCatalogResult.Failed(SkillCatalogError.NETWORK, "Cannot reach Hermes.")) }
        compose.onNodeWithText("Cannot reach Hermes.").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("This agent returned an empty skills catalog.").assertDoesNotExist()
    }
    @Test fun palettesLabelsAndLargeTextScreenshots() {
        var theme by mutableStateOf(ThemeMode.LIGHT)
        var language by mutableStateOf(NavigationLabelLanguage.JAPANESE)
        var scale by mutableFloatStateOf(1f)
        compose.setContent {
            val density = LocalDensity.current.density
            CompositionLocalProvider(LocalDensity provides Density(density, scale)) {
                PocketTheme(preferences = Preferences(theme = theme, navigationLabelLanguage = language)) {
                    SkillsScreen(state(), listOf(profile), null, "Local Hermes", {}, {}, {})
                }
            }
        }
        for (mode in listOf(ThemeMode.LIGHT, ThemeMode.DARK, ThemeMode.EVA_UNIT_01, ThemeMode.EVA_UNIT_02, ThemeMode.EVA_UNIT_03)) {
            compose.runOnIdle { theme = mode }
            compose.onNodeWithText("Research notes").performScrollTo().assertIsDisplayed()
            capture("skills-${mode.name}")
        }
        compose.runOnIdle { language = NavigationLabelLanguage.CHINESE_SIMPLIFIED; scale = 1.8f }
        compose.onNodeWithText("Research notes").performScrollTo().assertIsDisplayed()
        capture("skills-large-chinese")
        compose.onNodeWithText("Research notes").performClick()
        compose.onNodeWithTag("skill_description").performScrollTo().assertIsDisplayed()
        capture("skills-detail-large")
    }
    @Test fun shortNarrowWindowKeepsCardsAndDetailReachable() {
        compose.setContent { PocketTheme { Box(Modifier.width(320.dp).height(280.dp)) {
            SkillsScreen(state(), listOf(profile), null, "Local Hermes", {}, {}, {})
        } } }
        compose.onNodeWithTag("skills_list").performScrollToNode(hasText("Research notes"))
        compose.onNodeWithText("Research notes").performClick()
        compose.onNodeWithTag("skill_description").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("skills_back").performClick()
        compose.onNodeWithTag("skills_list").performScrollToNode(hasTestTag("skills_search"))
        compose.onNodeWithTag("skills_search").assertIsDisplayed()
    }
    private fun capture(name: String) {
        val dir = File(InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir(null), "skills-screenshots").apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { compose.onRoot().captureToImage().asAndroidBitmap().compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
    }
}
