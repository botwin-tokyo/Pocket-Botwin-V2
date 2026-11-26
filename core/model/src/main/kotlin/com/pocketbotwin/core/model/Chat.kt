package com.pocketbotwin.core.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable enum class RunState {
    DRAFT, SUBMITTING, ACCEPTED, STREAMING, AWAITING_APPROVAL, RECONNECTING, COMPLETED,
    STOP_REQUESTED, STOPPED, INTERRUPTED, FAILED, UNKNOWN_OUTCOME;
    val isTerminal: Boolean get() = this in setOf(COMPLETED, STOPPED, INTERRUPTED, FAILED)
    val isActive: Boolean get() = this != DRAFT && !isTerminal
}
@Serializable data class RunRecord(
    val requestId: RequestId,
    val conversationId: ConversationId,
    val originConnectionId: ConnectionId,
    val idempotencyKey: String,
    val payloadDigest: String,
    val state: RunState = RunState.DRAFT,
    val remoteRunId: RunId? = null,
    val sessionMapping: SessionMapping? = null,
    val partialText: String = "",
    val lastSequence: Long? = null,
    val seenEventIds: List<String> = emptyList(),
    val approval: ApprovalRequest? = null,
    val cards: List<CardEnvelope> = emptyList(),
    val error: AppError? = null,
    val createdAtEpochMillis: Long = 0,
    val updatedAtEpochMillis: Long = 0,
    val submissionAttempted: Boolean = false,
    val needsReconciliation: Boolean = false,
    val approvalDecisionAttempts: List<ActionId> = emptyList(),
    val stopAttempted: Boolean = false,
    /** Explicit local recovery only: this never asserts remote cancellation or completion. */
    val activeSlotReleased: Boolean = false,
    /** Display-only status from the backend; never a phone action. */
    val activity: String? = null,
    val activityAtEpochMillis: Long? = null,
) {
    val holdsActiveSlot: Boolean get() = state.isActive && !activeSlotReleased
}
@Serializable data class EventContext(
    val requestId: RequestId,
    val connectionId: ConnectionId,
    val schemaVersion: Int = CONTRACT_VERSION,
    val runId: RunId? = null,
    val eventId: String? = null,
    val sequence: Long? = null,
    val observedAtEpochMillis: Long = 0,
)
@Serializable sealed interface RunEvent {
    val context: EventContext
    @Serializable @SerialName("accepted") data class Accepted(override val context: EventContext, val runId: RunId) : RunEvent
    @Serializable @SerialName("text_delta") data class TextDelta(override val context: EventContext, val text: String) : RunEvent
    @Serializable @SerialName("card") data class Card(override val context: EventContext, val card: CardEnvelope) : RunEvent
    /** Progress is display-only; it must never be routed into the phone broker. */
    @Serializable @SerialName("tool_progress") data class ToolProgress(override val context: EventContext, val label: String) : RunEvent
    @Serializable @SerialName("approval_required") data class ApprovalRequired(override val context: EventContext, val approval: ApprovalRequest) : RunEvent
    @Serializable @SerialName("completed") data class Completed(override val context: EventContext, val finalText: String? = null) : RunEvent
    @Serializable @SerialName("failed") data class Failed(override val context: EventContext, val error: AppError) : RunEvent
    @Serializable @SerialName("interrupted") data class Interrupted(override val context: EventContext, val reason: String) : RunEvent
    @Serializable @SerialName("stopped") data class Stopped(override val context: EventContext) : RunEvent
    @Serializable @SerialName("disconnected") data class Disconnected(override val context: EventContext) : RunEvent
    @Serializable @SerialName("unknown_outcome") data class UnknownOutcome(override val context: EventContext) : RunEvent
}

/** Pure projection, deliberately without effects: observations can never submit or execute tools. */
object RunReducer {
    fun beginSubmission(record: RunRecord, now: Long): RunRecord {
        require(record.state == RunState.DRAFT && !record.submissionAttempted) { "Only an explicitly sent, unsubmitted draft can start submission" }
        return record.copy(state = RunState.SUBMITTING, submissionAttempted = true, updatedAtEpochMillis = now)
    }
    fun requestStop(record: RunRecord, now: Long): RunRecord =
        if (record.state.isTerminal || record.state == RunState.DRAFT) record
        else record.copy(state = RunState.STOP_REQUESTED, updatedAtEpochMillis = maxOf(now, record.updatedAtEpochMillis))

