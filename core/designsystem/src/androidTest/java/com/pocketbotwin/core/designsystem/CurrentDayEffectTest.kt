package com.pocketbotwin.core.designsystem

import androidx.compose.runtime.*
import androidx.compose.material3.Text
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import org.junit.Rule
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class CurrentDayEffectTest {
    @get:Rule val compose = createComposeRule()
    @Test fun pageEntryResetsOldDateButAllowsBrowsingUntilReentry() {
        var visible by mutableStateOf(true)
        var selected by mutableStateOf("2001-01-01")
        val zone = "Pacific/Kiritimati"
        val today = LocalDate.now(ZoneId.of(zone)).toString()
        compose.setContent { if (visible) { CurrentDayEffect(zone) { selected = it.toString() }; Text(selected) } }
        compose.onNodeWithText(today).assertExists()
        compose.runOnIdle { selected = "2002-02-02" }
        compose.onNodeWithText("2002-02-02").assertExists()
        compose.runOnIdle { visible = false }
        compose.waitForIdle()
        compose.runOnIdle { visible = true }
        compose.onNodeWithText(today).assertExists()
    }
}
