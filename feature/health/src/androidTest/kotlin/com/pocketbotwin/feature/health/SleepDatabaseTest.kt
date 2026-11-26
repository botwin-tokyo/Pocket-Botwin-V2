package com.pocketbotwin.feature.health

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.pocketbotwin.core.model.*
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.first
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SleepDatabaseTest {
    private lateinit var db:HealthDatabase
    @Before fun setup(){db=Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(),HealthDatabase::class.java).build()}
    @After fun close(){db.close()}
    private fun sample()=SleepRecord(SleepSource.SYNTHETIC,"fixture","synthetic",1000,9000,0,rawHex="0102")
    @Test fun serverSnapshotUsesOneLatestRevisionAndKeepsRawEvidence()=runBlocking {
        val repo=RoomSleepRepository(db)
        repo.importSleep(listOf(sample(),sample().copy(end=10000)))
        val first=mutableListOf<com.pocketbotwin.core.contracts.HealthExportRecord>()
        HealthServerExport(db).snapshot {first+=it}
        val second=mutableListOf<com.pocketbotwin.core.contracts.HealthExportRecord>()
        HealthServerExport(db).snapshot {second+=it}
        assertEquals(first,second)
        val sleep=first.single {it.source=="sleep"}
        assertTrue(sleep.payload.contains("0102"))
        repo.deleteSleep(SleepArchive.id(sample()))
        val deleted=mutableListOf<com.pocketbotwin.core.contracts.HealthExportRecord>()
        HealthServerExport(db).snapshot {deleted+=it}
        assertTrue(deleted.single {it.source=="sleep"}.deleted)
    }
    @Test fun boundedRangeIncludesAllRevisionsWithoutRawPayloads()=runBlocking {
        val repo=RoomSleepRepository(db)
        repo.importSleep(listOf(sample(),sample().copy(end=10000),sample().copy(sourceId="outside",end=11000)))
        val rows=repo.observeSleepRange(9000,11000).first()
        assertEquals(2,rows.size)
        assertTrue(rows.all {it.record.rawHex==null})
        assertEquals(1,sleepSessions(rows).size)
        try {repo.observeSleepRange(1,33L*86400000);fail("unbounded range")}catch(_:IllegalArgumentException){}
    }
    @Test fun revisionsAndDeletionReceiptsSurviveReimport()=runBlocking {
        val repo=RoomSleepRepository(db);val r=sample()
        assertEquals(1,repo.importSleep(listOf(r)).added)
        assertEquals(1,repo.importSleep(listOf(r)).duplicate)
        assertEquals(1,repo.importSleep(listOf(r.copy(end=10000))).added)
        repo.deleteSleep(SleepArchive.id(r))
        assertTrue(repo.observeSleep().first().isEmpty())
        assertEquals(1,repo.importSleep(listOf(r.copy(end=11000))).deleted)
    }
    @Test fun rawQuotaRollsBackChunkAndExportPreservesProvenance()=runBlocking {
        val limited=RoomSleepRepository(db,1)
        try {limited.importSleep(listOf(sample()));fail("quota ignored")}catch(_:IllegalArgumentException){}
        assertTrue(limited.observeSleep().first().isEmpty())
        val repo=RoomSleepRepository(db);repo.importSleep(listOf(sample()))
        val output=StringBuilder();repo.exportSleep(1,20000,false){output.append(it)}
        assertEquals(sample(),SleepArchive.parse(output.toString().toByteArray()).single())
        assertEquals("IMPORTED_ARCHIVE",repo.observeSleep().first().single().acquisition)
    }
}
