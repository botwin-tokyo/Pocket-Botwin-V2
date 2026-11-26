package com.pocketbotwin.core.model

import org.junit.Assert.*
import org.junit.Test

class BackendContractConformanceTest {
    @Test fun `remote session identity is a tuple and rejects blank authority`() {
        val a = RemoteSessionIdentity(NodeId("n"), "a:b", "c")
        val b = RemoteSessionIdentity(NodeId("n"), "a", "b:c")
        assertNotEquals(a, b)
        assertEquals(2, setOf(a, b).size)
        assertTrue(runCatching { SessionMapping(ConversationId("c"), ConnectionId("p"), NodeId("n"), "", "s") }.isFailure)
        assertTrue(runCatching { SessionMapping(ConversationId("c"), ConnectionId("p"), NodeId("n"), "p", "x".repeat(201)) }.isFailure)
    }
    private val principal = RemotePrincipal(NodeId("n"), "p", "s")
    private val destination = EndpointIdentity("https://example.test")
    private val proposal = ToolProposal(actionId=ActionId("a"), requestId=RequestId("r"), connectionId=ConnectionId("c"), principal=principal,
        operation=PhoneOperation.READ_SELECTED_RECORDS, scope=ActionScope(listOf(RecordRef(RecordKind.NOTE, RecordId("n"))),setOf("title"),100),
        purpose="Read the selected title", destination=destination, expiresAtEpochMillis=200, immutableDigest="bound-digest")
    private fun valid(p: ToolProposal) = ApprovalValidator.validateProposal(p,principal,ConnectionId("c"),destination,100)
    @Test fun `unknown malformed or widened executable scope fails closed`() {
        assertTrue(valid(proposal))
        assertFalse(valid(proposal.copy(schemaVersion=2)))
        assertFalse(valid(proposal.copy(purpose="x".repeat(2001))))
        assertFalse(valid(proposal.copy(scope=proposal.scope.copy(fields=setOf("a\nb")))))
        assertFalse(valid(proposal.copy(scope=proposal.scope.copy(records=listOf(RecordRef(RecordKind.UNKNOWN,RecordId("n")))))))
        assertFalse(valid(proposal.copy(destination=EndpointIdentity("https://other.test"))))
        assertFalse(valid(proposal.copy(principal=principal.copy(remoteSessionId="other"))))
        assertFalse(valid(proposal.copy(expiresAtEpochMillis=100)))
        assertFalse(valid(proposal.copy(scope=proposal.scope.copy(maxBytes=ContractLimits.MAX_ATTACHMENT_BYTES+1))))
    }
    @Test fun `negative or future decision timestamps cannot authorize execution`() {
        val approval=ApprovalRequest(ActionId("a"),RequestId("r"),ConnectionId("c"),"read","purpose","local","note",200,"d")
        assertFalse(ApprovalValidator.canResolve(approval,ApprovalDecision(ActionId("a"),ApprovalChoice.APPROVE_ONCE,"d",-1),100))
        assertFalse(ApprovalValidator.canResolve(approval,ApprovalDecision(ActionId("a"),ApprovalChoice.APPROVE_ONCE,"d",101),100))
        assertTrue(ApprovalValidator.canResolve(approval,ApprovalDecision(ActionId("a"),ApprovalChoice.DENY,"d",100),100))
    }
}
