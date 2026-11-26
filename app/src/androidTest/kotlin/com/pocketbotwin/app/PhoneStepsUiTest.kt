package com.pocketbotwin.app

import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.pocketbotwin.core.designsystem.PocketTheme
import org.junit.Rule
import org.junit.Test
import org.junit.Assert.*
import java.time.*

class PhoneStepsUiTest {
    @get:Rule val compose=createComposeRule()
    @Test fun goalAndPauseControlsAndMissingHistoryAreHonest() {
        val zone=ZoneId.systemDefault();val date=LocalDate.now(zone);val start=date.atStartOfDay(zone).toInstant().toEpochMilli()
        val day=PhoneStepDay("fixture",date.toString(),zone.id,start,start+3600000,listOf(StepInterval(start,start+3600000,1234)),start+3600000)
        var savedGoal=0;var paused=false
        compose.setContent {PocketTheme(dark=true) {
            PhoneStepsScreen(PhoneStepsState(PhoneStepSettings(enabled=true,subscribed=true),listOf(day),message="Fixture recording"),"",true,
                onEnable={},onRefresh={},onPause={paused=true},onGoal={savedGoal=it},onRing={})
        }}
        compose.onNodeWithTag("phone-step-total").assertTextEquals("1,234")
        compose.onNodeWithText("Change daily goal").performClick()
        compose.onNodeWithText("100-100,000 steps").performTextReplacement("9000")
        compose.onNodeWithText("Save goal").performClick()
        compose.runOnIdle {assertEquals(9000,savedGoal)}
        compose.onNodeWithTag("phone-steps-page").performScrollToNode(hasText("Pause steps"))
        compose.onNodeWithText("Pause steps").performClick()
        compose.onNodeWithText("Keep recording").performClick()
        compose.runOnIdle {assertFalse(paused)}
        compose.onNodeWithTag("phone-steps-page").performScrollToNode(hasText("Previous"))
        compose.onNodeWithText("Previous").performClick()
        compose.onNodeWithText("No saved reading for this day").assertExists()
        compose.onNodeWithTag("phone-steps-page").performScrollToNode(hasText("PAST SEVEN DAYS"))
        compose.onNodeWithText("-- means no saved reading").assertExists()
    }
    @Test fun largeTextStillAllowsSetupAndHistoryNavigation() {
        compose.setContent {
            val density=androidx.compose.ui.platform.LocalDensity.current
            CompositionLocalProvider(androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(density.density,2f)) {
                PocketTheme(dark=true) {PhoneStepsScreen(PhoneStepsState(),"",false,{},{},{},{},{})}
            }
        }
        compose.onNodeWithTag("phone-steps-page").performScrollToNode(hasText("Allow Physical activity"))
        compose.onNodeWithText("Allow Physical activity").assertIsDisplayed()
        compose.onNodeWithTag("phone-steps-page").performScrollToNode(hasText("View ring step records separately"))
        compose.onNodeWithText("View ring step records separately").assertIsDisplayed()
    }
}
