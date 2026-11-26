package com.pocketbotwin.feature.home

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.pocketbotwin.core.model.*
import com.pocketbotwin.feature.home.data.HomeDatabase
import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class HomePersistenceTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val filename = "home-instrumentation.db"
    private fun open() = HomeRepository(Room.databaseBuilder(context, HomeDatabase::class.java, filename).build())
    @Before fun cleanBefore() { context.deleteDatabase(filename) }
    @After fun cleanAfter() { context.deleteDatabase(filename) }

    @Test fun acknowledgedDraftAndActiveConversationSurviveDatabaseRestart() = runBlocking {
        val first = open()
        val conversation = first.createConversation("Restart test")
        val saved = first.saveDraft(Draft(conversation.id, "Keep this across restart", listOf(AttachmentId("selected-file"))), 0)
        assertTrue(saved is WriteResult.Saved)
        first.close()
        val reopened = open()
        assertEquals(conversation.id, reopened.restoreOrCreate().id)
        assertEquals("Keep this across restart", reopened.getDraft(conversation.id).text)
        assertEquals(listOf(AttachmentId("selected-file")), reopened.getDraft(conversation.id).attachmentIds)
        reopened.close()
    }
    @Test fun staleDraftWriteCannotReplaceNewerText() = runBlocking {
        val repository = open(); val id = repository.createConversation().id
        repository.saveDraft(Draft(id, "Latest"), 0)
        assertTrue(repository.saveDraft(Draft(id, "Stale"), 0) is WriteResult.Conflict)
        assertEquals("Latest", repository.getDraft(id).text)
        repository.close()
    }
    @Test fun localDeleteDoesNotCallAnyRemoteServiceAndDeletesDraft() = runBlocking {
        val repository = open(); val id = repository.createConversation().id
        repository.saveDraft(Draft(id, "Local only"), 0)
        assertTrue(repository.deleteLocal(id) is WriteResult.Saved)
        assertNull(repository.getConversation(id))
        assertEquals("", repository.getDraft(id).text)
        repository.close()
    }
    @Test fun userAndRunCommitTogetherAndKeepOriginDuringRename() = runBlocking {
        val repository = open(); val conversation = repository.createConversation()
        val run = RunRecord(RequestId("request-1"), conversation.id, ConnectionId("origin"), "key", "digest", state = RunState.SUBMITTING, submissionAttempted = true)
        val message = Message(MessageId("user-1"), conversation.id, MessageRole.USER, "Hello", requestId = run.requestId)
        assertTrue(repository.appendUserMessageAndRun(message, run) is WriteResult.Saved)
        repository.renameConversation(conversation.id, "Renamed during streaming")
        assertEquals(ConnectionId("origin"), repository.getRun(run.requestId)?.originConnectionId)
        assertTrue(repository.appendUserMessageAndRun(message, run) is WriteResult.Conflict)
        assertTrue(repository.deleteLocal(conversation.id) is WriteResult.Rejected)
        repository.close()
    }
    @Test fun localDeletionIdentitySurvivesRestartAndBlocksResurrection() = runBlocking {
        val first = open()
        val original = first.createConversation("Deleted locally")
        assertEquals(original.revision to false, first.recoveryConversationState(original.id))
        assertTrue(first.deleteLocal(original.id) is WriteResult.Saved)
        first.close()
        val reopened = open()
        assertEquals(original.revision to true, reopened.recoveryConversationState(original.id))
        val rejected = reopened.saveConversation(original.copy(revision = 0), 0)
        assertTrue(rejected is WriteResult.Rejected)
        assertEquals("DELETED_IDENTITY", (rejected as WriteResult.Rejected).issues.single().code)
        assertNull(reopened.getConversation(original.id))
        reopened.close()
    }
    @Test fun convenienceDeletePreservesTombstoneAndRepeatedDeleteDoesNotEraseIt() = runBlocking {
        val repository = open()
        val original = repository.createConversation("Local deletion guard")
        repository.deleteConversationLocally(original.id)
        assertEquals(original.revision to true, repository.recoveryConversationState(original.id))
        repository.deleteLocal(original.id)
        assertEquals(original.revision to true, repository.recoveryConversationState(original.id))
        assertEquals(null to false, repository.recoveryConversationState(ConversationId("not-known")))
        repository.close()
    }

    @Test fun releasedUnknownOutcomeSurvivesRestartWithoutLosingAudit() = runBlocking {
        val first = open(); val conversation = first.createConversation()
        val unknown = RunRecord(RequestId("uncertain"), conversation.id, ConnectionId("origin"), "stable-key", "digest", state = RunState.UNKNOWN_OUTCOME, submissionAttempted = true, partialText = "Saved partial response", needsReconciliation = true)
        first.appendUserMessageAndRun(Message(MessageId("uncertain-user"), conversation.id, MessageRole.USER, "Original question", requestId = unknown.requestId), unknown)
        assertNotNull(first.activeRun())
        assertTrue(first.saveRun(unknown.copy(activeSlotReleased = true)) is WriteResult.Saved)
        first.close()
        val reopened = open()
        assertNull(reopened.activeRun())
        val restored = reopened.getRun(unknown.requestId)!!
        assertEquals(RunState.UNKNOWN_OUTCOME, restored.state)
        assertTrue(restored.activeSlotReleased)
        assertEquals("Saved partial response", restored.partialText)
        assertEquals("stable-key", restored.idempotencyKey)
        reopened.close()
    }

    @Test fun selectionReceiptAndDraftAreAtomicAndRetryAfterRestartDoesNotDuplicate() = runBlocking {
        val first = open(); val conversation = first.createConversation()
        val attachment = Attachment(AttachmentId("selected-image"), "Reviewed image", "image/jpeg", 12, "private-file-ref")
        val initial = first.applyDraftInsertion("selection-1", Draft(conversation.id, "Reviewed context", listOf(attachment.id)), 0, listOf(attachment))
        assertTrue(initial is WriteResult.Saved && initial.value.appliedNow)
        first.close()
        val reopened = open()
        val duplicate = reopened.applyDraftInsertion("selection-1", Draft(conversation.id, "Reviewed context\n\nReviewed context", listOf(attachment.id)), 1, listOf(attachment))
        assertTrue(duplicate is WriteResult.Saved && !duplicate.value.appliedNow)
        assertEquals("Reviewed context", reopened.getDraft(conversation.id).text)
        assertNotNull(reopened.getAttachment(attachment.id))
        reopened.close()
    }
    @Test fun rejectedSelectionWriteDoesNotRecordReceiptOrLoseEditorDraft() = runBlocking {
        val repository = open(); val conversation = repository.createConversation()
        repository.saveDraft(Draft(conversation.id, "Existing editor"), 0)
        val failed = repository.applyDraftInsertion("selection-retry", Draft(conversation.id, "Existing editor\n\nContext"), 0, emptyList())
        assertTrue(failed is WriteResult.Conflict)
        assertEquals("Existing editor", repository.getDraft(conversation.id).text)
        val retried = repository.applyDraftInsertion("selection-retry", Draft(conversation.id, "Existing editor\n\nContext"), 1, emptyList())
        assertTrue(retried is WriteResult.Saved && retried.value.appliedNow)
        repository.close()
    }

}
