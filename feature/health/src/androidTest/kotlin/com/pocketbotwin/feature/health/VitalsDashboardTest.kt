package com.pocketbotwin.feature.health

import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.pocketbotwin.core.designsystem.*
import com.pocketbotwin.core.model.*
import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.Assert.*
import java.time.*
import java.io.File

class VitalsDashboardTest {
    @get:Rule val compose=createComposeRule()
    private val visit=androidx.compose.runtime.mutableIntStateOf(0)
    private lateinit var db:HealthDatabase
    private lateinit var health:RoomHealthRepository
    private lateinit var sleep:RoomSleepRepository
    @Before fun setup() {
        db=Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(),HealthDatabase::class.java).build()
        health=RoomHealthRepository(db);sleep=RoomSleepRepository(db)
    }
    @After fun close() {db.close()}
    private fun fixture()=runBlocking {
        val start=LocalDate.now().atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
        (0..6).forEach { day ->
            (0..15).forEach { i -> health.append(HealthEvent("fixture/$day/$i","fixture",(day*16+i).toLong(),start-day*86400000L+(i+1)*900000L,
                0,HeartRateSource.IMPORTED_OBSERVER,"heart_rate","Synthetic chart fixture",bpm=60+(i*7)%29)) }
        }
        val end=start+7*3600000L
        val stages=listOf(SleepStage.LIGHT,SleepStage.DEEP,SleepStage.REM,SleepStage.AWAKE,SleepStage.LIGHT,SleepStage.REM)
            .mapIndexed {i,stage -> SleepStageInterval(end-6*3600000+i*3600000L,end-5*3600000+i*3600000L,stage)}
        val r=SleepRecord(SleepSource.SYNTHETIC,"night","fixture",end-6*3600000,end,0,5*3600000,stages,"fixture")
        sleep.importSleep(listOf(r.copy(stages=emptyList(),stageAlgorithm=null),r))
    }
    private fun screen(scale:Float=1f) {
        compose.setContent {
            val density=LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density,scale)) {
                PocketTheme(dark=true) {
                    TerminalScaffold(TerminalDestination.Health,{}) {
                        HealthDashboardShell("15 min target · Disconnected",{}) {VitalsDashboard(health,sleep,{},{},resetToken=visit.intValue)}
                    }
                }
            }
        }
    }
    private fun screenshot(name:String) {
        val context=ApplicationProvider.getApplicationContext<android.content.Context>()
        File(context.getExternalFilesDir(null),name).outputStream().use {
            compose.onRoot().captureToImage().asAndroidBitmap().compress(android.graphics.Bitmap.CompressFormat.PNG,100,it)
        }
    }
    @Test fun splitNightUsesOneTimelineIncludingUnrecordedAwakeGap() {
        val zone=ZoneId.systemDefault()
        val end=LocalDate.now().atTime(3,33).atZone(zone).toInstant().toEpochMilli()
        val offset=zone.rules.getOffset(Instant.ofEpochMilli(end)).totalSeconds
        val firstStart=end-394*60000L
        val firstEnd=firstStart+227*60000L
        val secondStart=firstEnd+58*60000L
        runBlocking {sleep.importSleep(listOf(
            SleepRecord(SleepSource.SYNTHETIC,"first","fixture",firstStart,firstEnd,offset,227*60000L,listOf(SleepStageInterval(firstStart,firstEnd,SleepStage.LIGHT)),"fixture"),
            SleepRecord(SleepSource.SYNTHETIC,"second","fixture",secondStart,end,offset,109*60000L,listOf(SleepStageInterval(secondStart,end,SleepStage.DEEP)),"fixture")
        ))}
        screen()
        compose.onNodeWithTag("vitals-dashboard").performScrollToNode(hasText("Awake / unrecorded between sessions:",substring=true))
        compose.onNodeWithText("Awake / unrecorded between sessions: 0h 58m. Hatched gaps are not measured sleep stages.").assertExists()
        compose.onAllNodes(hasContentDescription("Hatched awake-row gaps",substring=true)).assertCountEquals(1)
    }
    @Test fun populatedDashboardAndWeekValuesPreserveMissingDay() {
        fixture();screen()
        compose.onNodeWithTag("vitals-dashboard").performScrollToNode(hasText("Heart rate details"))
        compose.waitUntil(30000) {compose.onAllNodesWithText("78 BPM").fetchSemanticsNodes().isNotEmpty()}
        screenshot("health-vitals.png")
        compose.onNodeWithText("Week").performClick()
        compose.onNodeWithTag("vitals-dashboard").performScrollToNode(hasText("Chart values"))
        compose.onNodeWithText("Chart values").performClick()
        compose.onNodeWithTag("vitals-dashboard").performScrollToNode(hasText("${LocalDate.now()}: 60–88 BPM · 16 readings"))
        compose.onNodeWithText("${LocalDate.now()}: 60–88 BPM · 16 readings").assertExists()
        compose.onNodeWithTag("vitals-dashboard").performScrollToNode(hasText("History"))
        compose.onNodeWithText("History").performClick()
        compose.onNodeWithText("Previous").performClick()
        compose.onNodeWithText("Today").performClick()
    }
    @Test fun sleepProjectionAndPlannedTabsAreHonest() {
        fixture();screen()
        compose.waitUntil(30000) {compose.onAllNodesWithText("5h 0m").fetchSemanticsNodes().isNotEmpty()}
        compose.onNodeWithText("5h 0m").assertExists()
        compose.onNodeWithTag("vitals-dashboard").performScrollToNode(hasText("Sleep details"))
        compose.onNodeWithText("1 segment(s) · 6h 0m classified").assertExists()
        screenshot("health-sleep.png")
        compose.onNodeWithText("Activity",useUnmergedTree=true).performClick()
        compose.onNodeWithText("YOUR DAILY ACTIVITY").assertExists()
        screenshot("health-activity.png")
        compose.onNodeWithText("Mind",useUnmergedTree=true).performClick()
        compose.onNodeWithText("TAKE A MOMENT").assertExists()
        screenshot("health-mind.png")
    }
    @Test fun reopeningReturnsToCurrentDayAndDoesNotPresentOldSleepAsLastNight() {
        val today=LocalDate.now()
        val zone=ZoneId.systemDefault()
        val end=today.minusDays(1).atTime(4,0).atZone(zone).toInstant().toEpochMilli()
        runBlocking {sleep.importSleep(listOf(SleepRecord(SleepSource.SYNTHETIC,"old","fixture",end-3600000,end,zone.rules.getOffset(Instant.ofEpochMilli(end)).totalSeconds,3600000))) }
        screen()
        compose.waitUntil(30000) {compose.onAllNodesWithText("Awaiting sleep data").fetchSemanticsNodes().isNotEmpty()}
        compose.onNodeWithText("Awaiting sleep data").assertExists()
        compose.onNodeWithTag("vitals-dashboard").performScrollToNode(hasText("History"))
        compose.onNodeWithText("History").performClick()
        compose.onNodeWithText("Previous").performClick()
        compose.runOnIdle {visit.intValue++}
        compose.onNodeWithText(today.format(java.time.format.DateTimeFormatter.ofPattern("EEE, MMM d"))).assertExists()
        compose.onNodeWithTag("vitals-dashboard").performScrollToNode(hasText("Sleep details"))
        compose.waitUntil(30000) {compose.onAllNodesWithText("Awaiting sleep data").fetchSemanticsNodes().isNotEmpty()}
        compose.onNodeWithText("Awaiting sleep data").assertExists()
    }
    @Test fun largeTextEmptyStateAndManageRemainReachable() {
        screen(2f)
        compose.onNodeWithTag("vitals-dashboard").performScrollToNode(hasText("Heart rate details"))
        compose.waitUntil(30000) {compose.onAllNodesWithText("No readings").fetchSemanticsNodes().isNotEmpty()}
        compose.onNodeWithText("Manage").assertHasClickAction()
        compose.onNodeWithTag("vitals-dashboard").performScrollToNode(hasText("Sleep details"))
        compose.waitUntil(30000) {compose.onAllNodesWithText("Awaiting sleep data").fetchSemanticsNodes().isNotEmpty()}
        compose.onNodeWithText("Awaiting sleep data").assertExists()
        screenshot("health-large-text.png")
    }
}
