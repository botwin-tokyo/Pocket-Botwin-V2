package com.pocketbotwin.feature.health

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.pocketbotwin.core.model.*
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Test

class SleepClockGuardTest {
    @Test fun futureDeviceNightDoesNotReplaceValidHistoryAndOriginalIsRetained()=runBlocking {
        val db=Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(),HealthDatabase::class.java).build()
        try {
            val repo=RoomSleepRepository(db);val now=System.currentTimeMillis()
            val valid=SleepRecord(SleepSource.DIRECT_RING,"valid","ring",now-7200000,now-3600000,0)
            val future=SleepRecord(SleepSource.DIRECT_RING,"future","ring",4294969576000,4294979716000,13365)
            repo.saveDirect(listOf(valid,future));repo.saveAnalysis(listOf(future.copy(stageAlgorithm="test-model")))
            assertEquals(listOf("valid"),repo.observeSleep(1).first().map{it.record.sourceId})
            assertTrue(repo.observeSleepRange(future.start-1,future.end+1).first().isEmpty())
            assertEquals(3,db.sleepDao().page(1,Long.MAX_VALUE,100,0).size)
        } finally {db.close()}
    }
}
