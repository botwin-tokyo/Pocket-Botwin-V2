package com.pocketbotwin.feature.skills

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.pocketbotwin.core.designsystem.PocketTheme
import org.junit.*

class SkillsSetupTest {
    @get:Rule val compose = createComposeRule()
    @Test fun enteringCatalogConnectionSavesOnlyOnExplicitTap() {
        var saved: List<String>? = null
        var back = false
        compose.setContent { PocketTheme { SkillsConnectionScreen({ back = true }, {}, { label, url, profile, key -> saved = listOf(label, url, profile, key); null }) } }
        compose.onNodeWithText("Display name").performScrollTo().performTextInput("Local Hermes")
        compose.onNodeWithText("HTTPS API mount URL").performScrollTo().performTextInput("https://pc.example/p/test")
        compose.onNodeWithText("Remote profile (optional)").performScrollTo().performTextInput("test")
        compose.onNodeWithText("Hermes API key").performScrollTo().performTextInput("synthetic-test-key")
        Assert.assertNull(saved)
        compose.onNodeWithText("Save catalog connection").performScrollTo().performClick()
        compose.waitUntil { back }
        Assert.assertEquals(listOf("Local Hermes", "https://pc.example/p/test", "test", "synthetic-test-key"), saved)
    }
}
