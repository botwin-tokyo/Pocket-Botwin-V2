package com.pocketbotwin.app
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
class HealthServerSyncUiTest {
    @get:Rule val compose=createComposeRule()
    @Test fun manualButtonAndReceiptDetails() {
        var sends=0
        compose.setContent {HealthServerSyncPanel(HealthServerSyncUi(configured=true,message="Queued offline",quarantined=3,pending=1,ready=false),{sends++},{},{})}
        compose.onNodeWithText("Health Server Sync").performClick()
        assertEquals(1,sends)
        compose.onNodeWithText("Details").performClick()
        compose.onNodeWithText("Pending batches: 1").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("All receipts: 0 accepted or duplicate · 3 quarantined · 0 errors").assertExists()
    }
    @Test fun unconfiguredCannotSend() {
        compose.setContent {HealthServerSyncPanel(HealthServerSyncUi(),{error("Must not send")},{},{})}
        compose.onNodeWithText("Health Server Sync").assertIsNotEnabled()
        compose.onNodeWithText("Connect health server").assertIsDisplayed()
    }
}
