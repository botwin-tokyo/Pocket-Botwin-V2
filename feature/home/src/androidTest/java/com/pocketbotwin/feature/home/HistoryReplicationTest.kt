package com.pocketbotwin.feature.home
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.pocketbotwin.core.model.*
import com.pocketbotwin.feature.home.data.*
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
@RunWith(AndroidJUnit4::class)
class HistoryReplicationTest {
    @Test fun inboundHistoryIsReadonlyAtomicAndCannotEchoOrExecute()=runBlocking {
        val db=Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(),HomeDatabase::class.java).addCallback(HomeJournalSchema.callback).build()
        val repo=HomeRepository(db)
        try {
            val c=Conversation(ConversationId("remote-history"),"Imported",revision=1)
            val payload=HistoryArchiveCodec.snapshot(c,listOf(Message(MessageId("m"),c.id,MessageRole.ASSISTANT,"Archived result")))
            val mutation=Mutation(destinationId=ConnectionId("sync"),collection=SyncCollection.HISTORY,record=RecordRef(RecordKind.CONVERSATION,RecordId(c.id.value)),operationId=ActionId("op"),baseRevision=0,deviceId=DeviceId("other"),localSequence=1,payload=payload)
            assertEquals("APPLIED",repo.replication.applyRemote(mutation).disposition)
            assertEquals("ALREADY_APPLIED",repo.replication.applyRemote(mutation).disposition)
            assertTrue(repo.getConversation(c.id)!!.readOnly);assertNull(repo.activeRun())
            val archive=repo.getConversation(c.id)!!
            assertTrue(repo.saveConversation(archive.copy(readOnly=false),archive.revision) is WriteResult.Rejected)
            assertEquals(1,repo.messages(c.id).first().size);assertTrue(repo.replication.journal(-1,100).isEmpty())
        }finally{db.close()}
    }
    @Test fun remoteArchiveCannotOverwriteEditableConversation()=runBlocking {
        val db=Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(),HomeDatabase::class.java).addCallback(HomeJournalSchema.callback).build();val repo=HomeRepository(db)
        try {
            val c=repo.createConversation("Local authority")
            val mutation=Mutation(destinationId=ConnectionId("sync"),collection=SyncCollection.HISTORY,record=RecordRef(RecordKind.CONVERSATION,RecordId(c.id.value)),operationId=ActionId("op"),baseRevision=0,deviceId=DeviceId("other"),localSequence=1,payload=HistoryArchiveCodec.snapshot(c.copy(title="Remote"),emptyList()))
            assertEquals("CONFLICT_PRESERVED",repo.replication.applyRemote(mutation).disposition)
            assertEquals("Local authority",repo.getConversation(c.id)!!.title)
            assertEquals(1,repo.replication.conflicts().size)
        }finally{db.close()}
    }
}
