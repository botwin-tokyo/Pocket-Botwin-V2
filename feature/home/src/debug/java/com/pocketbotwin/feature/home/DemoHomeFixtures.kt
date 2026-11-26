package com.pocketbotwin.feature.home

import com.pocketbotwin.core.model.*

/** Only included in debug variants. Call explicitly with an isolated demo repository. */
object DemoHomeFixtures {
    private const val NOW = 1_790_769_600_000L
    suspend fun seed(repository: HomeRepository, scenario: RunState = RunState.COMPLETED) {
        require(repository.isDemo) { "Demo fixtures cannot be written to the normal history store" }
        val id = ConversationId("demo-conversation")
        if (repository.getConversation(id) != null) { repository.setActive(id); return }
        check(repository.saveConversation(Conversation(id, "A little space for your day", NOW, NOW), 0) is WriteResult.Saved)
        repository.setActive(id)
        val requestId = RequestId("demo-request")
        val initial = RunRecord(requestId, id, ConnectionId("demo-only"), "demo-idempotency", "demo-digest", createdAtEpochMillis = NOW, updatedAtEpochMillis = NOW)
        val user = Message(MessageId("demo-user-message"), id, MessageRole.USER, "What does my day look like?", NOW, requestId)
        check(repository.appendUserMessageAndRun(user, initial) is WriteResult.Saved)
        val card = CardEnvelope(type = "schedule", title = "TODAY · EXAMPLE", fallbackText = "14:00  Design review\n16:30  Studio session", recordRef = RecordRef(RecordKind.CALENDAR_EVENT, RecordId("demo-event")), fields = mapOf("Source" to "Isolated demo snapshot"))
        val approval = if (scenario == RunState.AWAITING_APPROVAL) ApprovalRequest(ActionId("demo-action"), requestId, ConnectionId("demo-only"), "Read selected note", "Show a scoped approval", "Demo destination", "Example note", 4_102_444_800_000L, "demo-approval-digest", listOf("title", "body")) else null
        check(repository.saveRun(initial.copy(state = scenario, remoteRunId = if (scenario in setOf(RunState.DRAFT, RunState.SUBMITTING, RunState.UNKNOWN_OUTCOME)) null else RunId("demo-remote-run"), partialText = if (scenario == RunState.DRAFT) "" else "You have two example events today.\n\nWant to review your notes before the first one?", cards = if (scenario == RunState.DRAFT) emptyList() else listOf(card), approval = approval, submissionAttempted = scenario != RunState.DRAFT, needsReconciliation = scenario in setOf(RunState.UNKNOWN_OUTCOME, RunState.RECONNECTING), stopAttempted = scenario == RunState.STOP_REQUESTED)) is WriteResult.Saved)
    }
}
