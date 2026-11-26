package com.pocketbotwin.feature.lists

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.pocketbotwin.core.model.*
import com.pocketbotwin.feature.lists.data.*
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ReplicaTransactionTest {
    private val json=Json { encodeDefaults=true }
    private val destination=ConnectionId("fixture-sync")
    private val id=RecordId("fixture-record")
    private fun mutation(operation:String,base:Long,payload:JsonObject?,device:String="fixture-remote",sequence:Long=1,tombstone:Tombstone?=null)=Mutation(destinationId=destination,collection=SyncCollection.LISTS,record=RecordRef(RecordKind.TASK_LIST,id),operationId=ActionId(operation),baseRevision=base,deviceId=DeviceId(device),localSequence=sequence,payload=payload,tombstone=tombstone)
    private fun payload(title:String)=json.encodeToJsonElement(TaskList(id,title)).jsonObject
    private fun database()=Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(),ListsDatabase::class.java).addCallback(ListsJournalSchema.callback).build()

    @Test fun remoteApplyReceiptReplayAndConflictCommitWithoutJournalEcho()=runBlocking {
        val db=database()
        try {
            val repo=RoomListsRepository(db);val replica=repo.replication
            val first=mutation("remote-create",0,payload("Remote"))
            assertEquals("APPLIED",replica.applyRemote(first).disposition)
            assertEquals("ALREADY_APPLIED",replica.applyRemote(first).disposition)
            assertTrue(replica.journal(-1,100).isEmpty());assertTrue(replica.conflicts().isEmpty())
            assertTrue(repo.saveList(TaskList(id,"Local edit"),1) is WriteResult.Saved)
            val conflict=replica.applyRemote(mutation("remote-change",1,payload("Remote changed")))
            assertEquals("CONFLICT_PRESERVED",conflict.disposition)
            assertEquals(1,replica.conflicts().size)
            assertEquals("Local edit",repo.getList(id)!!.title)
            assertEquals(1,replica.journal(-1,100).size)
            try { replica.applyRemote(first.copy(payload=payload("Reused operation")));fail() } catch (_:IllegalArgumentException) { }
            assertEquals("Local edit",repo.getList(id)!!.title)
        } finally { db.close() }
    }
    @Test fun olderAcknowledgementCannotMarkNewerLocalEditClean()=runBlocking {
        val db=database()
        try {
            val repo=RoomListsRepository(db);val replica=repo.replication
            repo.saveList(TaskList(id,"First"),0)
            val original=replica.journal(-1,100).single()
            repo.saveList(TaskList(id,"Local edit"),1)
            val sent=mutation(original.operationId.value,original.revision-1,original.payload,"fixture-local",original.sequence)
            replica.acknowledgeLocal(sent,1)
            assertEquals("CONFLICT_PRESERVED",replica.applyRemote(mutation("remote-after-old-ack",1,payload("Remote"))).disposition)
            assertEquals("Local edit",repo.getList(id)!!.title)
        } finally { db.close() }
    }
    @Test fun selectedPaginationAndTombstonesRemainScoped()=runBlocking {
        val db=database()
        try {
            val repo=RoomListsRepository(db);val replica=repo.replication
            replica.applyRemote(mutation("remote-create",0,payload("Remote")))
            val ref=RecordRef(RecordKind.TASK_LIST,id);val op=ActionId("remote-delete")
            val deleted=mutation(op.value,1,null,tombstone=Tombstone(ref,2,op,100))
            assertEquals("APPLIED",replica.applyRemote(deleted).disposition)
            assertNull(repo.getList(id));assertTrue(replica.journal(-1,100).isEmpty())
            assertEquals("CONFLICT_PRESERVED",replica.applyRemote(mutation("resurrect",2,payload("No"))).disposition)
            assertTrue(replica.journalSelected(0,1,setOf("unselected")).isEmpty())
        } finally { db.close() }
    }
    @Test fun childWritesTrackParentLineageAndReordersStayConflicts()=runBlocking {
        val db=database()
        try {
            val repo=RoomListsRepository(db);val replica=repo.replication
            replica.applyRemote(mutation("parent-create",0,payload("Parent")))
            val item=ListItem(RecordId("child"),id,"Child",position=0)
            val child=mutation("child-create",0,json.encodeToJsonElement(item).jsonObject).copy(record=RecordRef(RecordKind.LIST_ITEM,item.id))
            assertEquals("APPLIED",replica.applyRemote(child).disposition)
            assertEquals(2L,repo.getList(id)!!.revision)
            assertEquals("APPLIED",replica.applyRemote(mutation("parent-rename",1,payload("Renamed"))).disposition)
            assertEquals(3L,repo.getList(id)!!.revision)
            val reordered=child.copy(operationId=ActionId("unsupported-reorder"),baseRevision=1,payload=json.encodeToJsonElement(item.copy(position=1)).jsonObject)
            assertEquals("CONFLICT_PRESERVED",replica.applyRemote(reordered).disposition)
            assertEquals(0L,repo.observeItems(id).first().single().position)
            assertTrue(replica.journal(-1,100).isEmpty())
            repo.saveList(TaskList(id,"Local parent"),3)
            val second=ListItem(RecordId("second"),id,"Second",position=1)
            val incoming=mutation("second-create",0,json.encodeToJsonElement(second).jsonObject).copy(record=RecordRef(RecordKind.LIST_ITEM,second.id))
            assertEquals("CONFLICT_PRESERVED",replica.applyRemote(incoming).disposition)
            assertEquals(1,repo.observeItems(id).first().size)
        } finally { db.close() }
    }

}
