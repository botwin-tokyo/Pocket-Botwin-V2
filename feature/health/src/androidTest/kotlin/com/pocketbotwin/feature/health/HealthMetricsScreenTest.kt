package com.pocketbotwin.feature.health

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.pocketbotwin.core.model.*
import kotlinx.coroutines.runBlocking
import org.junit.*

class HealthMetricsScreenTest {
    @get:Rule val compose=createComposeRule()
    @Test fun onlyQualifiedValuesChartAndChangingDateClearsThem() {
        val db=Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(),HealthDatabase::class.java).build()
        try {
            val repository=RoomHealthMetricRepository(db)
            val now=System.currentTimeMillis()
            fun value(id:String,kind:String,qualified:Boolean)=HealthMetricObservation(id,kind,42.0,"ms",now-60000,now,0,
                "SYNTHETIC TEST FIXTURE",null,"reported",qualified,"Synthetic UI fixture","fixture-v1","a".repeat(64))
            runBlocking {repository.saveMetrics(MetricReceipt("fixture",150,"fixture","partial","Synthetic fixture",now),
                listOf(value("a","sdnn",true),value("b","raw_temperature",false)))}
            compose.setContent {MaterialTheme {HealthMetricsScreen(repository,{_,_->})}}
            compose.waitUntil(5000) {compose.onAllNodesWithText("SDNN").fetchSemanticsNodes().isNotEmpty()}
            compose.onNodeWithText("RAW TEMPERATURE").assertDoesNotExist()
            compose.onNodeWithText("2 of 2 values loaded. 1 await validation.").assertExists()
            compose.onNodeWithText("Previous day").performClick()
            compose.waitUntil(5000) {compose.onAllNodesWithText("0 of 0 values loaded. 0 await validation.").fetchSemanticsNodes().isNotEmpty()}
            compose.onNodeWithText("SDNN").assertDoesNotExist()
        } finally {db.close()}
    }
}
