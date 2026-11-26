package com.pocketbotwin.feature.calendar

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.pocketbotwin.core.model.*
import com.pocketbotwin.feature.calendar.data.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ReplicaTransactionTest {
    private val json=Json { encodeDefaults=true }
    private val destination=ConnectionId("fixture-sync")
    private val id=RecordId("fixture-record")
    private fun mutation(operation:String,base:Long,payload:JsonObject?,device:String="fixture-remote",sequence:Long=1,tombstone:Tombstone?=null)=Mutation(destinationId=destination,collection=SyncCollection.CALENDAR,record=RecordRef(RecordKind.CALENDAR_EVENT,id),operationId=ActionId(operation),baseRevision=base,deviceId=DeviceId(device),localSequence=sequence,payload=payload,tombstone=tombstone)
    private fun payload(title:String)=json.encodeToJsonElement(CalendarEvent(id,title,EventSchedule.AllDay("2026-09-30","2026-10-01"))).jsonObject
    private fun database()=Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(),CalendarDatabase::class.java).addCallback(CalendarJournalSchema.callback).build()

    @Test fun remoteApplyReceiptReplayAndConflictCommitWithoutJournalEcho()=runBlocking {
        val db=database()
        try {
            val repo=RoomCalendarRepository(db);val replica=repo.replication
            val first=mutation("remote-create",0,payload("Remote"))
            assertEquals("APPLIED",replica.applyRemote(first).disposition)
            assertEquals("ALREADY_APPLIED",replica.applyRemote(first).disposition)
            assertTrue(replica.journal(-1,100).isEmpty());assertTrue(replica.conflicts().isEmpty())
            assertTrue(repo.save(CalendarEvent(id,"Local edit",EventSchedule.AllDay("2026-09-30","2026-10-01")),1) is WriteResult.Saved)
            val conflict=replica.applyRemote(mutation("remote-change",1,payload("Remote changed")))
            assertEquals("CONFLICT_PRESERVED",conflict.disposition)
            assertEquals(1,replica.conflicts().size)
            assertEquals("Local edit",repo.get(id)!!.title)
            assertEquals(1,replica.journal(-1,100).size)
            try { replica.applyRemote(first.copy(payload=payload("Reused operation")));fail() } catch (_:IllegalArgumentException) { }
            assertEquals("Local edit",repo.get(id)!!.title)
        } finally { db.close() }
    }
    @Test fun olderAcknowledgementCannotMarkNewerLocalEditClean()=runBlocking {
        val db=database()
        try {
            val repo=RoomCalendarRepository(db);val replica=repo.replication
            repo.save(CalendarEvent(id,"First",EventSchedule.AllDay("2026-09-30","2026-10-01")),0)
            val original=replica.journal(-1,100).single()
            repo.save(CalendarEvent(id,"Local edit",EventSchedule.AllDay("2026-09-30","2026-10-01")),1)
            val sent=mutation(original.operationId.value,original.revision-1,original.payload,"fixture-local",original.sequence)
            replica.acknowledgeLocal(sent,1)
            assertEquals("CONFLICT_PRESERVED",replica.applyRemote(mutation("remote-after-old-ack",1,payload("Remote"))).disposition)
            assertEquals("Local edit",repo.get(id)!!.title)
        } finally { db.close() }
    }
    @Test fun selectedPaginationAndTombstonesRemainScoped()=runBlocking {
        val db=database()
        try {
            val repo=RoomCalendarRepository(db);val replica=repo.replication
            replica.applyRemote(mutation("remote-create",0,payload("Remote")))
            val ref=RecordRef(RecordKind.CALENDAR_EVENT,id);val op=ActionId("remote-delete")
            val deleted=mutation(op.value,1,null,tombstone=Tombstone(ref,2,op,100))
            assertEquals("APPLIED",replica.applyRemote(deleted).disposition)
            assertNull(repo.get(id));assertTrue(replica.journal(-1,100).isEmpty())
            assertEquals("CONFLICT_PRESERVED",replica.applyRemote(mutation("resurrect",2,payload("No"))).disposition)
            assertTrue(replica.journalSelected(0,1,setOf("unselected")).isEmpty())
        } finally { db.close() }
    }
}
