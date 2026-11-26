package com.pocketbotwin.core.contracts

import com.pocketbotwin.core.model.*
import kotlinx.coroutines.flow.Flow

interface ConversationRepository {
    fun observeConversations(): Flow<List<Conversation>>
    fun observeMessages(id: ConversationId): Flow<List<Message>>
    fun observeDraft(id: ConversationId): Flow<Draft?>
    suspend fun getConversation(id: ConversationId): Conversation?
    suspend fun saveConversation(conversation: Conversation, expectedRevision: Long): WriteResult<Conversation>
    suspend fun saveDraft(draft: Draft, expectedRevision: Long): WriteResult<Draft>
    /** Local-only. Does not remove server sessions or imply remote erasure. */
    suspend fun deleteLocal(id: ConversationId): WriteResult<Unit>
}
/** Owned by Home's database. Runtime depends only on this port. */
interface ChatStore : ConversationRepository {
    fun observeRun(requestId: RequestId): Flow<RunRecord?>
    fun observeActiveRun(): Flow<RunRecord?>
    suspend fun getRun(requestId: RequestId): RunRecord?
    /** Must be one transaction; rejects duplicate request identity and another active generation. */
    suspend fun appendUserMessageAndRun(message: Message, run: RunRecord): WriteResult<RunRecord>
    suspend fun saveRun(run: RunRecord): WriteResult<RunRecord>
    suspend fun appendMessage(message: Message): WriteResult<Message>
    suspend fun activeRun(): RunRecord?
    suspend fun getSessionMapping(conversationId:ConversationId,connectionId:ConnectionId):SessionMapping? = null
    suspend fun saveSessionMapping(mapping:SessionMapping):WriteResult<SessionMapping> = WriteResult.Rejected(listOf(ValidationIssue("session","UNSUPPORTED","Session storage unavailable")))
}
interface ChatService {
    suspend fun submit(turn: SubmitTurn): Outcome<RunRecord>
    fun observe(requestId: RequestId): Flow<RunRecord?>
    suspend fun reconcile(requestId: RequestId): Outcome<RunRecord>
    suspend fun requestStop(requestId: RequestId): Outcome<RunRecord>
    suspend fun resolveApproval(requestId: RequestId, decision: ApprovalDecision): Outcome<RunRecord>
    /** Explicit warned local recovery; preserves UNKNOWN_OUTCOME and never contacts the gateway. */
    suspend fun releaseUnknownOutcome(requestId: RequestId): Outcome<RunRecord> = Outcome.Unsupported("Local active-slot release is not available")
    suspend fun steer(requestId: RequestId, text: String): Outcome<Unit> = Outcome.Unsupported("Steering has not been verified for this connection")
}
/** Provider-neutral v1 seam. Adapters must map a verified external protocol, never invent one. */
interface AiGateway {
    suspend fun probe(profile: ConnectionProfile): Outcome<CapabilitySnapshot>
    /** Explicit-send setup only; a session creation does not itself execute a chat/tool turn. */
    suspend fun prepareSession(turn:SubmitTurn,existing:SessionMapping?):Outcome<SessionMapping?> = Outcome.Success(existing)
    suspend fun submit(turn: SubmitTurn, pending: RunRecord): Outcome<RunRecord>
    fun observe(run: RunRecord): Flow<RunEvent>
    suspend fun reconcile(run: RunRecord): Outcome<RunRecord>
    suspend fun requestStop(run: RunRecord): Outcome<Unit>
    suspend fun resolveApproval(run: RunRecord, decision: ApprovalDecision): Outcome<Unit>
}
