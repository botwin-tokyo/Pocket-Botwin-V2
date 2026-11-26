package com.pocketbotwin.app

import android.content.Context
import com.pocketbotwin.adapter.harness.PocketSelfHostedSyncAdapter
import com.pocketbotwin.core.contracts.NoteRepository
import com.pocketbotwin.core.contracts.ReplicatedFeatureStore
import com.pocketbotwin.core.contracts.SecretMaterial
import com.pocketbotwin.core.contracts.SecretStore
import com.pocketbotwin.core.contracts.SyncAdapter
import com.pocketbotwin.core.model.*
import com.pocketbotwin.core.network.HttpTransport
import com.pocketbotwin.core.network.SafeHttpTransport
import com.pocketbotwin.runtime.sync.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong

@Serializable data class SyncStoredConfiguration(
    val schemaVersion: Int = 1,
    val endpoint: String,
    val destinationId: ConnectionId,
    val deviceId: DeviceId,
    val secretRef: SecretRef,
    val authorization: SyncAuthorization? = null,
)
data class SyncRecordOption(val id: String, val label: String)
data class SyncUiState(
    val loaded: Boolean = false,
    val busy: Boolean = false,
    val configuration: SyncStoredConfiguration? = null,
    val verified: Boolean = false,
    val supportedCollections: Set<SyncCollection> = emptySet(),
    val active: Boolean = false,
    val status: SyncStatus = SyncStatus(),
    val conflicts: List<SyncConflict> = emptyList(),
    val preservedNoteCopy: RecordRef? = null,
    val recordOptions: Map<SyncCollection, List<SyncRecordOption>> = emptyMap(),
    val deferredPermit: DeferredSyncPermit? = null,
    val message: String = "Local-only. Configure an optional owner-operated Pocket server when you choose.",
    val error: String? = null,
)

