package com.pocketbotwin.core.model

import kotlinx.serialization.Serializable

@Serializable data class RemotePrincipal(val nodeId: NodeId, val remoteProfile: String, val remoteSessionId: String)
@Serializable enum class PhoneOperation { CAPTURE_IMAGE, RECORD_AUDIO, ONE_TIME_LOCATION, READ_SELECTED_RECORDS, CREATE_RECORD, UPDATE_RECORD, DELETE_RECORD, READ_APPROVED_NOTIFICATION_CONTEXT }
@Serializable data class ActionScope(val records: List<RecordRef> = emptyList(), val fields: Set<String> = emptySet(), val maxBytes: Long = 0)
@Serializable data class ToolProposal(
    val schemaVersion: Int = CONTRACT_VERSION,
    val actionId: ActionId,
    val requestId: RequestId,
    val connectionId: ConnectionId,
    val principal: RemotePrincipal,
    val operation: PhoneOperation,
    val scope: ActionScope,
    val purpose: String,
    val destination: EndpointIdentity,
    val expiresAtEpochMillis: Long,
    val immutableDigest: String,
    val expectedRevision: Long? = null,
)
@Serializable data class ApprovalRequest(
    val actionId: ActionId,
    val requestId: RequestId,
    val connectionId: ConnectionId,
    val operation: String,
    val purpose: String,
    val destination: String,
    val affectedResource: String,
    val expiresAtEpochMillis: Long,
    val immutableDigest: String,
    val fields: List<String> = emptyList(),
    val schemaVersion: Int = CONTRACT_VERSION,
    val previewText: String? = null,
)
@Serializable enum class ApprovalChoice { APPROVE_ONCE, DENY }
@Serializable data class ApprovalDecision(val actionId: ActionId, val choice: ApprovalChoice, val immutableDigest: String, val decidedAtEpochMillis: Long)
@Serializable enum class ActionStatus { COMPLETED, DENIED, EXPIRED, FAILED, UNKNOWN_OUTCOME, CANCELLED }
@Serializable data class ActionReceipt(
    val actionId: ActionId,
    val status: ActionStatus,
    val recordedAtEpochMillis: Long,
    val immutableDigest: String,
    val outputRefs: List<RecordRef> = emptyList(),
    val error: AppError? = null,
)
object ApprovalValidator {
    fun canResolve(request: ApprovalRequest, decision: ApprovalDecision, nowEpochMillis: Long): Boolean =
        request.schemaVersion == CONTRACT_VERSION && (request.previewText?.length ?: 0) <= 32_000 && request.actionId == decision.actionId &&
            request.immutableDigest.isNotBlank() && request.immutableDigest == decision.immutableDigest &&
            nowEpochMillis < request.expiresAtEpochMillis && decision.decidedAtEpochMillis >= 0 && decision.decidedAtEpochMillis <= nowEpochMillis &&
            decision.decidedAtEpochMillis < request.expiresAtEpochMillis
    fun validateProposal(proposal: ToolProposal, expectedPrincipal: RemotePrincipal, expectedConnection: ConnectionId, expectedDestination: EndpointIdentity, nowEpochMillis: Long): Boolean =
        proposal.schemaVersion == CONTRACT_VERSION && proposal.principal == expectedPrincipal &&
            proposal.connectionId == expectedConnection && proposal.destination == expectedDestination &&
            proposal.expiresAtEpochMillis > nowEpochMillis && proposal.immutableDigest.isNotBlank() &&
            proposal.purpose.isNotBlank() && proposal.purpose.length <= 2000 &&
            proposal.principal.remoteProfile.isNotBlank() && proposal.principal.remoteProfile.length <= 200 &&
            proposal.principal.remoteSessionId.isNotBlank() && proposal.principal.remoteSessionId.length <= 200 &&
            proposal.scope.fields.all { it.isNotBlank() && it.length <= 100 && it.none(Char::isISOControl) } &&
            proposal.scope.records.none { it.kind == RecordKind.UNKNOWN } && proposal.scope.maxBytes in 0..ContractLimits.MAX_ATTACHMENT_BYTES &&
            proposal.scope.records.size <= 100 && proposal.scope.fields.size <= 100
}
