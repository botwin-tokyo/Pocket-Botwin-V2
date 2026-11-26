package com.pocketbotwin.feature.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.pocketbotwin.core.contracts.ChatService
import com.pocketbotwin.core.contracts.SharedConversations
import com.pocketbotwin.core.contracts.SharedConversationRow
import com.pocketbotwin.core.model.*
import com.pocketbotwin.feature.home.ui.DraftEditor
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID

data class HomeDraftInsertion(val id: String, val text: String = "", val attachments: List<Attachment> = emptyList())

data class HomeUiState(
    val conversations: List<Conversation> = emptyList(),
    val conversation: Conversation? = null,
    val messages: List<Message> = emptyList(),
    val runs: List<RunRecord> = emptyList(),
    val activeRun: RunRecord? = null,
    val editor: DraftEditor = DraftEditor(),
    val attachmentIds: List<AttachmentId> = emptyList(),
    val draftRevision: Long = 0,
    val loading: Boolean = true,
    val saving: Boolean = false,
    val submitting: Boolean = false,
    val error: String? = null,
    val submittedEditRevision: Long? = null,
)

@OptIn(FlowPreview::class)
class HomeViewModel(private val repository: HomeRepository) : ViewModel() {
    private val mutable = MutableStateFlow(HomeUiState())
    val state: StateFlow<HomeUiState> = mutable.asStateFlow()
    private var saveJob: Job? = null
    private var conversationJob: Job? = null
    private var streamJob: Job? = null
    private val saveMutex = Mutex()
    private val appliedInsertions = mutableSetOf<String>()
    init {
        viewModelScope.launch { repository.conversations().catch { fail("History could not be opened. Existing local data has not been reset.") }.collect { rows -> mutable.update { it.copy(conversations = rows, conversation = rows.firstOrNull { row -> row.id == it.conversation?.id } ?: it.conversation) } } }
        viewModelScope.launch { repository.observeActiveRun().catch { fail("Run status could not be read") }.collect { run -> mutable.update { it.copy(activeRun = run) } } }
        retryOpen()
    }
    fun retryOpen() { viewModelScope.launch { safe { bind(repository.restoreOrCreate()) } } }
    fun edit(text: String) {
        mutable.update { it.copy(editor = it.editor.edit(text), error = null, submittedEditRevision = null) }
        saveJob?.cancel()
        saveJob = viewModelScope.launch { delay(220); saveCurrent() }
    }
    fun insertDraft(insertion: HomeDraftInsertion, onConsumed: (String) -> Unit, onResult: (String, Outcome<Unit>) -> Unit) {
        if (mutable.value.conversation == null) { onResult(insertion.id, Outcome.Failure(AppError("home", "draft_insertion", "NO_CONVERSATION", "Open a local conversation and retry attaching the selection", retryable = true))); return }
        if (insertion.id in appliedInsertions) { onResult(insertion.id, Outcome.Success(Unit)); onConsumed(insertion.id); return }
        viewModelScope.launch {
            try {
                saveMutex.withLock {
                    withContext(NonCancellable) {
                        val snapshot = mutable.value
                        val conversation = snapshot.conversation ?: return@withContext
                        val attachmentIds = (snapshot.attachmentIds + insertion.attachments.map { it.id }).distinct()
                        fun merge(text: String) = listOf(text, insertion.text).filter { it.isNotBlank() }.joinToString("\n\n")
                        mutable.update { it.copy(saving = true) }
                        val candidate = Draft(conversation.id, merge(snapshot.editor.text), attachmentIds)
                        when (val result = repository.applyDraftInsertion(insertion.id, candidate, snapshot.draftRevision, insertion.attachments)) {
                            is WriteResult.Saved -> {
                                val receipt = result.value
                                mutable.update { live ->
                                    if (live.conversation?.id != conversation.id) live.copy(saving = false)
                                    else if (!receipt.appliedNow) {
                                        if (!live.editor.dirty && receipt.draft.conversationId == conversation.id) live.copy(editor = DraftEditor(receipt.draft.text), attachmentIds = receipt.draft.attachmentIds, draftRevision = receipt.draft.revision, saving = false)
                                        else live.copy(saving = false)
                                    } else if (live.editor.editRevision == snapshot.editor.editRevision) {
                                        val edited = live.editor.edit(candidate.text)
                                        live.copy(editor = edited.acknowledge(edited.editRevision), attachmentIds = attachmentIds, draftRevision = receipt.draft.revision, saving = false, submittedEditRevision = null)
                                    } else {
                                        // Newer keystrokes stay intact; queue their merged version after this durable receipt.
                                        live.copy(editor = live.editor.edit(merge(live.editor.text)), attachmentIds = (live.attachmentIds + insertion.attachments.map { it.id }).distinct(), draftRevision = receipt.draft.revision, saving = false, submittedEditRevision = null)
                                    }
                                }
                                appliedInsertions += insertion.id
                                onResult(insertion.id, Outcome.Success(Unit))
                                onConsumed(insertion.id)
                            }
                            else -> {
                                val message = writeMessage(result)
                                mutable.update { it.copy(saving = false, error = message) }
                                onResult(insertion.id, Outcome.Failure(AppError("home", "draft_insertion", "INSERTION_NOT_SAVED", message, retryable = true, remediation = Remediation.EDIT_INPUT)))
                            }
                        }
                    }
                }
                if (mutable.value.editor.dirty) retrySave()
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) {
                val message = "The selected content could not be saved. Your editor and reviewed selection are retained for retry."
                mutable.update { it.copy(saving = false, error = message) }
                onResult(insertion.id, Outcome.Failure(AppError("home", "draft_insertion", "INSERTION_NOT_SAVED", message, retryable = true)))
            }
        }
    }
    fun removeAttachment(id: AttachmentId) {
        mutable.update { it.copy(editor = it.editor.edit(it.editor.text), attachmentIds = it.attachmentIds.filterNot { item -> item == id }) }
        retrySave()
    }
    fun retrySave() { saveJob?.cancel(); saveJob = viewModelScope.launch { saveCurrent() } }
    fun flush() { retrySave() }
    private suspend fun saveCurrent(): Boolean = saveMutex.withLock {
        val snapshot = mutable.value
        val id = snapshot.conversation?.id ?: return@withLock false
        if (!snapshot.editor.dirty) return@withLock true
        mutable.update { it.copy(saving = true) }
        // Finish an already-started transaction/ack even if a newer keystroke cancels the debounce job.
        withContext(NonCancellable) {
            when (val result = repository.saveDraft(Draft(id, snapshot.editor.text, snapshot.attachmentIds), snapshot.draftRevision)) {
                is WriteResult.Saved -> {
                    mutable.update { current -> if (current.conversation?.id == id) current.copy(editor = current.editor.acknowledge(snapshot.editor.editRevision), draftRevision = result.value.revision, saving = false) else current }
                    true
                }
                else -> {
                    mutable.update { it.copy(editor = it.editor.fail(writeMessage(result)), saving = false) }
                    false
                }
            }
        }
    }
    /** Explicit destination changes keep drafts/history bound to their original server. */
    suspend fun useDestination(id:ConnectionId) {
        val snapshot=state.first { !it.loading }
        if(snapshot.activeRun!=null || snapshot.submitting || snapshot.conversation?.connectionId==null || snapshot.conversation.connectionId==id)return
        if(!saveCurrent())return
        safe {
            val previous=repository.conversations().first().firstOrNull {it.connectionId==id && !it.archived && !it.readOnly}
            val next=previous ?: repository.createConversation()
            repository.setActive(next.id);bind(next)
        }
    }
    fun createConversation() { viewModelScope.launch { if (saveCurrent()) safe { bind(repository.createConversation()) } } }
    suspend fun openShared(source: SharedConversations, row: SharedConversationRow): Outcome<Unit> {
        if (!saveCurrent()) return Outcome.Unsupported("Save or copy the current draft before switching conversations")
        return when (val result = source.open(row)) {
            is Outcome.Success -> {
                // Keystrokes made during the network read must be checkpointed before rebinding.
                if (!saveCurrent()) Outcome.Unsupported("The current draft could not be saved; it remains in the editor")
                else { repository.setActive(result.value.conversation.id); bind(result.value.conversation); Outcome.Success(Unit) }
            }
            is Outcome.Failure -> result
            is Outcome.Unsupported -> result
        }
    }
    fun openConversation(conversation: Conversation) { viewModelScope.launch { if (saveCurrent()) safe { repository.setActive(conversation.id); bind(conversation) } } }
    fun jumpToActive() { state.value.activeRun?.conversationId?.let { id -> viewModelScope.launch { repository.getConversation(id)?.let(::openConversation) } } }
    fun rename(conversation: Conversation, title: String) { viewModelScope.launch { safe { repository.renameConversation(conversation.id, title) } } }
    fun archive(conversation: Conversation) { viewModelScope.launch { safe { repository.archiveConversation(conversation.id, !conversation.archived) } } }
    fun deleteLocal(conversation: Conversation) { viewModelScope.launch {
        if (!saveCurrent()) return@launch
        when (val result = repository.deleteLocal(conversation.id)) {
            is WriteResult.Saved -> if (mutable.value.conversation?.id == conversation.id) safe { bind(repository.restoreOrCreate()) }
            else -> fail(writeMessage(result))
        }
    } }
    private suspend fun bind(conversation: Conversation) {
        saveJob?.cancel(); conversationJob?.cancel()
        val draft = repository.getDraft(conversation.id)
        mutable.update { it.copy(conversation = conversation, messages = emptyList(), runs = emptyList(), editor = DraftEditor(draft.text), attachmentIds = draft.attachmentIds, draftRevision = draft.revision, loading = true, error = null, submittedEditRevision = null) }
        conversationJob = viewModelScope.launch {
            combine(repository.messages(conversation.id), repository.runs(conversation.id), repository.observeDraft(conversation.id)) { messages, runs, draft -> Triple(messages, runs, draft) }
                .sample(80) // Batch streamed projection updates without delaying editor keystrokes.
                .catch { fail("This conversation could not be read. Its local data has not been reset.") }
                .collect { (messages, runs, savedDraft) -> mutable.update { current ->
                    // A queued projection from the previous conversation must not update the
                    // newly bound editor's draft revision, even while its collector is cancelling.
                    if (current.conversation?.id != conversation.id) return@update current
                    val projection = current.copy(messages = messages, runs = runs, loading = false)
                    if (savedDraft == null || savedDraft.revision <= current.draftRevision || current.saving) projection
                    else if (!current.editor.dirty) projection.copy(editor = DraftEditor(savedDraft.text), attachmentIds = savedDraft.attachmentIds, draftRevision = savedDraft.revision)
                    else projection.copy(editor = current.editor.fail("The saved draft changed while you were editing. Your text is retained; copy it before reopening the saved version."))
                } }
        }
    }
    fun send(service: ChatService?, connectionId: ConnectionId?) {
        val snapshot = mutable.value
        if (snapshot.submitting || (snapshot.editor.text.isBlank() && snapshot.attachmentIds.isEmpty()) || snapshot.submittedEditRevision == snapshot.editor.editRevision) return
        if (service == null || connectionId == null) { fail("Configure and verify an AI connection in Settings before sending. Your draft stays here."); return }
        val conversation = snapshot.conversation ?: return
        mutable.update { it.copy(submitting = true, error = null) }
        viewModelScope.launch {
            try {
                if (!saveCurrent()) return@launch
                val request = SubmitTurn(RequestId(UUID.randomUUID().toString()), conversation.id, connectionId, snapshot.editor.text, snapshot.attachmentIds)
                when (val result = service.submit(request)) {
                    is Outcome.Success -> {
                        mutable.update { if (it.conversation?.id == conversation.id) it.copy(submittedEditRevision = snapshot.editor.editRevision) else it }
                        // Clearing is serialized with draft writes and scoped to the original conversation.
                        saveMutex.withLock {
                            val persisted = repository.getDraft(conversation.id)
                            if (persisted.text == snapshot.editor.text && persisted.attachmentIds == snapshot.attachmentIds) {
                                when (val cleared = repository.saveDraft(Draft(conversation.id), persisted.revision)) {
                                    is WriteResult.Saved -> mutable.update { live ->
                                        when {
                                            live.conversation?.id != conversation.id -> live
                                            live.editor.editRevision == snapshot.editor.editRevision -> live.copy(editor = DraftEditor(), attachmentIds = emptyList(), draftRevision = cleared.value.revision, submittedEditRevision = null)
                                            else -> live.copy(draftRevision = cleared.value.revision)
                                        }
                                    }
                                    else -> fail("The turn is saved, but its draft could not be cleared. Do not send it again. Copy any edits and retry saving.")
                                }
                            }
                        }
                        observe(service, result.value.requestId)
                    }
                    is Outcome.Failure -> fail(result.error.userMessage)
                    is Outcome.Unsupported -> fail(result.reason)
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { fail("The turn could not be confirmed. Your text is retained; check the saved run before sending again.") }
            finally { mutable.update { it.copy(submitting = false) } }
        }
    }
    fun regenerate(service: ChatService, assistantMessage: Message) {
        val snapshot = mutable.value
        if (snapshot.submitting || snapshot.activeRun != null) return
        val original = snapshot.messages.firstOrNull { it.role == MessageRole.USER && it.requestId == assistantMessage.requestId } ?: return
        val origin = snapshot.runs.firstOrNull { it.requestId == assistantMessage.requestId }?.originConnectionId ?: return
        mutable.update { it.copy(submitting = true, error = null) }
        viewModelScope.launch {
            try {
                when (val result = service.submit(SubmitTurn(RequestId(UUID.randomUUID().toString()), assistantMessage.conversationId, origin, original.text, original.attachmentIds, assistantMessage.id))) {
                    is Outcome.Success -> observe(service, result.value.requestId)
                    is Outcome.Failure -> fail(result.error.userMessage)
                    is Outcome.Unsupported -> fail(result.reason)
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { fail("The alternative response could not be confirmed. Check its saved run before trying again.") }
            finally { mutable.update { it.copy(submitting = false) } }
        }
    }
    fun stopObservation() {streamJob?.cancel();streamJob=null}
    fun observe(service: ChatService, requestId: RequestId) {
        streamJob?.cancel()
        streamJob = viewModelScope.launch { service.observe(requestId).catch { fail("Live updates paused. The saved reply is retained; check status to reconnect.") }.collect() }
    }
    fun reconcile(service: ChatService, requestId: RequestId) { operation { service.reconcile(requestId).also { if (it is Outcome.Success && !it.value.state.isTerminal) observe(service, requestId) } } }
    fun releaseUnknown(service: ChatService, requestId: RequestId) { operation { service.releaseUnknownOutcome(requestId) } }
    fun stop(service: ChatService, requestId: RequestId) { operation { service.requestStop(requestId) } }
    fun approve(service: ChatService, run: RunRecord, choice: ApprovalChoice) {
        val request = run.approval ?: return
        operation { service.resolveApproval(run.requestId, ApprovalDecision(request.actionId, choice, request.immutableDigest, System.currentTimeMillis())) }
    }
    private fun operation(block: suspend () -> Outcome<RunRecord>) { viewModelScope.launch {
        safe { when (val result = block()) { is Outcome.Success -> Unit; is Outcome.Failure -> fail(result.error.userMessage); is Outcome.Unsupported -> fail(result.reason) } }
    } }
    fun dismissError() { mutable.update { it.copy(error = null) } }
    private fun fail(message: String) { mutable.update { it.copy(error = message, loading = false) } }
    private suspend fun safe(block: suspend () -> Unit) { try { block() } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { fail("Local storage is unavailable or the change is invalid. Your existing content has been preserved.") } }
    companion object {
        fun factory(repository: HomeRepository) = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST") override fun <T : ViewModel> create(modelClass: Class<T>): T = HomeViewModel(repository) as T
        }
    }
}

private fun writeMessage(result: WriteResult<*>): String = when (result) {
    is WriteResult.Failed -> result.error.userMessage
    is WriteResult.Conflict -> "This draft changed elsewhere. Your current text is retained. Copy it before reopening the saved version."
    is WriteResult.Rejected -> result.issues.joinToString(". ") { it.message }
    WriteResult.Missing -> "The local record no longer exists. Your text is retained for copying."
    is WriteResult.Saved -> "Saved locally"
}
