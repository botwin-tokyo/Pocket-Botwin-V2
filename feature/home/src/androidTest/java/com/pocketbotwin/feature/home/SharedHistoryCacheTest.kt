package com.pocketbotwin.feature.home

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.pocketbotwin.core.model.*
import com.pocketbotwin.feature.home.data.HomeDatabase
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SharedHistoryCacheTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val filename = "shared-cache-test.db"
    private fun open() = HomeRepository(Room.databaseBuilder(context, HomeDatabase::class.java, filename).build())
    @After fun cleanup() { context.deleteDatabase(filename) }
    private val connection = ConnectionId("companion")
    private fun mapping(id: ConversationId, remote: String = "original") = SessionMapping(id, connection, NodeId("node"), "owner", remote)
    private fun message(id: ConversationId, text: String = "Server reply", suffix: String = "1") = Message(MessageId("shared-$suffix"), id, MessageRole.ASSISTANT, text, 100)
    @Test fun successorPreservesDraftSelectionAndAliasesAcrossRestart() = runBlocking {
        val r = open(); val c = r.createConversation(); val original = mapping(c.id)
        assertTrue(r.cacheShared(original, "original", "Shared", false, listOf(message(c.id)), null, false, 1, false) is WriteResult.Saved)
        r.saveDraft(Draft(c.id, "Unsent phone draft"), 0)
        val successor = mapping(c.id, "successor")
        assertTrue(r.cacheShared(successor, "original", "Continued", false, listOf(message(c.id, "New server reply")), original, false, 1, false) is WriteResult.Saved)
        r.close()
        val reopened = open()
        assertEquals("Unsent phone draft", reopened.getDraft(c.id).text)
        assertEquals(c.id, reopened.restoreOrCreate().id)
        assertEquals(c.id, reopened.sharedLocal(connection, "original"))
        assertEquals(c.id, reopened.sharedLocal(connection, "successor"))
        assertEquals(successor, reopened.getSessionMapping(c.id, connection))
        assertEquals("New server reply", reopened.messages(c.id).first().single().text)
        reopened.close()
    }
    @Test fun activeRunBlocksCacheReplacementAndRetainsOriginalRunMapping() = runBlocking {
        val r = open(); val c = r.createConversation(); val m = mapping(c.id)
        r.cacheShared(m, "original", "Shared", false, listOf(message(c.id)), null, false, 1, false)
        val run = RunRecord(RequestId("request"), c.id, connection, "key", "digest", RunState.STREAMING, RunId("receipt"), m, submissionAttempted = true)
        r.appendUserMessageAndRun(Message(MessageId("local-user"), c.id, MessageRole.USER, "Pending", requestId = run.requestId), run)
        assertTrue(r.cacheShared(mapping(c.id, "successor"), "original", "Changed", false, emptyList(), m, false, 0, false) is WriteResult.Rejected)
        assertEquals(m, r.getSessionMapping(c.id, connection)); assertEquals(run, r.getRun(run.requestId))
        assertEquals(2, r.messages(c.id).first().size); r.close()
    }
    @Test fun successorCollisionNeverOverwritesEitherDraft() = runBlocking {
        val r = open(); val a = r.createConversation(); val b = r.createConversation()
        val ma = mapping(a.id); val mb = mapping(b.id, "successor")
        r.cacheShared(ma, "original", "A", false, emptyList(), null, false, 0, false)
        r.cacheShared(mb, "successor", "B", false, emptyList(), null, false, 0, false)
        r.saveDraft(Draft(a.id, "Draft A"), 0); r.saveDraft(Draft(b.id, "Draft B"), 0)
        assertTrue(r.cacheShared(mapping(a.id, "successor"), "original", "A", false, emptyList(), ma, false, 0, false) is WriteResult.Rejected)
        assertEquals("Draft A", r.getDraft(a.id).text); assertEquals("Draft B", r.getDraft(b.id).text); r.close()
    }
    @Test fun repeatedRefreshUpsertsWhileOlderPagesAndDraftRemain() = runBlocking {
        val r = open(); val c = r.createConversation(); val m = mapping(c.id)
        r.cacheShared(m, "original", "Shared", false, listOf(message(c.id)), null, false, 1, true)
        r.cacheShared(m, "original", "Shared", false, listOf(message(c.id, "Older", "2")), m, true, 2, false)
        r.cacheShared(m, "original", "Shared", false, listOf(message(c.id, "Edited")), m, false, 1, true)
        assertEquals(2, r.messages(c.id).first().size); assertTrue(r.sharedHasOlder(c.id)); assertEquals(1, r.sharedOffset(c.id))
        assertEquals("Edited", r.messages(c.id).first().first { it.id.value == "shared-1" }.text); r.close()
    }
    @Test fun deletedCacheCanBeReopenedWithFreshLocalIdentity() = runBlocking {
        val r = open(); val c = r.createConversation(); val m = mapping(c.id)
        r.cacheShared(m, "original", "Shared", false, emptyList(), null, false, 0, false)
        r.deleteLocal(c.id); assertNull(r.sharedLocal(connection, "original"))
        val fresh = r.createConversation()
        assertTrue(r.cacheShared(mapping(fresh.id), "original", "Shared", false, emptyList(), null, false, 0, false) is WriteResult.Saved)
        assertEquals(fresh.id, r.sharedLocal(connection, "original")); r.close()
    }
    @Test fun foreignConnectionCannotReplaceCache() = runBlocking {
        val r = open(); val c = r.createConversation(); val m = mapping(c.id)
        r.cacheShared(m, "original", "Shared", false, listOf(message(c.id)), null, false, 1, false)
        assertTrue(r.cacheShared(m.copy(connectionId = ConnectionId("foreign")), "original", "Other", false, emptyList(), null, false, 0, false) is WriteResult.Rejected)
        assertEquals("Server reply", r.messages(c.id).first().single().text); r.close()
    }
    @Test fun imageFilesMoveIntoSharedBubbleAndSurviveRepeatedRefresh()=runBlocking {
        val r=open();val c=r.createConversation();val m=mapping(c.id)
        r.cacheShared(m,"original","Shared",false,emptyList(),null,false,0,false)
        val attachment=Attachment(AttachmentId("image-file"),"image.png","image/png",3,"file:///private/image",sha256="a".repeat(64))
        r.storeAttachment(attachment)
        val request=RequestId("image-request")
        val run=RunRecord(request,c.id,connection,"key","digest",RunState.COMPLETED,RunId("receipt"),m,submissionAttempted=true)
        r.appendUserMessageAndRun(Message(MessageId("local-image"),c.id,MessageRole.USER,"Picture",requestId=request,attachmentIds=listOf(attachment.id)),run)
        val shared=Message(MessageId("shared-image"),c.id,MessageRole.USER,"Picture",remoteImageIds=listOf(attachment.sha256!!))
        assertTrue(r.cacheShared(m,"original","Shared",false,listOf(shared),m,false,1,false,setOf(request)) is WriteResult.Saved)
        repeat(2){r.cacheShared(m,"original","Shared",false,listOf(shared),m,false,1,false,setOf(request))}
        val rows=r.messages(c.id).first()
        assertEquals(1,rows.size);assertEquals(listOf(attachment.id),rows.single().attachmentIds)
        r.close()
    }

}
