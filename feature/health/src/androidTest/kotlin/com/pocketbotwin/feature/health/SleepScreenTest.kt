package com.pocketbotwin.feature.health

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.pocketbotwin.core.model.*
import kotlinx.coroutines.runBlocking
import org.junit.*
import java.time.Instant

class SleepScreenTest {
    @get:Rule val compose=createComposeRule()
    private lateinit var db:HealthDatabase
    private lateinit var repo:RoomSleepRepository
    @Before fun setup(){db=Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(),HealthDatabase::class.java).build();repo=RoomSleepRepository(db)}
    @After fun close(){db.close()}
    private fun screen(){compose.setContent {MaterialTheme {SleepScreen(repo,onImport={},onExport={_,_,_->},onDelete={})}}}
    @Test fun emptyViewExplainsUnavailableSyncWithoutFakeStages() {
        screen()
        compose.onNodeWithText("Manage sleep").performClick()
        compose.onNodeWithText("Import sleep archive").assertIsEnabled()
        compose.onNodeWithTag("sleep-page").performScrollToNode(hasText("No sleep records in this view.",substring=true))
        compose.onNodeWithText("No sleep records in this view.",substring=true).assertExists()
    }
    @Test fun latestOldNightOpensAndOlderNavigationKeepsUnknownSleepUnknown() {
        val end=Instant.parse("2025-08-15T08:00:00Z").toEpochMilli()
        runBlocking {repo.importSleep(listOf(SleepRecord(SleepSource.SYNTHETIC,"older","fixture",end-3600000,end,0),SleepRecord(SleepSource.SYNTHETIC,"newer","fixture",end+86400000-3600000,end+86400000,0)))}
        screen()
        compose.onNodeWithTag("sleep-page").performScrollToNode(hasText("2025-08-16",substring=false))
        compose.onNodeWithText("2025-08-16",substring=false).assertExists()
        compose.onNodeWithTag("sleep-page").performScrollToNode(hasText("Older night"))
        compose.onNodeWithText("Older night").performClick()
        compose.onNodeWithText("2025-08-15",substring=false).assertExists()
        compose.onNodeWithTag("sleep-page").performScrollToNode(hasText("Reported sleep: Unavailable"))
        compose.onNodeWithText("Reported sleep: Unavailable").assertExists()
    }
}
