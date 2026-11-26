package com.pocketbotwin.app

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test

class HealthNavigationTest {
    @get:Rule val compose=createAndroidComposeRule<MainActivity>()
    @Test fun healthHasItsOwnDestinationAndSurvivesRecreation() {
        runBlocking {ApplicationProvider.getApplicationContext<PocketApplication>().root.settings.finishOnboarding()}
        compose.waitUntil(10000){compose.onAllNodesWithTag("nav-health").fetchSemanticsNodes().isNotEmpty()}
        compose.onNodeWithTag("nav-health").performScrollTo().performClick()
        compose.onNodeWithTag("health-page").assertExists()
        compose.activityRule.scenario.recreate()
        compose.waitUntil(10000){compose.onAllNodesWithTag("health-page").fetchSemanticsNodes().isNotEmpty()}
        compose.onNodeWithTag("nav-home").performScrollTo().performClick()
        compose.onNodeWithTag("health-page").assertDoesNotExist()
        compose.onNodeWithTag("nav-health").performScrollTo().performClick()
        compose.onNodeWithTag("health-latest").assertExists()
    }
}
