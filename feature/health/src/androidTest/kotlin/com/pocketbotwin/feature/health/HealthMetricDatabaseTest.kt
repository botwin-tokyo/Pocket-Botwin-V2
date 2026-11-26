package com.pocketbotwin.feature.health

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.pocketbotwin.core.model.*
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.first
import org.junit.*
import org.junit.Assert.*

class HealthMetricDatabaseTest {
    private lateinit var db:HealthDatabase
    @Before fun setup(){db=Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(),HealthDatabase::class.java).build()}
    @After fun close(){db.close()}
    private fun observation(id:String="metric")=HealthMetricObservation(id,"steps",42.0,"count",1000,2000,0,"fixture",null,
        "record_count",true,"Synthetic fixture","fixture-v1","a".repeat(64))
    private fun receipt()=MetricReceipt("receipt",7,"fixture-v1","decoded","",3000)
    @Test fun replayUpdatesStableIdentityAndDeletionBlocksNewDecoder()=runBlocking {
        val repo=RoomHealthMetricRepository(db)
        repeat(2){repo.saveMetrics(receipt(),listOf(observation()))}
        assertEquals(1L,repo.observeMetrics(1,3000).first().total)
        repo.saveMetrics(receipt().copy(decoderVersion="v2"),listOf(observation().copy(value=43.0,decoderVersion="v2")))
        assertEquals(43.0,repo.observeMetrics(1,3000).first().observations.single().value,0.0)
        assertEquals(1,repo.deleteMetrics(1,3000))
        repo.saveMetrics(receipt(),listOf(observation(),observation("new-decoder-identity")))
        assertEquals(0L,repo.observeMetrics(1,3000).first().total)
        assertEquals(1,repo.observeMetricReceipts().first().size)
    }
    @Test fun exportKeepsUnqualifiedAndPaginationCountIsComplete()=runBlocking {
        val repo=RoomHealthMetricRepository(db)
        repo.saveMetrics(receipt(),listOf(observation(),observation("unqualified").copy(qualified=false,qualification="Unit unresolved",unit=null)))
        val view=repo.observeMetrics(1,3000,1).first()
        assertEquals(2L,view.total);assertEquals(1,view.observations.size)
        val output=StringBuilder();repo.exportMetrics(1,3000){output.append(it)}
        assertEquals(2,output.lines().count {it.isNotBlank()})
        assertTrue(output.contains("Unit unresolved"))
    }
    @Test fun failedValidationDoesNotWriteReceipt()=runBlocking {
        val repo=RoomHealthMetricRepository(db)
        try {repo.saveMetrics(receipt(),listOf(observation().copy(value=Double.NaN)));fail()}catch(_:IllegalArgumentException){}
        assertTrue(repo.observeMetricReceipts().first().isEmpty())
    }
    @Test fun kindQuerySeparatesMetricsAndRespondsToDeletion()=runBlocking {
        val repo=RoomHealthMetricRepository(db)
        repo.saveMetrics(receipt(),listOf(observation(),observation("temp").copy(kind="skin_temperature_processed",value=32.0,unit="C")))
        val view=repo.observeMetricKind("skin_temperature_processed",1,62L*86400000).first()
        assertEquals(1L,view.total)
        assertEquals("temp",view.observations.single().identity)
        repo.deleteMetrics(1,3000)
        assertEquals(0L,repo.observeMetricKind("skin_temperature_processed",1,62L*86400000).first().total)
    }
}
