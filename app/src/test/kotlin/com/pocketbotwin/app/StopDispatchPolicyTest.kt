package com.pocketbotwin.app

import com.pocketbotwin.core.model.*
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class StopDispatchPolicyTest {
    private fun run()=RunRecord(RequestId("request"),ConversationId("conversation"),ConnectionId("profile"),"key","digest",RunState.STREAMING,RunId("remote"),submissionAttempted=true)
    @Test fun unsupportedDirectStopLeavesDurableRecordUnchanged()=runTest {
        val original=run();var stored=original
        val result=StopDispatchPolicy.request(original,ConnectionMode.DIRECT,preflight={error("No remote capability request")},dispatch={stored=RunReducer.requestStop(stored,1).copy(stopAttempted=true);Outcome.Success(stored)})
        assertTrue(result is Outcome.Unsupported);assertEquals(original,stored)
    }
    @Test fun missingHermesCapabilityNeverReachesTheStopFence()=runTest {
        val original=run();var stored=original
        val result=StopDispatchPolicy.request(original,ConnectionMode.HERMES,preflight={Outcome.Unsupported("Not advertised")},dispatch={stored=RunReducer.requestStop(stored,1).copy(stopAttempted=true);Outcome.Success(stored)})
        assertTrue(result is Outcome.Unsupported);assertEquals(original,stored)
    }
    @Test fun supportedHermesControlFencesOnlyAfterReadOnlyPreflight()=runTest {
        val original=run();var stored=original;val order=mutableListOf<String>()
        val result=StopDispatchPolicy.request(original,ConnectionMode.HERMES,preflight={order+="capability read";assertEquals(original,stored);Outcome.Success(Unit)},dispatch={order+="durable fence then POST";stored=RunReducer.requestStop(stored,1).copy(stopAttempted=true);Outcome.Success(stored)})
        assertTrue(result is Outcome.Success);assertEquals(listOf("capability read","durable fence then POST"),order)
        assertEquals(RunState.STOP_REQUESTED,stored.state);assertTrue(stored.stopAttempted)
    }
}