    fun apply(record: RunRecord, event: RunEvent): RunRecord {
        val ctx = event.context
        if (record.state.isTerminal || ctx.schemaVersion != CONTRACT_VERSION || ctx.requestId != record.requestId || ctx.connectionId != record.originConnectionId) return record
        if (ctx.runId != null && record.remoteRunId != null && ctx.runId != record.remoteRunId) return record
        if (ctx.eventId != null && ctx.eventId in record.seenEventIds) return record
        // Never evict the only dedupe evidence for an unsequenced stream and blindly append.
        if (ctx.sequence == null && ctx.eventId != null && record.seenEventIds.size >= 2048 && event !is RunEvent.Completed)
            return record.copy(needsReconciliation = true)
        if (ctx.sequence != null && (ctx.sequence < 0 || record.lastSequence?.let { ctx.sequence <= it } == true)) return record
        // An out-of-order delta cannot safely be appended. Only a complete terminal text
        // snapshot can repair missing observations; a completion marker alone cannot.
        val gap = ctx.sequence != null && record.lastSequence?.let { ctx.sequence > it + 1 } == true
        val completeSnapshot = event is RunEvent.Completed && event.finalText != null
        if (gap && !completeSnapshot) return record.copy(needsReconciliation = true)
        if (event is RunEvent.Completed && event.finalText == null && record.needsReconciliation)
            return record
        if (event is RunEvent.TextDelta && event.text.length + record.partialText.length > ContractLimits.MAX_MESSAGE_CHARACTERS) return record.copy(needsReconciliation = true)
        if (event is RunEvent.Completed && (event.finalText?.length ?: 0) > ContractLimits.MAX_MESSAGE_CHARACTERS) return record.copy(needsReconciliation = true)
        if (event is RunEvent.Accepted && record.remoteRunId != null && event.runId != record.remoteRunId) return record
        val keepStop = record.state == RunState.STOP_REQUESTED
        val projected = when (event) {
            is RunEvent.Accepted -> record.copy(remoteRunId = event.runId, state = if (keepStop) RunState.STOP_REQUESTED else if (record.state in setOf(RunState.STREAMING, RunState.AWAITING_APPROVAL)) record.state else RunState.ACCEPTED)
            is RunEvent.TextDelta -> record.copy(partialText = record.partialText + event.text, state = if (keepStop) RunState.STOP_REQUESTED else RunState.STREAMING)
            is RunEvent.Card -> record.copy(cards = (record.cards + event.card).take(100))
            is RunEvent.ToolProgress -> record.copy(activity = event.label.take(500), activityAtEpochMillis = ctx.observedAtEpochMillis)
            is RunEvent.ApprovalRequired -> {
                if (event.approval.requestId != record.requestId || event.approval.connectionId != record.originConnectionId) return record
                record.copy(approval = event.approval, state = if (keepStop) RunState.STOP_REQUESTED else RunState.AWAITING_APPROVAL)
            }
            is RunEvent.Completed -> record.copy(state = RunState.COMPLETED, partialText = event.finalText ?: record.partialText, approval = null, needsReconciliation = false)
            is RunEvent.Failed -> record.copy(state = RunState.FAILED, error = event.error, approval = null, needsReconciliation = false)
            is RunEvent.Interrupted -> record.copy(state = RunState.INTERRUPTED, approval = null, needsReconciliation = false)
            is RunEvent.Stopped -> record.copy(state = RunState.STOPPED, approval = null, needsReconciliation = false)
            is RunEvent.Disconnected -> record.copy(state = if (keepStop) RunState.STOP_REQUESTED else if (record.remoteRunId == null) RunState.UNKNOWN_OUTCOME else RunState.RECONNECTING, needsReconciliation = true)
            is RunEvent.UnknownOutcome -> record.copy(state = if (keepStop) RunState.STOP_REQUESTED else RunState.UNKNOWN_OUTCOME, needsReconciliation = true)
        }
        return projected.copy(
            lastSequence = ctx.sequence ?: record.lastSequence,
            seenEventIds = if (ctx.eventId == null) record.seenEventIds else (record.seenEventIds + ctx.eventId).takeLast(2048),
            updatedAtEpochMillis = maxOf(record.updatedAtEpochMillis, ctx.observedAtEpochMillis),
        )
    }
    /** Restore/reconnect only reads remote state. Even an unsubmitted saved draft needs explicit Send. */
    fun recovery(record: RunRecord): RecoveryAction = when {
        record.state.isTerminal || record.state == RunState.DRAFT -> RecoveryAction.NONE
        record.remoteRunId != null -> RecoveryAction.RECONCILE_RUN
        else -> RecoveryAction.RECONCILE_SESSION
    }
}
enum class RecoveryAction { NONE, RECONCILE_RUN, RECONCILE_SESSION }
@Serializable data class SubmitTurn(
    val requestId: RequestId,
    val conversationId: ConversationId,
    val connectionId: ConnectionId,
    val text: String,
    val attachmentIds: List<AttachmentId> = emptyList(),
    val alternativeToMessageId: MessageId? = null,
)