/** Explicit foreground/deferred composition. Construction/load never opens a network connection. */
class SyncController(
    private val directory: File,
    private val secrets: SecretStore,
    private val storeFor: (SyncCollection) -> ReplicatedFeatureStore,
    private val transport: HttpTransport = SafeHttpTransport(),
    private val now: () -> Long = System::currentTimeMillis,
    private val noteRepository: (() -> NoteRepository)? = null,
    private val availableRecords: suspend (SyncCollection) -> List<SyncRecordOption> = { emptyList() },
    private val deferredScheduler: DeferredSyncScheduler? = null,
) {
    constructor(context: Context, root: AppCompositionRoot) : this(
        File(context.applicationContext.noBackupFilesDir, "pocket_sync"), root.secrets,
        { collection -> when (collection) {
            SyncCollection.NOTES -> root.notes.replication
            SyncCollection.LISTS -> root.lists.replication
            SyncCollection.CALENDAR -> root.calendar.replication
            SyncCollection.CONTACTS -> root.contacts.replication
            SyncCollection.HISTORY -> root.home.replication
        } }, noteRepository = { root.notes }, availableRecords = { collection ->
            when (collection) {
                SyncCollection.CONTACTS -> root.contacts.observeContacts().first().map { SyncRecordOption(it.id.value, it.displayName) }
                SyncCollection.HISTORY -> root.home.observeConversations().first().map { SyncRecordOption(it.id.value, it.title) }
                else -> emptyList()
            }
        }, deferredScheduler = WorkManagerDeferredSyncScheduler(context),
    )
    private val json = Json { encodeDefaults = true; ignoreUnknownKeys = false }
    private val mutex = Mutex()
    private val mutable = MutableStateFlow(SyncUiState())
    val state: StateFlow<SyncUiState> = mutable.asStateFlow()
    @Volatile private var generation: Long = 0
    private var coordinator: SyncCoordinator? = null
    private var journal: FileSyncJournal? = null
    private val deferredPermits = FileDeferredSyncPermitStore(File(directory, "deferred-permit.json"))
    @Volatile private var deferredCoordinator: SyncCoordinator? = null
    // Closing this gate never depends on an active coordinator having been published yet.
    private val deferredRevocationGeneration = AtomicLong(0)
    @Volatile private var deferredAllowedGeneration = 0L

    suspend fun load() = action("Could not read sync settings. Private files and local records were preserved.") {
        if (mutable.value.loaded) return@action
        val file = File(directory, "configuration.json")
        val config = withContext(Dispatchers.IO) {
            if (!file.exists()) null else {
                require(file.length() <= 256 * 1024)
                json.decodeFromString<SyncStoredConfiguration>(file.readText()).also { require(it.schemaVersion == 1); endpoint(it.endpoint) }
            }
        }
        mutable.update { it.copy(loaded = true, configuration = config, active = false, verified = false, message = if (config == null) it.message else "Configuration restored locally. Test the server and review consent before enabling; no server was contacted.") }
        config?.let { refreshConflicts(it) }
        val permit = withContext(Dispatchers.IO) { deferredPermits.read() }
        mutable.update { it.copy(deferredPermit = permit) }
    }

    /** Explicit Save and test action: credential goes only to the displayed, validated HTTPS host. */
    suspend fun saveAndTest(endpointText: String, destinationText: String, deviceText: String, token: CharArray) = action("Could not save or test this connection. Local records and prior sync journals were preserved.", cancelDeferred = true) {
        try {
            val identity = endpoint(endpointText)
            require(destinationText.isNotBlank() && deviceText.isNotBlank())
            require(token.size in 16..4096 && token.all { it.code in 33..126 }) { "Enter the device bearer supplied by your server administrator." }
            pause()
            val expectedGeneration = generation
            val prior = mutable.value.configuration
            val normalizedEndpoint = identity.origin + identity.pathScope.removeSuffix("/")
            val retainedConsent = prior?.takeIf { it.endpoint == normalizedEndpoint && it.destinationId.value == destinationText.trim() && it.deviceId.value == deviceText.trim() }?.authorization
            val config = SyncStoredConfiguration(endpoint = normalizedEndpoint, destinationId = ConnectionId(destinationText.trim()), deviceId = DeviceId(deviceText.trim()), secretRef = SecretRef("pocket-sync-" + UUID.randomUUID()), authorization = retainedConsent)
            val binding = binding(config)
            val material = SecretMaterial(String(token).toByteArray(Charsets.UTF_8))
            try { checked(secrets.store(binding, material)) } finally { material.close() }
            try { persist(config) }
            catch (failure: Exception) { secrets.delete(config.secretRef); throw failure }
            val old = mutable.value.configuration
            mutable.update { it.copy(loaded = true, configuration = config, active = false, verified = false, supportedCollections = emptySet(), conflicts = emptyList(), status = SyncStatus(), message = "Credential saved in Android Keystore-protected storage. Testing the displayed server…") }
            if (old != null && old.secretRef != config.secretRef) secrets.delete(old.secretRef)
            if (generation != expectedGeneration) throw CancellationException("Setup was paused before the server test")
            test(config)
        } finally { token.fill('\u0000') }
    }

    suspend fun testConnection() = action("Could not verify the configured Pocket sync server. Local records remain available.") {
        pause()
        test(requireNotNull(mutable.value.configuration) { "Save the endpoint and per-device credential first." })
    }
    private suspend fun test(config: SyncStoredConfiguration) {
        val result = checked(adapter(config).probe(SyncSelection(config.destinationId, setOf(SyncCollection.NOTES))))
        require(result.compatible && result.protocolVersion == PocketSelfHostedSyncAdapter.PROTOCOL)
        mutable.update { it.copy(verified = true, supportedCollections = result.supportedCollections, message = "Pocket sync/1 verified. Review the exact collections and destination, then enable foreground sync.") }
        refreshConflicts(config)
    }

    /** Save a reviewed consent receipt, activate locally, but do not transmit record content yet. */
    suspend fun enable(authorization: SyncAuthorization) = action("The sync scope could not be enabled. Review its fields and selected records; no record upload was started.", cancelDeferred = true) {
        val config = requireNotNull(mutable.value.configuration)
        require(mutable.value.verified) { "Test this connection before enabling sync." }
        require(authorization.destinationId == config.destinationId && authorization.collections.isNotEmpty())
        require(authorization.collections.all { it in mutable.value.supportedCollections && (authorization.permits(it, true) || authorization.permits(it, false)) }) { "One selected collection lacks an approved, supported scope." }
        val expectedGeneration = generation
        val updated = config.copy(authorization = authorization)
        // Expanding selected contact/history data needs replay, not a cursor that skipped old records.
        val previous = config.authorization
        if (previous != null && previous != authorization && previous.collections.intersect(authorization.collections).any { it == SyncCollection.CONTACTS || it == SyncCollection.HISTORY }) {
            require(previous.contacts?.copy(approvedAtEpochMillis = 0) == authorization.contacts?.copy(approvedAtEpochMillis = 0) && previous.history?.copy(approvedAtEpochMillis = 0) == authorization.history?.copy(approvedAtEpochMillis = 0)) { "Changing the scope of already replicated contacts/history is unsupported in this version. A new receiving-device ID does not migrate retained inbox receipts. Disconnect stops access while preserving local records and pending data." }
        }
        persist(updated)
        if (generation != expectedGeneration) throw CancellationException("Scope activation was paused")
        val ports = authorization.collections.map { collection -> featurePort(storeFor(collection), updated) }
        val durable = journalFor(updated)
        coordinator?.disconnect()
        coordinator = SyncCoordinator(adapter(updated), durable, updated.deviceId, ports, now = now).also { it.activate(authorization) }
        journal = durable
        mutable.update { it.copy(configuration = updated, active = true, status = SyncStatus(SyncPhase.IDLE, updated.destinationId), message = "Scope enabled for this foreground session. Tap Sync now to transfer the selected data.") }
    }

    suspend fun syncNow() = action("Sync was interrupted. Pending operations and local records remain available; retry to reconcile the same identities.") {
        val config = requireNotNull(mutable.value.configuration)
        val runtime = requireNotNull(coordinator) { "Review consent and enable foreground sync first." }
        require(mutable.value.active)
        mutable.update { it.copy(status = it.status.copy(phase = SyncPhase.SYNCING), message = "Syncing only the approved collections…") }
        val result = runtime.syncOnce()
        mutable.update { it.copy(status = result, message = when {
            result.collectionErrors.isNotEmpty() -> "Some collections need attention. Healthy local features remain available."
            result.conflictCount > 0 -> "Conflicting versions were retained for review. No silent overwrite was chosen."
            result.hasMoreLocalChanges || result.hasMoreRemoteChanges -> "This bounded pass finished. More ${if (result.hasMoreLocalChanges && result.hasMoreRemoteChanges) "local and server" else if (result.hasMoreLocalChanges) "local" else "server"} pages remain to be checked. Tap Sync now to continue."
            result.pendingCount > 0 -> "This bounded pass finished; ${result.pendingCount} queued changes remain. Tap Sync now for another pass."
            else -> "Foreground sync finished. This manual pass did not schedule another job."
        }) }
        refreshConflicts(config)
    }
    fun pause() {
        generation++
        coordinator?.disconnect(); coordinator = null
        mutable.update { it.copy(active = false, status = it.status.copy(phase = if (it.configuration?.authorization == null) SyncPhase.LOCAL_ONLY else SyncPhase.PAUSED), message = "Foreground sync paused. Already accepted requests may finish; cancel any separately approved deferred job using its own control.") }
    }

    suspend fun disconnect() = action("Sync stopped, but local credential removal could not be verified. Retry disconnect; revoke the device on your server separately.", cancelDeferred = true) {
        pause()
        val config = mutable.value.configuration
        if (config != null) {
            checked(secrets.delete(config.secretRef))
            val disconnected = config.copy(authorization = null)
            persist(disconnected)
            mutable.update { it.copy(configuration = disconnected, verified = false, supportedCollections = emptySet(), status = it.status.copy(phase = SyncPhase.LOCAL_ONLY), message = "Disconnected and local credential removed. Server revocation is separate: revoke this device in the owner's authorization file. Local records and pending journals were kept.") }
        }
    }
    suspend fun resumePausedCollections() = action("Could not resume the selected collections. Pending data was retained.") {
        val config = requireNotNull(mutable.value.configuration)
        val runtime = requireNotNull(coordinator)
        require(mutable.value.active)
        config.authorization?.collections?.forEach { runtime.resumeCollection(config.destinationId, it) }
        mutable.update { it.copy(message = "Paused collection errors cleared for a reviewed retry. Tap Sync now; no request has been resent yet.") }
    }
    suspend fun replayRetainedHistory() = action("Could not reset the cursor safely. Finish any staged page first; its data remains retained.") {
        val config = requireNotNull(mutable.value.configuration)
        val runtime = requireNotNull(coordinator)
        require(mutable.value.active)
        config.authorization?.collections?.forEach { runtime.resetCursorForReplay(config.destinationId, it) }
        mutable.update { it.copy(message = "Cursors reset for an explicitly reviewed retained-history replay. Inbox receipts remain; tap Sync now. No data was deleted.") }
    }

    /** A second explicit consent: one bounded later job, never a recurring schedule. */
    suspend fun scheduleDeferredPass(expectedFingerprint: String) = action("Could not confirm the deferred job. Its permit was cancelled where possible; no new sharing scope was granted.", cancelDeferred = true) { approvedGeneration ->
        val config = requireNotNull(mutable.value.configuration)
        require(mutable.value.active && mutable.value.verified && config.authorization != null) { "Enable and review the foreground scope before approving a later job." }
        require(DeferredSyncConsentPolicy.fingerprint(config) == expectedFingerprint) { "The displayed scope changed. Review the deferred-job confirmation again." }
        val scheduler = requireNotNull(deferredScheduler) { "Deferred scheduling is unavailable in this environment." }
        val at = now()
        val permit = DeferredSyncPermit(jobId = UUID.randomUUID().toString(), configurationFingerprint = DeferredSyncConsentPolicy.fingerprint(config), approvedAtEpochMillis = at, expiresAtEpochMillis = at + DeferredSyncConsentPolicy.MAX_LIFETIME_MILLIS)
        withContext(Dispatchers.IO) { deferredPermits.write(permit) }
        try {
            if (deferredRevocationGeneration.get() != approvedGeneration) throw CancellationException("Deferred approval was cancelled before enqueue")
            deferredAllowedGeneration = approvedGeneration
            scheduler.enqueue(permit.jobId)
            if (deferredRevocationGeneration.get() != approvedGeneration) throw CancellationException("Deferred approval was cancelled during enqueue")
        } catch (failure: Exception) {
            // Close this approval without superseding a newer user cancellation already in flight.
            deferredRevocationGeneration.compareAndSet(approvedGeneration, approvedGeneration + 1)
            cancelDeferredExecution()
            withContext(kotlinx.coroutines.NonCancellable) { revokeDeferredPermit() }
            throw failure
        }
        mutable.update { it.copy(deferredPermit = permit, message = "One deferred sync job approved for this saved scope. Android will run it when connected and battery/storage permit, within 24 hours, with at most three safe retries. No recurring job was scheduled.") }
    }
    /** Can be called before waiting for the UI mutex, including while the worker is in a request. */
    fun stopDeferredImmediately(): Long {
        val revokedGeneration = deferredRevocationGeneration.incrementAndGet()
        cancelDeferredExecution()
        return revokedGeneration
    }
    private fun cancelDeferredExecution() {
        deferredCoordinator?.disconnect()
        try { deferredScheduler?.cancel() } catch (_: Exception) { /* Durable revocation is authoritative. */ }
    }
    suspend fun cancelDeferredPass() = action("Could not save deferred-job cancellation. The running job was stopped; retry before changing configuration.", cancelDeferred = true) {
        mutable.update { it.copy(message = "Deferred sync cancelled. No new requests will start from that permit; an already accepted request may finish.") }
    }
    private suspend fun revokeDeferredPermit() {
        val updated = withContext(Dispatchers.IO) {
            val old = deferredPermits.read()
            if (old == null || old.terminal) old else deferredPermits.update(old.jobId) { it.copy(phase = DeferredSyncPhase.CANCELLED) }
        }
        mutable.update { it.copy(deferredPermit = updated) }
    }
    /** A terminal WorkManager failure may occur before the controller ever claims an attempt. */
    suspend fun recordDeferredWorkerExhausted(jobId: String) {
        val updated = withContext(kotlinx.coroutines.NonCancellable + Dispatchers.IO) {
            deferredPermits.update(jobId) { old ->
                // Never overwrite a newer permit, revive a terminal one or stop a distinct running claim.
                if (old.phase == DeferredSyncPhase.WAITING) old.copy(phase = DeferredSyncPhase.FAILED) else old
            }
        }
        if (updated?.phase == DeferredSyncPhase.FAILED) mutable.update { current ->
            if (current.deferredPermit?.jobId != jobId) current else current.copy(deferredPermit = updated, message = "The deferred worker exhausted its retry budget before completing. Its approval is terminal; pending records remain for an explicitly approved new pass.")
        }
    }

    /** Worker entry point. Reopens private config and checks the single-use receipt before ANY network. */
    suspend fun runApprovedDeferredPass(jobId: String): DeferredSyncOutcome = mutex.withLock {
        val permit = withContext(Dispatchers.IO) { deferredPermits.read() } ?: return@withLock DeferredSyncOutcome.CANCELLED
        if (permit.jobId != jobId) return@withLock DeferredSyncOutcome.CANCELLED
        val config = try { readPrivateConfiguration() }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) {
            val failed = withContext(Dispatchers.IO) { deferredPermits.update(jobId) { if (it.terminal) it else it.copy(phase = DeferredSyncPhase.FAILED) } }
            mutable.update { it.copy(deferredPermit = failed, error = "Deferred sync cannot verify its saved configuration. No network request was made.") }
            return@withLock DeferredSyncOutcome.FAILED
        }
        if (deferredRevocationGeneration.get() != deferredAllowedGeneration || !DeferredSyncConsentPolicy.mayRun(permit, config, now())) {
            val stopped = withContext(Dispatchers.IO) { deferredPermits.update(jobId) { if (it.terminal) it else it.copy(phase = DeferredSyncPhase.CANCELLED) } }
            mutable.update { it.copy(deferredPermit = stopped, message = "Deferred consent expired, was consumed or no longer matches the saved configuration. No network request was made.") }
            return@withLock DeferredSyncOutcome.CANCELLED
        }
        val claimed = withContext(Dispatchers.IO) { deferredPermits.update(jobId) { old -> require(DeferredSyncConsentPolicy.mayRun(old, config, now())); old.copy(attempts = old.attempts + 1, phase = DeferredSyncPhase.RUNNING) } } ?: return@withLock DeferredSyncOutcome.CANCELLED
        val authorization = requireNotNull(config.authorization)
        var runtime: SyncCoordinator? = null
        mutable.update { it.copy(busy = true, deferredPermit = claimed, message = "Running the one explicitly approved deferred sync job…") }
        try {
            runtime = SyncCoordinator(deferredAdapter(config, jobId), journalFor(config), config.deviceId, authorization.collections.map { featurePort(storeFor(it), config) }, now = now)
            // Port construction may suspend/block indirectly while another thread revokes consent.
            // Recheck before publication; the request guard independently rechecks the same barrier.
            if (deferredRevocationGeneration.get() != deferredAllowedGeneration) return@withLock DeferredSyncOutcome.CANCELLED
            runtime.activate(authorization)
            deferredCoordinator = runtime
            val status = runtime.syncOnce()
            val transient = status.collectionErrors.isNotEmpty() && status.collectionErrors.values.all { it.retryable }
            val retry = transient && claimed.attempts < DeferredSyncConsentPolicy.MAX_ATTEMPTS && now() < claimed.expiresAtEpochMillis
            val phase = when { status.collectionErrors.isEmpty() -> DeferredSyncPhase.FINISHED; retry -> DeferredSyncPhase.WAITING; else -> DeferredSyncPhase.FAILED }
            val finalPermit = withContext(Dispatchers.IO) { deferredPermits.update(jobId) { if (it.terminal) it else it.copy(phase = phase) } }
            mutable.update { it.copy(status = status, deferredPermit = finalPermit, message = when (phase) {
                DeferredSyncPhase.FINISHED -> if (status.hasMoreLocalChanges || status.hasMoreRemoteChanges || status.pendingCount > 0) "The approved deferred job finished its bounded pass. More data remains; review and start another pass explicitly." else "The approved deferred sync job finished. Its permit is consumed; it will not recur."
                DeferredSyncPhase.WAITING -> "A transient sync failure will be retried with bounded exponential backoff under the same approval."
                else -> "Deferred sync stopped on an actionable error or retry limit. Pending data was retained."
            }) }
            refreshConflicts(config)
            when { finalPermit?.phase == DeferredSyncPhase.CANCELLED -> DeferredSyncOutcome.CANCELLED; phase == DeferredSyncPhase.FINISHED -> DeferredSyncOutcome.FINISHED; retry -> DeferredSyncOutcome.RETRY; else -> DeferredSyncOutcome.FAILED }
        } catch (cancelled: CancellationException) {
            // A stopped WorkManager execution may be redelivered; terminal revocations never reopen.
            withContext(kotlinx.coroutines.NonCancellable + Dispatchers.IO) { deferredPermits.update(jobId) { if (it.terminal) it else it.copy(phase = if (it.attempts < DeferredSyncConsentPolicy.MAX_ATTEMPTS) DeferredSyncPhase.WAITING else DeferredSyncPhase.FAILED) } }
            throw cancelled
        } catch (_: Exception) {
            val failed = withContext(Dispatchers.IO) { deferredPermits.update(jobId) { if (it.terminal) it else it.copy(phase = DeferredSyncPhase.FAILED) } }
            mutable.update { it.copy(deferredPermit = failed, error = "Deferred sync could not safely proceed. Private pending data was retained.") }
            DeferredSyncOutcome.FAILED
        } finally { deferredCoordinator = null; runtime?.disconnect(); mutable.update { it.copy(busy = false) } }
    }

    suspend fun loadRecordOptions(collection: SyncCollection) = action("Could not read this local record list. No data was sent.") {
        require(collection == SyncCollection.CONTACTS || collection == SyncCollection.HISTORY)
        val options = availableRecords(collection)
        mutable.update { it.copy(recordOptions = it.recordOptions + (collection to options.take(500)), message = when {
            options.isEmpty() -> "No local records are available for this collection. You may enter known stable server record IDs for a reviewed pull scope."
            options.size > 500 -> "Showing the first 500 local records. Use the exact-ID field for additional records; no content was sent."
            else -> "Local choices loaded. Only checked IDs will be included in the reviewed scope."
        }) }
    }

    /** Reviewed non-destructive note-copy action. Stable IDs make retries after a lost UI result safe. */
    suspend fun preserveNoteConflict(value: SyncConflict, local: Boolean) = action("Could not save the separate note copy. Both conflict versions remain retained for retry.") {
        require(value.record.kind == RecordKind.NOTE && value in mutable.value.conflicts)
        val payload = requireNotNull(if (local) value.local else value.remote) { "A deletion tombstone has no note content to copy." }
        val repository = requireNotNull(noteRepository) { "Note-copy integration is unavailable." }.invoke()
        val source = json.decodeFromJsonElement(Note.serializer(), payload)
        require(source.id == value.record.id)
        val identity = "${value.operationId.value}\n${value.record.id.value}\n${if (local) "local" else "remote"}"
        val copyId = RecordId("sync-copy-" + MessageDigest.getInstance("SHA-256").digest(identity.toByteArray()).joinToString("") { "%02x".format(it) })
        val existing = repository.get(copyId)
        require(existing == null || existing.conflictOf == value.record.id) { "The deterministic note-copy identity belongs to a different record. Nothing was overwritten." }
        if (existing == null) {
            val note = source.copy(id = copyId, title = (source.title.take(210) + " (sync conflict copy)"), revision = 0, createdAtEpochMillis = now(), updatedAtEpochMillis = now(), conflictOf = value.record.id)
            when (val result = repository.save(note, 0)) {
                is WriteResult.Saved -> Unit
                is WriteResult.Conflict -> require(result.current.id == copyId)
                is WriteResult.Failed -> throw SyncUiFailure(result.error.userMessage)
                is WriteResult.Rejected -> throw SyncUiFailure(result.issues.firstOrNull()?.message ?: "The note copy did not pass validation.")
                WriteResult.Missing -> throw SyncUiFailure("The note-copy target is unavailable.")
            }
        }
        mutable.update { it.copy(preservedNoteCopy = RecordRef(RecordKind.NOTE, copyId), message = "Saved ${if (local) "local" else "remote"} text as a separate note. Repeating this action reopens the same copy. The original conflict and queued edits remain retained; no overwrite was chosen.") }
    }

    private fun featurePort(store: ReplicatedFeatureStore, config: SyncStoredConfiguration) = object : SyncFeaturePort {
        override val collection = store.collection
        override suspend fun readLocalJournal(destinationId: ConnectionId, deviceId: DeviceId, afterSequence: Long, limit: Int): List<Mutation> {
            val approval = requireNotNull(config.authorization)
            val selectedIds = when (collection) {
                SyncCollection.CONTACTS -> approval.contacts?.recordIds.orEmpty()
                SyncCollection.HISTORY -> approval.history?.conversationIds.orEmpty()
                else -> null
            }
            var after = afterSequence
            val rows = mutableListOf<LocalJournalMutation>()
            // The selected query uses its index and ascending global sequence. NO_DELETES skips
            // at most one retained tombstone per selected ID without transmitting it.
            for (scan in 0 until 20) {
                val page = if (selectedIds == null) store.journal(after, limit) else store.journalSelected(after, limit, selectedIds)
                rows += page.filterNot { it.deleted && collection == SyncCollection.CONTACTS && approval.contacts?.deletionPolicy == SyncDeletePolicy.NO_DELETES }.take(limit - rows.size)
                if (rows.size == limit || page.size < limit) break
                after = page.last().sequence
                require(scan < 19) { "Selected deletion journal exceeded this bounded pass; review the local sync history." }
            }
            return rows.map { row ->
                val payload = when (collection) {
                    SyncCollection.CONTACTS -> row.payload?.let { JsonObject(it.filterKeys { key -> key in approval.contacts!!.fields || key in METADATA_FIELDS }) }
                    else -> row.payload
                }
                Mutation(destinationId = destinationId, collection = collection, record = row.record, operationId = row.operationId,
                    baseRevision = (row.revision - 1).coerceAtLeast(0), deviceId = deviceId, localSequence = row.sequence,
                    changedFields = payload?.keys.orEmpty(), payload = if (row.deleted) null else payload,
                    tombstone = if (row.deleted) Tombstone(row.record, row.revision, row.operationId, row.changedAtEpochMillis) else null)
            }
        }
        override suspend fun applyRemote(mutation: Mutation): SyncApplyResult {
            val result = store.applyRemote(mutation)
            val disposition = SyncApplyDisposition.valueOf(result.disposition)
            return SyncApplyResult(disposition, result.conflict, result.localRevision)
        }
        override suspend fun acknowledgeLocal(mutation: Mutation, remoteRevision: Long) = store.acknowledgeLocal(mutation, remoteRevision)
    }
    private suspend fun refreshConflicts(config: SyncStoredConfiguration) {
        val collected = mutableListOf<SyncConflict>()
        val durable = journalFor(config)
        val collections = config.authorization?.collections.orEmpty()
        for (collection in collections) {
            collected += durable.read(config.destinationId, collection).conflicts
            collected += storeFor(collection).conflicts()
        }
        mutable.update { it.copy(conflicts = collected.distinctBy { conflict -> conflict.operationId to conflict.record }) }
    }
    private fun journalFor(config: SyncStoredConfiguration): FileSyncJournal {
        val identity = "${config.endpoint}\n${config.destinationId.value}\n${config.deviceId.value}"
        val digest = MessageDigest.getInstance("SHA-256").digest(identity.toByteArray()).joinToString("") { "%02x".format(it) }
        return FileSyncJournal(File(directory, "journal-$digest.json"))
    }
    private suspend fun readPrivateConfiguration(): SyncStoredConfiguration = withContext(Dispatchers.IO) {
        val file = File(directory, "configuration.json")
        require(file.isFile && file.length() <= 256 * 1024)
        json.decodeFromString<SyncStoredConfiguration>(file.readText()).also { require(it.schemaVersion == 1) }
    }
    private fun deferredAdapter(config: SyncStoredConfiguration, jobId: String): SyncAdapter {
        val delegate = adapter(config)
        return object : SyncAdapter {
            override suspend fun probe(selection: SyncSelection) = guardedDeferredRequest(jobId, config) { delegate.probe(selection) }
            override suspend fun push(selection: SyncSelection, mutations: List<Mutation>) = guardedDeferredRequest(jobId, config) { delegate.push(selection, mutations) }
            override suspend fun pull(selection: SyncSelection, cursor: SyncCursor?) = guardedDeferredRequest(jobId, config) { delegate.pull(selection, cursor) }
            override suspend fun ack(cursor: SyncCursor) = guardedDeferredRequest(jobId, config) { delegate.ack(cursor) }
        }
    }
    private suspend fun <T> guardedDeferredRequest(jobId: String, config: SyncStoredConfiguration, block: suspend () -> Outcome<T>): Outcome<T> {
        val allowedGeneration = deferredAllowedGeneration
        val valid = try {
            val permit = withContext(Dispatchers.IO) { deferredPermits.read() }
            val current = readPrivateConfiguration()
            permit != null && permit.jobId == jobId && permit.phase == DeferredSyncPhase.RUNNING && permit.attempts in 1..DeferredSyncConsentPolicy.MAX_ATTEMPTS &&
                now() >= permit.approvedAtEpochMillis && now() < permit.expiresAtEpochMillis &&
                permit.configurationFingerprint == DeferredSyncConsentPolicy.fingerprint(config) && current == config
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { false }
        if (!valid || deferredRevocationGeneration.get() != allowedGeneration) return Outcome.Failure(AppError("sync", "deferred", "DEFERRED_CONSENT_CHANGED", "Deferred sync approval expired, was revoked or no longer matches this configuration. Pending data was retained.", remediation = Remediation.OPEN_SETTINGS))
        return block()
    }
    private fun endpoint(value: String): EndpointIdentity = EndpointPolicy.validate(value.trim()).valueOrNull() ?: throw IllegalArgumentException("Enter a valid HTTPS server URL without credentials, query or fragment.")
    private fun binding(config: SyncStoredConfiguration) = CredentialBinding(config.secretRef, PocketSelfHostedSyncAdapter.CREDENTIAL_PROTOCOL, endpoint(config.endpoint))
    private fun adapter(config: SyncStoredConfiguration) = PocketSelfHostedSyncAdapter(config.destinationId, config.deviceId, config.endpoint, binding(config), secrets, transport)
    private suspend fun persist(config: SyncStoredConfiguration) = withContext(Dispatchers.IO) {
        check(directory.isDirectory || directory.mkdirs())
        val target = File(directory, "configuration.json")
        val temporary = File.createTempFile("sync-config-", ".pending", directory)
        try {
            FileOutputStream(temporary).use { it.write(json.encodeToString(config).toByteArray()); it.fd.sync() }
            Files.move(temporary.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } finally { temporary.delete() }
    }
    private suspend fun action(fallback: String, cancelDeferred: Boolean = false, block: suspend (Long) -> Unit) {
        val intentGeneration = if (cancelDeferred) stopDeferredImmediately() else deferredRevocationGeneration.get()
        if (cancelDeferred) {
            // The worker holds mutex across its bounded pass. Revocation must be durable BEFORE
            // waiting for it, otherwise a not-yet-published coordinator could start new requests.
            try { withContext(kotlinx.coroutines.NonCancellable) { revokeDeferredPermit() } }
            catch (_: Exception) {
                mutable.update { it.copy(error = "Deferred requests were blocked, but durable cancellation could not be saved. Retry before changing configuration.") }
                return
            }
        }
        mutex.withLock {
            mutable.update { it.copy(busy = true, error = null) }
            try {
                if (cancelDeferred && deferredRevocationGeneration.get() != intentGeneration) throw CancellationException("A newer cancellation superseded this pending configuration or approval action")
                block(intentGeneration)
            }
            catch (cancelled: CancellationException) { mutable.update { it.copy(message = "Operation cancelled. Durable pending changes and local records are retained.") }; throw cancelled }
            catch (failure: SyncUiFailure) { mutable.update { it.copy(error = failure.safeMessage) } }
            catch (failure: IllegalArgumentException) { mutable.update { it.copy(error = failure.message?.take(400) ?: fallback) } }
            catch (_: Exception) { mutable.update { it.copy(error = fallback) } }
            finally { mutable.update { it.copy(busy = false) } }
        }
    }
    private fun <T> checked(result: Outcome<T>): T = when (result) {
        is Outcome.Success -> result.value
        is Outcome.Failure -> throw SyncUiFailure(result.error.userMessage)
        is Outcome.Unsupported -> throw SyncUiFailure(result.reason)
    }
    private class SyncUiFailure(val safeMessage: String) : Exception()
    companion object { private val METADATA_FIELDS = setOf("id", "revision", "createdAtEpochMillis", "updatedAtEpochMillis") }
}
