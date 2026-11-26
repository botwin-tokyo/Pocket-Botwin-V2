package com.pocketbotwin.core.contracts

import com.pocketbotwin.core.model.*
import kotlinx.coroutines.flow.Flow

interface PhoneCapabilityBroker {
    fun capabilities(): Set<PhoneOperation>
    suspend fun propose(proposal: ToolProposal): Outcome<ApprovalRequest>
    suspend fun resolve(proposal: ToolProposal, decision: ApprovalDecision): Outcome<ActionReceipt>
    suspend fun receipt(actionId: ActionId): ActionReceipt?
    suspend fun cancel(actionId: ActionId): Outcome<ActionReceipt>
}
interface TranscriptionService {
    suspend fun probe(profile: SpeechProfile): Outcome<SpeechCapability>
    suspend fun start(input: SpeechInput): Outcome<Transcript>
    suspend fun cancel(operationId: ActionId): Outcome<Unit>
}
interface SpeechSynthesisService {
    suspend fun probe(profile: SpeechProfile): Outcome<SpeechCapability>
    suspend fun synthesize(request: SpeechOutputRequest): Outcome<SpeechOutput>
    suspend fun stop(operationId: ActionId): Outcome<Unit>
}
interface SpeechProfileRepository {
    fun observeProfiles(): Flow<List<SpeechProfile>>
    suspend fun save(profile: SpeechProfile): WriteResult<SpeechProfile>
    suspend fun delete(id: SpeechProfileId): WriteResult<Unit>
}
interface SyncAdapter {
    suspend fun probe(selection: SyncSelection): Outcome<SyncProbe>
    suspend fun push(selection: SyncSelection, mutations: List<Mutation>): Outcome<PushResult>
    suspend fun pull(selection: SyncSelection, cursor: SyncCursor?): Outcome<PullPage>
    /** Only called after owning-store durable apply and inbox receipt. */
    suspend fun ack(cursor: SyncCursor): Outcome<Unit>
}
/** Plaintext never becomes a serializable domain model. Implementations must not log these bytes. */
class SecretMaterial(val bytes: ByteArray) : AutoCloseable {
    override fun close() { bytes.fill(0) }
    override fun toString(): String = "SecretMaterial([REDACTED])"
}
interface SecretStore {
    suspend fun store(binding: CredentialBinding, material: SecretMaterial): Outcome<Unit>
    suspend fun read(binding: CredentialBinding): Outcome<SecretMaterial>
    suspend fun delete(ref: SecretRef): Outcome<Unit>
}
interface AccountLinkService {
    fun observeLinks(): Flow<List<AccountLink>>
    suspend fun disconnect(id: String, revokeRemotely: Boolean): Outcome<DisconnectResult>
}
fun interface Diagnostics { fun record(event: DiagnosticEvent) }
