package com.pocketbotwin.feature.health

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.pocketbotwin.core.model.*
import kotlinx.coroutines.runBlocking
import org.junit.*

class HealthScreenTest {
    @get:Rule val compose=createComposeRule()
    private lateinit var db:HealthDatabase
    private lateinit var repo:RoomHealthRepository
    @Before fun setup(){db=Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(),HealthDatabase::class.java).build();repo=RoomHealthRepository(db)}
    @After fun close(){db.close()}
    private fun screen(){compose.setContent {MaterialTheme {HealthScreen(repo,{Text("Stopped")},{_,_,_,_->},{},{},{})}}}
    @Test fun emptyHistoryAndDateNavigation() {
        screen()
        compose.waitUntil(5000){compose.onAllNodesWithTag("health-loading").fetchSemanticsNodes().isEmpty() && compose.onAllNodesWithTag("health-latest").fetchSemanticsNodes().size==1}
        compose.onNodeWithTag("health-page").performScrollToNode(hasTestTag("health-latest"))
        compose.onNodeWithTag("health-latest").assertTextEquals("No readings yet")
        compose.onNodeWithText("Previous day").performClick()
        compose.onNodeWithText("Next day").assertIsEnabled()
        compose.onNodeWithText("Today").performClick()
        compose.onNodeWithText("Next day").assertIsNotEnabled()
    }
    @Test fun savedReadingAppearsAndDateChangeDoesNotLeakIt() {
        runBlocking {repo.append(HealthEvent("fixture/0","fixture",0,System.currentTimeMillis(),0,HeartRateSource.IMPORTED_OBSERVER,"heart_rate","Synthetic UI fixture",bpm=73))}
        screen()
        compose.waitUntil(5000){compose.onAllNodesWithText("73 BPM").fetchSemanticsNodes().isNotEmpty()}
        compose.onNodeWithTag("health-latest").assertTextEquals("73 BPM")
        compose.onNodeWithText("Previous day").performClick()
        compose.waitUntil(5000){compose.onAllNodesWithText("No readings yet").fetchSemanticsNodes().isNotEmpty()}
    }

    @Test fun scheduledTimelineShowsFailureAndReadingDetails() {
        val now=System.currentTimeMillis()
        runBlocking {
            repo.saveRun(HealthRun("run",now,anchorAt=now,anchorElapsed=0,bootId="b"))
            repo.claimAttempt(HealthAttempt("a","run",0,0,now,0,"b"))
            repo.beginAttempt("a",99,now,0)
            repo.finishAttempt("a",HealthAttemptOutcome.SUCCESS,now,"Owned-session result saved",HealthEvent("fixture/0","fixture",0,now,0,HeartRateSource.INDEPENDENT_RING,"heart_rate","fixture",bpm=73,protocolSession=99))
            repo.claimAttempt(HealthAttempt("b","run",0,1,now+1,900000,"b"))
            repo.finishAttempt("b",HealthAttemptOutcome.OFF_BODY,now+1,"Fresh ring report says off body")
        }
        screen()
        compose.onNodeWithTag("health-page").performScrollToNode(hasText("Records & coverage"))
        compose.onNodeWithText("Records & coverage").performClick()
        compose.onNodeWithTag("health-page").performScrollToNode(hasTestTag("health-coverage"))
        compose.onNodeWithTag("health-coverage").assertTextEquals("1 / 2 completed eligible slots saved")
        compose.onNodeWithTag("health-page").performScrollToNode(hasText("Fresh ring report says off body"))
        compose.onNodeWithText("Fresh ring report says off body").assertExists()
        compose.onNodeWithTag("health-page").performScrollToNode(hasText("Owned-session result saved"))
        compose.onNodeWithText("Owned-session result saved").performClick()
        compose.onNode(hasText("73 BPM") and hasAnyAncestor(isDialog())).assertExists()
        compose.onNodeWithText("automatic: success").assertExists()
        compose.onNodeWithText("Close").performClick()
    }
}
