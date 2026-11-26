package com.pocketbotwin.runtime.chat
import com.pocketbotwin.core.model.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
class RunObservationServiceTest {
    private fun run()=RunRecord(RequestId("r"),ConversationId("c"),ConnectionId("p"),"key","digest",RunState.ACCEPTED,RunId("remote"),submissionAttempted=true)
    @Test fun `stream loss reads same identity and reaches terminal without a submit port`()=runTest {
        var current=run();var reads=0;var streams=0;val delays=mutableListOf<Long>()
        RunObservationService({current},{streams++;emptyFlow()},{},{reads++;assertEquals(RunId("remote"),current.remoteRunId);current=current.copy(state=RunState.COMPLETED,partialText="done");Outcome.Success(current)},{delays+=it}).observe()
        assertEquals(1,reads);assertEquals(1,streams);assertTrue(delays.isEmpty());assertEquals("done",current.partialText)
    }
    @Test fun `unknown acknowledgement never starts another stream or post`()=runTest {
        val current=run().copy(remoteRunId=null,state=RunState.UNKNOWN_OUTCOME);var reads=0
        RunObservationService({current},{error("no stream without identity")},{},{reads++;Outcome.Unsupported("Unknown identity")},{error("no spin")}).observe()
        assertEquals(1,reads)
    }
    @Test fun `revoked auth and forgotten runs stop observation`()=runTest {
        for(code in listOf("AUTH_REJECTED","REMOTE_NOT_FOUND","KEY_UNAVAILABLE")) {
            var reads=0;RunObservationService({run()},{emptyFlow()},{},{reads++;Outcome.Failure(AppError("hermes","read",code,"safe"))},{error("must not retry auth")}).observe()
            assertEquals(1,reads)
        }
    }
    @Test fun `late terminal event stops before reconciliation`()=runTest {
        var current=run();val event=RunEvent.Completed(EventContext(current.requestId,current.originConnectionId,runId=current.remoteRunId),"final")
        RunObservationService({current},{flowOf(event)},{current=RunReducer.apply(current,it)},{error("already terminal")},{error("already terminal")}).observe()
        assertEquals(RunState.COMPLETED,current.state)
    }
    @Test fun `acknowledgement appearing during identity recovery still attaches final stream`()=runTest {
        var current=run().copy(remoteRunId=null,state=RunState.SUBMITTING);var reads=0;var streams=0
        RunObservationService({current},{record->streams++;flowOf(RunEvent.Completed(EventContext(record.requestId,record.originConnectionId,runId=record.remoteRunId),"final"))},
            {current=RunReducer.apply(current,it)},
            {reads++;current=current.copy(remoteRunId=RunId("remote"),state=RunState.ACCEPTED);Outcome.Success(current)},
            {error("No retry delay needed")}).observe()
        assertEquals(1,reads);assertEquals(1,streams);assertEquals(RunState.COMPLETED,current.state)
    }

}
