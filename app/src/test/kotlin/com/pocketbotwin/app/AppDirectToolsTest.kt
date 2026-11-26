package com.pocketbotwin.app
import com.pocketbotwin.core.contracts.*
import com.pocketbotwin.core.model.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files
class AppDirectToolsTest {
    private val profile=ConnectionProfile(ConnectionId("direct"),"Test",ConnectionMode.DIRECT,EndpointIdentity("https://example.test","/v1"),ModelConfig("openai-chat-completions-v1","model"))
    private val turn=SubmitTurn(RequestId("request"),ConversationId("conversation"),profile.id,"Use the prepared note")
    private val clock=object:Clock {override fun nowEpochMillis()=1000L}
    @Test fun `staging alone cannot execute and exact approval creates one note`()=runBlocking {
        val dir=Files.createTempDirectory("direct-staged").toFile();val notes=Notes();val tools=AppDirectTools(dir,notes,{true},clock)
        try {
            assertTrue(tools.stage(profile,turn.conversationId,"Reviewed title","Exact body") is Outcome.Success);assertEquals(0,notes.writes)
            val binding=tools.binding(profile);val selected=binding.selectionSource.selections(turn).single()
            val preview=(binding.broker.propose(selected.proposal) as Outcome.Success).value
            assertTrue(preview.previewText!!.contains("Exact body"));assertEquals(0,notes.writes)
            val decision=ApprovalDecision(preview.actionId,ApprovalChoice.APPROVE_ONCE,preview.immutableDigest,1000)
            assertTrue(binding.broker.resolve(selected.proposal,decision) is Outcome.Success)
            binding.broker.resolve(selected.proposal,decision)
            assertEquals(1,notes.writes);assertEquals("Exact body",notes.value!!.body)
        }finally{dir.deleteRecursively()}
    }
    @Test fun `restart pins a staged selection to one original turn and endpoint`()=runBlocking {
        val dir=Files.createTempDirectory("direct-pinned").toFile();val notes=Notes()
        try {
            val original=AppDirectTools(dir,notes,{true},clock);original.stage(profile,turn.conversationId,"T","B")
            val selected=original.binding(profile).selectionSource.selections(turn).single()
            val reopened=AppDirectTools(dir,notes,{true},clock)
            assertEquals(selected,reopened.binding(profile).selectionSource.selections(turn).single())
            assertTrue(reopened.binding(profile).selectionSource.selections(turn.copy(requestId=RequestId("other"))).isEmpty())
            assertTrue(reopened.binding(profile.copy(endpointIdentity=EndpointIdentity("https://other.test"))).selectionSource.selections(turn).isEmpty())
        }finally{dir.deleteRecursively()}
    }
    @Test fun `background or deny cannot mutate the note`()=runBlocking {
        val dir=Files.createTempDirectory("direct-denied").toFile();val notes=Notes()
        try {
            val tools=AppDirectTools(dir,notes,{false},clock);tools.stage(profile,turn.conversationId,"T","B")
            val binding=tools.binding(profile);val p=binding.selectionSource.selections(turn).single().proposal
            val review=(binding.broker.propose(p) as Outcome.Success).value
            assertTrue(binding.broker.resolve(p,ApprovalDecision(review.actionId,ApprovalChoice.APPROVE_ONCE,review.immutableDigest,1000)) is Outcome.Failure)
            val denied=binding.broker.resolve(p,ApprovalDecision(review.actionId,ApprovalChoice.DENY,review.immutableDigest,1000)) as Outcome.Success
            assertEquals(ActionStatus.DENIED,denied.value.status);assertEquals(0,notes.writes)
        }finally{dir.deleteRecursively()}
    }
    private class Notes:NoteRepository {
        var value:Note?=null;var writes=0
        override fun observeNotes():Flow<List<Note>> = flowOf(listOfNotNull(value))
        override suspend fun get(id:RecordId)=value?.takeIf {it.id==id}
        override suspend fun save(note:Note,expectedRevision:Long):WriteResult<Note> {writes++;value=note.copy(revision=1);return WriteResult.Saved(value!!)}
        override suspend fun delete(id:RecordId,expectedRevision:Long):WriteResult<Unit> = error("not installed")
    }
}
